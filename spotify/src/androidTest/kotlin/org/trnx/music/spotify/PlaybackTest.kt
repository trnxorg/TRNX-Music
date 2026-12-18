package org.trnx.music.spotify

import android.content.*
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.util.Base64
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.os.IBinder
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Local test document only. Never contacts a logged-in Spotify account. */
class PlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun await(condition: () -> Boolean) {
        repeat(70) {
            var ok = false
            main { ok = condition() }
            if (ok) return
            SystemClock.sleep(120)
        }
        fail("No matching player state")
    }

    @Test fun oldMetadataDoesNotPinTheCatalog() {
        val queue = LinkedBlockingQueue<SpotifyService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                queue.offer((binder as SpotifyService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        assertTrue(app.bindService(Intent(app, SpotifyService::class.java), connection, Context.BIND_AUTO_CREATE))
        try {
            val host = queue.poll(10, TimeUnit.SECONDS)!!
            main {
                val old = host.web("")
                old.view.stopLoading()
                host.report(NowPlaying(title = "Last played", playing = false))
                host.discardUnusedCatalog(old)
                assertNull(host.playback)
                val current = host.web("")
                current.view.stopLoading()
                host.discardUnusedCatalog(old)
                assertSame(current, host.playback)
                host.endSession()
            }
        } finally { app.unbindService(connection) }
    }

    @Test fun backgroundPlaybackSurvivesUnbindingAndObeysTransportLimits() {
        val queue = LinkedBlockingQueue<SpotifyService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                queue.offer((binder as SpotifyService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        assertTrue(app.bindService(Intent(app, SpotifyService::class.java), connection, Context.BIND_AUTO_CREATE))
        val host = queue.poll(10, TimeUnit.SECONDS)!!
        var bound = true
        try {
            main {
                host.open("")
                val web = (host.playback as WebPlayer).view
                web.stopLoading()
                web.loadDataWithBaseURL("https://open.spotify.com/", """
                    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'">
                    <button data-testid="control-button-playpause" aria-label="Pause"
                      onclick="this.setAttribute('aria-label', this.getAttribute('aria-label')==='Play'?'Pause':'Play')"></button>
                    <button data-testid="control-button-skip-forward" disabled></button>
                    <div data-testid="floating-now-playing-bar">Previous<br>Old artist<br>Current<br>New artist</div>
                    <div data-testid="npv-metadata-container">
                      <a href="/track/0123456789012345678901">Current</a><br>New artist
                    </div>
                    <script>if (navigator.mediaSession) navigator.mediaSession.playbackState='none';</script>
                """.trimIndent(), "text/html", "utf-8", "https://open.spotify.com/")
            }
            try {
                await { host.now.playing && Transport.PAUSE in host.now.capabilities }
            } catch (e: AssertionError) {
                main {
                    val web = (host.playback as WebPlayer).view
                    android.util.Log.w("PlaybackTest", "progress=${web.progress} host=${Uri.parse(web.url.orEmpty()).host} drm=${host.drm} state=${host.now.capabilities} problem=${host.problem}")
                }
                throw e
            }
            assertFalse(Transport.NEXT in host.now.capabilities)
            assertEquals("Current", host.now.title)
            assertEquals("New artist", host.now.artist)
            assertEquals("spotify:track:0123456789012345678901", host.now.uri)
            app.unbindService(connection)
            bound = false
            SystemClock.sleep(600)
            main { host.command(Transport.PAUSE) }
            await { !host.now.playing && Transport.PLAY in host.now.capabilities }
            main { host.discardUnusedCatalog(host.playback as WebPlayer) }
            main { host.command(Transport.PLAY) }
            await { host.now.playing }
            main { SpotifyService.yieldToLocalPlayer() }
            await { host.playback == null && !host.now.playing }
        } finally {
            if (bound) app.unbindService(connection)
            app.stopService(Intent(app, SpotifyService::class.java))
        }
    }

    // Explicit opt-in only on a test emulator. No hardware controls or settings on the user's device.
    @Test fun webAudioAdvancesWithDisplayOff() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("screenTest") == "true" &&
            android.os.Build.HARDWARE in setOf("ranchu", "goldfish"))
        val queue = LinkedBlockingQueue<SpotifyService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                queue.offer((binder as SpotifyService.LocalBinder).service)
            }
            override fun onServiceDisconnected(name: ComponentName) {}
        }
        fun key(code: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation
                .executeShellCommand("input keyevent $code")).use { it.readBytes() }
        }
        val display = app.getSystemService(PowerManager::class.java)
        org.junit.Assume.assumeTrue(display.isInteractive)
        assertTrue(app.bindService(Intent(app, SpotifyService::class.java), connection, Context.BIND_AUTO_CREATE))
        val host = queue.poll(10, TimeUnit.SECONDS)!!
        var bound = true
        try {
            // Generate a 45-second 8 kHz mono tone. Inspect currentTime, not a JS timer.
            val n = 45 * 8000
            val data = ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16)
                putShort(1).putShort(1).putInt(8000).putInt(8000).putShort(1).putShort(8)
                put("data".toByteArray()).putInt(n)
                repeat(n) { put((128 + 3 * kotlin.math.sin(it * 0.3)).toInt().toByte()) }
            }
            val wav = Base64.encodeToString(data.array(), Base64.NO_WRAP)
            main {
                host.open("")
                val web = (host.playback as WebPlayer).view
                web.stopLoading()
                web.settings.mediaPlaybackRequiresUserGesture = false
                web.loadDataWithBaseURL("https://open.spotify.com/", """
                    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; media-src data:">
                    <audio autoplay src="data:audio/wav;base64,$wav"></audio>
                """.trimIndent(), "text/html", "utf-8", "https://open.spotify.com/")
            }
            fun seconds(): Double {
                val result = LinkedBlockingQueue<String>()
                main { (host.playback as WebPlayer).view.evaluateJavascript(
                    "document.querySelector('audio').currentTime") { result.offer(it) } }
                return result.poll(8, TimeUnit.SECONDS)?.toDoubleOrNull() ?: error("No audio clock")
            }
            await { host.now.playing }
            app.unbindService(connection)
            bound = false
            val before = seconds()
            key("KEYCODE_SLEEP")
            await { !display.isInteractive }
            SystemClock.sleep(9000)
            val after = seconds()
            assertFalse(display.isInteractive)
            assertTrue("audio clock: $before -> $after", after - before > 6)
            android.util.Log.i("PlaybackTest", "Audio time with display off: $before -> $after")
        } finally {
            key("KEYCODE_WAKEUP")
            main { host.endSession() }
            if (bound) app.unbindService(connection)
            app.stopService(Intent(app, SpotifyService::class.java))
        }
    }
}
