package io.github.audiz.android

import android.content.*
import android.os.IBinder
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import io.github.audiz.loadAppConfig
import io.github.audiz.saveAppConfig
import io.github.audiz.player.PlayerUiState
import io.github.audiz.search.SpotifyAccount
import io.github.audiz.search.SpotifyClient
import io.github.audiz.search.SpotifyEntry
import io.github.audiz.search.SpotifyPage
import io.github.audiz.search.SpotifyRow
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.trnx.music.spotify.*

private const val ACCOUNT_STATUS = "spotify_account_status"

internal fun installSpotify(activity: MainActivity) {
    SpotifyEntry.account = SpotifyAccount.restore(loadAppConfig(ACCOUNT_STATUS))
    SpotifyEntry.client = WebCatalog(activity)
    SpotifyService.onPlayback = { SpotifyEntry.onSpotifyPlayback?.invoke() }
}

/** Bind lazily. Neither installing TRNX nor browsing another source starts a Spotify session. */
private class WebCatalog(private val activity: MainActivity) : SpotifyClient, ServiceConnection, DefaultLifecycleObserver {
    private val scope = activity.lifecycleScope
    private var connection = CompletableDeferred<SpotifyService>()
    private var bound = false
    private var host: SpotifyService? = null
    private val requests = Mutex()
    private var activeRequest: Job? = null
    private var accountCheck: Job? = null
    private var selected: SpotifyRow? = null
    private val login = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == android.app.Activity.RESULT_OK) {
            host?.endSession()
            // A new login may belong to a different account.
            rememberAccount(null)
            checkAccount()
        }
    }

    init {
        activity.lifecycle.addObserver(this)
        if (SpotifyEntry.player != null && SpotifyEntry.enabled) bind()
    }

    private fun bind() {
        if (!bound) bound = activity.bindService(Intent(activity, SpotifyService::class.java), this, Context.BIND_AUTO_CREATE)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound || !SpotifyEntry.enabled) return
        val service = (binder as SpotifyService.LocalBinder).service
        host = service
        service.changed = ::update
        connection.complete(service)
        (service.playback as? WebPlayer)?.let(::attach)
        if (service.playback == null) SpotifyEntry.resetPlayer()
        update(service.now)
    }

    override fun onServiceDisconnected(name: ComponentName) {
        host = null
        connection = CompletableDeferred()
        SpotifyEntry.resetPlayer()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        if (SpotifyEntry.client === this) {
            host?.changed = null
            (host?.playback as? WebPlayer)?.view?.detachFromScreen()
            SpotifyEntry.client = null
        }
        if (bound) activity.unbindService(this)
    }

    private suspend fun <T> withPlayer(query: String, block: suspend (WebPlayer) -> T): T = requests.withLock {
        if (!SpotifyEntry.enabled) throw CancellationException("Spotify disabled")
        activeRequest = currentCoroutineContext().job
        try {
            bind()
            check(bound) { "Не удалось запустить Spotify." }
            val service = withTimeoutOrNull(6000) { connection.await() } ?: error("Плеер Spotify не отвечает.")
            if (service.problem != null && !service.now.playing) service.endSession()
            service.problem = null
            val player = service.web(query)
            attach(player)
            player.interact { block(player) }
        } finally {
            activeRequest = null
        }
    }

    private fun attach(player: WebPlayer) {
        val view = player.view
        val container = activity.findViewById<ViewGroup>(android.R.id.content)
        if (view.parent != null && view.parent !== container) view.detachFromScreen()
        if (view.parent == null) {
            // Keep a full-size viewport so the mobile site renders its list. Compose alone handles input.
            view.alpha = 0f
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.isClickable = false
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            container.addView(view, 0,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    private fun rememberAccount(status: SpotifyAccount?) {
        if (SpotifyEntry.account == status) return
        SpotifyEntry.account = status
        saveAppConfig(ACCOUNT_STATUS, status?.name.orEmpty())
    }

    private fun updateLogin(loggedIn: Boolean) {
        rememberAccount(SpotifyAccount.fromSession(loggedIn, SpotifyEntry.account))
    }

    override fun checkAccount() {
        if (!SpotifyEntry.enabled || SpotifyEntry.checking) return
        accountCheck = scope.launch {
            SpotifyEntry.checking = true
            SpotifyEntry.accountError = null
            try {
                val loggedIn = withPlayer("") {
                    it.request(JSONObject().put("op", "account")).optBoolean("loggedIn")
                }
                updateLogin(loggedIn)
                if (loggedIn) when (SpotifyPlan.check(activity)) {
                    SpotifyPlan.FREE -> rememberAccount(SpotifyAccount.FREE)
                    SpotifyPlan.PREMIUM -> rememberAccount(SpotifyAccount.PREMIUM)
                    SpotifyPlan.UNKNOWN -> SpotifyEntry.accountError = "Не удалось определить тариф. Повторите проверку позже."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                SpotifyEntry.accountError = "Не удалось проверить аккаунт. Проверьте сеть и повторите."
            } finally {
                SpotifyEntry.checking = false
            }
        }
    }

    override fun login() {
        // Avoid keeping a second, invisible catalog WebView alive under the sign-in form.
        if (bound && activeRequest == null && SpotifyEntry.player == null && host?.now?.playing != true) disconnect()
        login.launch(Intent(activity, SpotifyActivity::class.java)
            .putExtra(SpotifyActivity.CONTROLS, loadAppConfig("handheld_controls")))
    }

    override fun logout() {
        if (SpotifyEntry.checking) return
        scope.launch {
            SpotifyEntry.checking = true
            selecting?.cancel()
            try {
                requests.withLock {
                    disconnect()
                    WebPlayer.logout(activity)
                    rememberAccount(SpotifyAccount.SIGNED_OUT)
                    SpotifyEntry.accountError = null
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                SpotifyEntry.accountError = "Не удалось выйти из Spotify. Повторите попытку."
            } finally {
                SpotifyEntry.checking = false
            }
        }
    }

    private fun SpotifyRow.ref() = JSONObject().put("id", id).put("kind", kind)
        .put("title", title).put("image", image)

    override suspend fun find(query: String, collection: SpotifyRow?, songOffset: Int?): SpotifyPage = withPlayer(query) { player ->
        val result = player.request(JSONObject().put("query", query).put("parent", collection?.ref()).put("songOffset", songOffset))
        if (result.has("loggedIn")) updateLogin(result.getBoolean("loggedIn"))
        val rows = result.getJSONArray("rows")
        val list = (0 until rows.length()).map { i ->
            val item = rows.getJSONObject(i)
            SpotifyRow(item.getString("kind"), item.getString("id"), item.getString("title"),
                item.optString("subtitle"), item.optString("image").takeIf(::spotifyArtwork),
                item.optInt("songIndex", -1).takeIf { it >= 0 })
        }.distinctBy { it.uri }
        if (SpotifyEntry.player != null) player.expandPlayer()
        SpotifyPage(list, result.optInt("nextTrackOffset", -1).takeIf { it >= 0 })
    }

    override suspend fun select(query: String, collection: SpotifyRow?, row: SpotifyRow) = withPlayer(query) { player ->
        selecting = currentCoroutineContext().job
        try {
            startTrack(player, query, collection, row)
        } finally {
            selecting = null
        }
    }

    private var selecting: Job? = null

    private suspend fun startTrack(player: WebPlayer, query: String, collection: SpotifyRow?, row: SpotifyRow) {
        val service = host ?: error("Плеер остановлен.")
        val before = service.now
        if (before.uri == row.uri) {
            if (before.playing) return
            service.command(Transport.PLAY)
        } else {
            if (query == row.uri && collection == null) player.search(row.uri)
            player.request(JSONObject().put("query", query).put("parent", collection?.ref())
                .put("row", row.ref()).put("songOffset", row.songIndex))
        }
        selected = row
        repeat(36) {
            delay(300)
            if (it == 1 || it == 8 || it == 18) player.expandPlayer()
            val now = service.now
            val matched = if (now.uri.isNotBlank()) now.uri == row.uri else row.title.equals(now.title, ignoreCase = true)
            if (now.playing && matched && it >= 3) {
                // On a slow start the first expand request ran before the mini player existed.
                // Recheck the real controls now that the selected track has started.
                if (Transport.SEEK !in now.capabilities) player.expandPlayer()
                update(now)
                return
            }
            if (now.playing && it >= 10 && now.uri.isNotBlank() && now.uri != before.uri) {
                SpotifyEntry.message = "Spotify включил другой трек. Выбор зависит от тарифа."
                return
            }
        }
        service.problem?.let { error(it) }
        error("Spotify не начал воспроизведение. Проверьте вход и доступность трека.")
    }

    private fun update(now: NowPlaying) {
        if (!now.playing && SpotifyEntry.player == null) return
        if (now.title.isBlank()) {
            if (host?.playback == null) SpotifyEntry.resetPlayer()
            return
        }
        val match = selected?.takeIf {
            if (now.uri.isNotBlank()) it.uri == now.uri else it.title.equals(now.title, ignoreCase = true)
        }
        val artwork = now.cover.ifEmpty { match?.image.orEmpty() }
        SpotifyEntry.controls = now.capabilities.mapTo(mutableSetOf()) { it.name }
        if (now.playing && SpotifyEntry.player?.trackTitle != now.title) SpotifyEntry.message = null
        SpotifyEntry.player = PlayerUiState(trackTitle = now.title, artistName = now.artist,
            trackId = now.uri.ifEmpty { "spotify:playing:" + now.title }, playbackSource = "Spotify",
            isPlaying = true, isPaused = !now.playing, hasTrackCandidate = true,
            durationMs = now.duration, currentPositionMs = now.position,
            canSeek = Transport.SEEK in now.capabilities,
            canPlayPause = now.toggle in now.capabilities,
            coverUri = artwork.ifBlank { null }, isSpectrumVisualizerEnabled = false, animateCoverGlow = false)
    }

    override fun transport(action: String, position: Long) {
        host?.command(Transport.valueOf(action), position)
    }

    override fun disable() {
        // The catalog can own a WebView even if a track has never played.
        accountCheck?.cancel()
        activeRequest?.cancel()
        disconnect()
    }

    private fun disconnect() {
        host?.changed = null
        host?.endSession()
        if (bound) activity.unbindService(this)
        bound = false
        host = null
        connection.cancel()
        connection = CompletableDeferred()
        selected = null
        SpotifyEntry.resetPlayer()
    }

    override fun releasePlayback() {
        scope.launch {
            if (selecting != null || SpotifyEntry.player != null || host?.now?.playing == true) {
                selecting?.cancel()
                host?.endSession()
                selected = null
                SpotifyEntry.resetPlayer()
            }
        }
    }
}
