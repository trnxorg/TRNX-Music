package io.github.audiz.fckcensor

import io.github.audiz.core.CoreLogger
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.models.TrackStreamMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import io.github.audiz.core.PortableConcurrentMap
import io.github.audiz.core.PortableConcurrentSet
import io.github.audiz.core.currentTimeMillis

/** Exact community links and explicitly selected sources. Text search is only used by listAlternatives. */
object YtmFallback {

    @kotlin.concurrent.Volatile
    var enabled: Boolean = true

    /** Колбэк об успешной замене (UI: список расцензурированных треков). */
    @kotlin.concurrent.Volatile
    var onReplacement: ((String) -> Unit)? = null

    // ---- ручной выбор источника (меню трека) ----

    /** Значение оверрайда: всегда играть оригинал Яндекса (без замен). */
    const val ORIGINAL_OVERRIDE = "orig"

    /** Значение оверрайда: для трека Deezer играть его версию с Deezer. */
    const val DZ_ORIGINAL_OVERRIDE = "dzorig"

    /** sourceId полного потока Deezer (не videoId — в блоклист мёртвых не заносится). */
    const val DZ_FULL_SOURCE_ID = "dzfull"

    /** sourceId прямого потока YouTube Music (каталог ytm:). */
    const val YTM_DIRECT_SOURCE_ID = "ytmdirect"

    private val overrides = PortableConcurrentMap<String, String>()

    /**
     * Текущий оверрайд для трека (null = авто). Учитываются алиасы id.
     * Выбор источника — строго поканально (по треку), скоупы не поддерживаются.
     */
    internal fun trackAliases(trackId: String): List<String> {
        val clean = trackId.removePrefix("local:")
        YtmCatalog.videoIdOf(clean)?.let { video ->
            return listOfNotNull(trackId.takeIf { it != clean }, "yt:$video", "ytm:$video")
        }
        val numericBase = clean.substringBefore(':')
            .takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        return listOfNotNull(
            trackId.takeIf { it.isNotBlank() },
            clean.takeIf { it.isNotBlank() },
            numericBase,
        ).distinct()
    }

    private fun canonicalOverrideKey(trackId: String): String = trackAliases(trackId).last()

    fun isYoutubeAudio(trackId: String): Boolean =
        youtubeAudioId(trackId, getOverride(trackId)) != null

    fun getOverride(trackId: String): String? {
        for (key in trackAliases(trackId)) overrides[key]?.let { return it }
        return null
    }

    /** Касается ли изменение оверрайда [changedKey] данного трека (для мгновенного перезапуска). */
    fun scopeAffects(changedKey: String, trackId: String): Boolean =
        trackAliases(changedKey).any { it in trackAliases(trackId) }

    /** Слушатель изменений оверрайдов (персистентность — на стороне shared). */
    @kotlin.concurrent.Volatile
    var onOverrideChanged: ((trackId: String, value: String?) -> Unit)? = null

    /** Треки, для которых следующий resolve — оригинал Яндекса (один раз, после сбоя замены). */
    private val bypassOnceIds = PortableConcurrentSet<String>()

    /** Дать следующей попытке сыграть оригинал Яндекса, минуя все замены (один раз). */
    fun bypassOnce(trackId: String) {
        if (hasManualUncensorOverride(trackId)) return
        bypassOnceIds.addAll(trackAliases(trackId))
    }

    internal fun hasPendingBypass(trackId: String): Boolean =
        trackAliases(trackId).any { it in bypassOnceIds }

    /** Участвовал ли трек в подмене (оверрайд или успешный авто-резолв). */
    fun isReplaced(trackId: String): Boolean =
        hasManualUncensorOverride(trackId) || matchCache[trackId]?.first != null

    /** Установить/снять оверрайд источника (null = авто). */
    fun setOverride(trackId: String, value: String?) {
        val aliases = trackAliases(trackId)
        if (value == null) {
            aliases.forEach { overrides.remove(it) }
        } else {
            // Одна каноническая запись на все представления одного numeric ID.
            // Старый алиас с albumId не должен перекрывать свежий выбор.
            aliases.dropLast(1).forEach { overrides.remove(it) }
            overrides[canonicalOverrideKey(trackId)] = value
        }
        aliases.forEach { bypassOnceIds.remove(it) }
        onOverrideChanged?.invoke(canonicalOverrideKey(trackId), value)
    }

    /** Снимок оверрайдов для сохранения. */
    fun overrideSnapshot(): Map<String, String> = overrides.snapshot()

    /**
     * Выбран ли пользователем НЕцензурный источник для трека
     * (ручной выбор источника, кроме оригинала Яндекса).
     * Для таких треков оригинал Яндекса играть нельзя — только выбранный
     * источник, даже если он временно недоступен.
     */
    fun hasManualUncensorOverride(trackId: String): Boolean {
        val ov = getOverride(trackId) ?: return false
        return ov != ORIGINAL_OVERRIDE
    }

    /** Only an actual audio entry in an enabled catalog qualifies. */
    fun isKnownCensoredTrack(trackId: String): Boolean {
        if (getOverride(trackId) == ORIGINAL_OVERRIDE) return false
        if (DeezerClient.isDeezerTrackId(trackId) || YtmCatalog.isYtmTrackId(trackId)) return true
        val id = FckCensorSpoofer.realIdOf(trackId) ?: return false
        return FckCensorSpoofer.hasReplacement(trackId) ||
            (FckCensorSettings.control.liberty && YmLibertyStore.containsLoaded(id))
    }

    /** Массовая загрузка сохранённых оверрайдов (при старте приложения).
     *  Ключи скоуп-оверрайдов старых версий (album:/artist:) игнорируются.
     *  `fckcensor-exact` из отменённой biography-fix тоже пропускаем: в прежнем
     *  резолвере это не videoId, иначе такой трек навсегда остался бы без потока. */
    fun loadOverrides(saved: Map<String, String>) {
        if (saved.isEmpty()) return
        saved.filterKeys { !it.startsWith("album:") && !it.startsWith("artist:") }
            .filterValues { it != "fckcensor-exact" && it != "aggr" }
            .forEach { (key, value) -> overrides[canonicalOverrideKey(key)] = value }
    }

    private data class TrackContext(val title: String, val artists: List<String>)

    private fun contextOf(info: FullTrackInfo) =
        TrackContext(info.title, info.artists.map { it.name }.filter(String::isNotBlank))

    private val contexts = PortableConcurrentMap<String, TrackContext>()

    fun registerTrack(trackId: String, info: FullTrackInfo?) {
        if (info == null || info.title.isBlank()) return
        val realId = info.realId ?: info.id.substringBefore(':')
        val ctx = contextOf(info)
        contexts[trackId] = ctx
        contexts[info.id] = ctx
        realId.toLongOrNull()?.let { contexts[it.toString()] = ctx }
    }

    private fun contextFor(trackId: String): TrackContext? {
        contexts[trackId]?.let { return it }
        val clean = trackId.removePrefix("local:")
        contexts[clean]?.let { return it }
        contexts[clean.substringBefore(':')]?.let { return it }
        return null
    }

    // ---- кэш ----

    /** null-значение = негативный результат (источники не справились). */
    private val matchCache = PortableConcurrentMap<String, Pair<TrackStreamMeta?, Long>>()
    private val resolveLocks = PortableConcurrentMap<String, Mutex>()

    private fun directKey(videoId: String) = "ytm:$videoId#ytm"

    private fun cachedYoutube(key: String): TrackStreamMeta? {
        val (meta, expires) = matchCache[key] ?: return null
        if (meta == null || expires <= currentTimeMillis()) return null
        if (!youtubeStreamHealth.rejected(meta.directUrl)) return meta
        // Don't resurrect a rejected URL after the short cooldown or an app restart.
        matchCache.remove(key)
        persistCache()
        return null
    }

    // Ссылки на потоки живут ограниченное время — кэш меты держим с запасом
    private const val MATCH_TTL_MS = 4L * 60 * 60 * 1000

    // ---- персистентный кэш резолва (переживает перезапуск приложения) ----
    //
    // Повторный запуск трека после перезапуска приложения раньше заново шёл
    // в поиск по внешним источникам (секунды ожидания). Ссылки живут ~6 ч,
    // TTL кэша 4 ч — сохраняем только ПОЛОЖИТельные результаты; мёртвая
    // ссылка самолечится штатным путём (invalidate + свежий резолв).
    interface CacheStore {
        fun loadRaw(): String?
        fun saveRaw(raw: String)
    }

    @kotlin.concurrent.Volatile
    var cacheStore: CacheStore? = null

    @kotlin.concurrent.Volatile
    private var persistentCacheLoaded = false

    private val cacheJson by lazy {
        kotlinx.serialization.json.Json { ignoreUnknownKeys = true; isLenient = true }
    }

    /**
     * Старая дисковая схема хранит только незашифрованные потоки. Deezer full
     * нельзя восстанавливать без Blowfish-ключа и dzBlowfish, а старые #dz-записи
     * уже могли потерять эти поля — пропускаем их при загрузке.
     */
    internal fun isPersistentCacheKeyEligible(id: String): Boolean = "#dz" !in id

    internal fun isPersistentCacheMetaEligible(id: String, meta: TrackStreamMeta): Boolean =
        isPersistentCacheKeyEligible(id) &&
            !meta.encrypted && !meta.dzBlowfish && meta.aesKey.isEmpty() &&
            meta.sourceId != DZ_FULL_SOURCE_ID && meta.sourceId != DZ_ORIGINAL_OVERRIDE

    /** Ленивая загрузка дискового кэша при первом резолве (вызывать под локом не обязательно). */
    private fun loadPersistentCache() {
        if (persistentCacheLoaded) return
        persistentCacheLoaded = true
        val raw = runCatching { cacheStore?.loadRaw() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val now = currentTimeMillis()
        runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(raw).jsonArray.forEach { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.content ?: return@forEach
                if (!isPersistentCacheKeyEligible(id)) return@forEach
                if (o["matcher"]?.jsonPrimitive?.intOrNull != MATCHER_VERSION) return@forEach
                val url = o["url"]?.jsonPrimitive?.content ?: return@forEach
                val exp = o["exp"]?.jsonPrimitive?.longOrNull ?: return@forEach
                if (exp <= now) return@forEach
                val persistedSize = o["size"]?.jsonPrimitive?.longOrNull ?: 0L
                if (persistedSize <= 0L) return@forEach
                val meta = TrackStreamMeta(
                    directUrl = url,
                    aesKey = ByteArray(0),
                    codec = o["codec"]?.jsonPrimitive?.content ?: "mp3",
                    bitrate = o["br"]?.jsonPrimitive?.intOrNull,
                    totalSizeBytes = persistedSize,
                    encrypted = false,
                    sourceId = when {
                        id.endsWith("#ytm") -> YTM_DIRECT_SOURCE_ID
                        "#ov:" in id -> id.substringAfter("#ov:")
                        else -> null
                    },
                    userAgent = o["ua"]?.jsonPrimitive?.contentOrNull,
                    loudnessDb = o["loudnessDb"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() },
                durationMs = o["durationMs"]?.jsonPrimitive?.content?.toLongOrNull()?.takeIf { it > 0 },
                )
                matchCache.putIfAbsent(id, meta to exp)
            }
            CoreLogger.d("YtmFallback", "Дисковый кэш резолва загружен: ${matchCache.size} записей")
        }
    }

    /** Снапшот положительных записей на диск (неудачи не персистим). */
    private fun persistCache() {
        val store = cacheStore ?: return
        val now = currentTimeMillis()
        runCatching {
            val entries = matchCache.snapshot().entries
                .filter { (id, p) ->
                    p.first?.let { meta -> isPersistentCacheMetaEligible(id, meta) } == true && p.second > now
                }
                .take(500)
            val arr = kotlinx.serialization.json.JsonArray(
                entries.map { (id, p) ->
                    val meta = p.first!!
                    kotlinx.serialization.json.buildJsonObject {
                        put("matcher", MATCHER_VERSION)
                        put("id", id)
                        put("url", meta.directUrl)
                        put("codec", meta.codec)
                        put("br", meta.bitrate ?: 0)
                        put("size", meta.totalSizeBytes)
                        meta.userAgent?.let { put("ua", it) }
                        meta.loudnessDb?.let { put("loudnessDb", it) }
            meta.durationMs?.let { put("durationMs", it) }
                        put("exp", p.second)
                    }
                }
            )
            store.saveRaw(arr.toString())
        }
    }

    // ---- API ----

    suspend fun resolve(
        trackId: String,
        allowDeezerPreview: Boolean = true,
        fetchSize: suspend (String) -> Long?,
    ): TrackStreamMeta? {
        if (!enabled) return null
        loadPersistentCache()

        // После сбоя замены — один раз играем оригинал Яндекса. Но ручной
        // источник обрабатывается РАНЬШЕ bypass и никогда им не отменяется.
        val bypassKey = trackAliases(trackId).firstOrNull { it in bypassOnceIds }

        // Ручной выбор источника имеет приоритет над авто-режимом.
        val ov = getOverride(trackId)
        if (ov != null) {
            if (DeezerClient.deezerIdOf(ov) != null) {
                val lock = resolveLocks.getOrPut(ov + "#dz") { Mutex() }
                return lock.withLock { resolveDzOriginal(ov, fetchSize, allowPreview = false) }
            }
            when (ov) {
                ORIGINAL_OVERRIDE -> return null
                DZ_ORIGINAL_OVERRIDE -> {
                    val lock = resolveLocks.getOrPut(trackId + "#dz") { Mutex() }
                    return lock.withLock {
                        resolveDzOriginal(trackId, fetchSize, allowPreview = allowDeezerPreview)
                    }
                }
                else -> {
                    val lock = resolveLocks.getOrPut(canonicalOverrideKey(trackId) + "#ov") { Mutex() }
                    return lock.withLock {
                        resolveForcedSelection(trackId, ov, fetchSize)
                    }
                }
            }
        }

        if (bypassKey != null) {
            trackAliases(trackId).forEach { bypassOnceIds.remove(it) }
            return null
        }

        // Поиск другой записи здесь недопустим. Сохраняем исходный ID видео.
        if (YtmCatalog.isYtmTrackId(trackId)) return resolveYtmDirect(trackId, fetchSize)

        // Треки Deezer — тоже только напрямую с Deezer, без внешнего подбора:
        // с аккаунтом (ARL) — полный трек, без аккаунта — 30-секундное превью.
        if (DeezerClient.isDeezerTrackId(trackId)) {
            val dzLock = resolveLocks.getOrPut("$trackId#dz") { Mutex() }
            return dzLock.withLock {
                resolveDzOriginal(trackId, fetchSize, allowPreview = allowDeezerPreview)
            }
        }

        if (!FckCensorSettings.control.liberty) return null
        val realId = FckCensorSpoofer.realIdOf(trackId) ?: return null
        val url = YmLibertyStore.loadedUrl(realId) ?: return null
        val lock = resolveLocks.getOrPut(trackId) { Mutex() }
        return lock.withLock {
            val now = currentTimeMillis()
            matchCache[trackId]?.let { (cached, expiresAt) ->
                if (expiresAt > now && cached?.directUrl == url) return@withLock cached
            }
            val size = try {
                withTimeoutOrNull(3_000) { fetchSize(url) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (size == null || size <= 0L || !FckCensorSettings.control.liberty) return@withLock null
            val meta = TrackStreamMeta(
                directUrl = url, aesKey = ByteArray(0), codec = "mp3", bitrate = null,
                totalSizeBytes = size, encrypted = false, sourceId = "ym-liberty:$realId",
            )
            onReplacement?.invoke("«${contextFor(trackId)?.title ?: realId}» → YM Liberty")
            matchCache[trackId] = meta to (now + MATCH_TTL_MS)
            meta
        }
    }

    /** Сбросить кэш резолва трека (смена оверрайда, недоступность потока). */
    fun invalidate(trackId: String, keepVideo: String? = null) {
        matchCache.remove(trackId)
        YtmCatalog.videoIdOf(trackId)?.let { video ->
            // Invalidate both the canonical entry and older yt: / :0 keys still on disk.
            for (prefix in listOf("yt:", "ytm:")) {
                matchCache.remove("$prefix$video#ytm")
                matchCache.remove("$prefix$video:0#ytm")
            }
        }
        val ovPrefix = "${canonicalOverrideKey(trackId)}#ov:"
        val dzPrefix = "$trackId#dz"
        matchCache.keysSnapshot()
            .filter { (it.startsWith(ovPrefix) && it != ovPrefix + keepVideo) || it.startsWith(dzPrefix) }
            .forEach { matchCache.remove(it) }
        persistCache()
    }

    /**
     * Неуспешный ручной резолв не меняет выбор и не запускает автоподбор.
     * Отдельная политика позволяет проверить это регрессионным тестом без сети.
     */
    internal suspend fun resolveForcedSelection(
        trackId: String,
        videoId: String,
        fetchSize: suspend (String) -> Long?,
        streamResolve: suspend () -> TrackStreamMeta? = {
            resolveForced(trackId, videoId, fetchSize)
        },
    ): TrackStreamMeta? {
        streamResolve()?.let { return it }
        CoreLogger.i(
            "YtmFallback",
            "Принудительный источник $videoId временно недоступен для $trackId; выбор сохранён"
        )
        return null
    }

    /** Принудительный поток для выбранного пользователем кандидата. */
    class VersionAudio internal constructor(
        val key: String, val format: String, val kbps: Int?, val bytes: Long?,
        internal val video: YtmMatcher.AudioStream? = null,
    )

    fun soundCloudVersion(id: Long, codec: String, bitrate: Int?) =
        VersionAudio("sc:$id", codec, bitrate, null)

    fun pinnedYandexId(trackId: String): String? =
        getOverride(trackId)?.takeIf { it.startsWith("ym:") }?.substringAfter(':')
            ?.takeIf { (it.toLongOrNull() ?: 0) > 0 }

    suspend fun inspectVersion(key: String, client: io.github.audiz.api.MediaStreamClient, quality: String): VersionAudio? {
        val meta = when {
            DeezerClient.deezerIdOf(key) != null ->
                resolveDzOriginal(key, client::fetchContentSize, allowPreview = false) ?: return null
            key.startsWith("ym:") -> client.getTrackStreamMeta(key.substringAfter(':'), quality)
            else -> {
                val stream = UncensorSources.streamAny(key) ?: return null
                return VersionAudio(key, audioContainerExtension(stream.mimeType).uppercase(),
                    (stream.bitrate / 1000).takeIf { it > 0 }, stream.contentLength?.takeIf { it > 0L }, stream)
            }
        }
        return VersionAudio(key, meta.codec.uppercase(), meta.bitrate?.takeIf { it > 0 },
            meta.totalSizeBytes.takeIf { it > 0L })
    }

    fun selectVersion(trackId: String, audio: VersionAudio) {
        if (audio.video != null && audio.bytes != null) {
            val meta = directStreamMeta(audio.video, audio.bytes).copy(sourceId = audio.key)
            val key = "${canonicalOverrideKey(trackId)}#ov:${audio.key}"
            matchCache[key] = meta to (currentTimeMillis() + MATCH_TTL_MS)
        }
        setOverride(trackId, audio.key)
    }

    private suspend fun resolveForced(
        trackId: String,
        videoId: String,
        fetchSize: suspend (String) -> Long?,
    ): TrackStreamMeta? {
        // Отдельный ключ кэша: иначе устаревший авто-резолв перебил бы
        // только что выбранный пользователем источник (кэш авто 4 ч).
        val cacheKey = "${canonicalOverrideKey(trackId)}#ov:$videoId"
        return resolveYoutube(cacheKey, videoId, videoId, fetchSize)
    }

    private suspend fun resolveYoutube(
        cacheKey: String,
        videoId: String,
        source: String,
        fetchSize: suspend (String) -> Long?,
        lookup: suspend (String) -> YtmMatcher.AudioStream? = UncensorSources::streamAny,
    ): TrackStreamMeta? {
        cachedYoutube(cacheKey)?.let { return it }
        val playback = YoutubeEngines.playback
        val stream = lookup(videoId) ?: return null
        val size = stream.contentLength?.takeIf { it > 0L } ?: fetchSize(stream.url) ?: 0L
        if (size <= 0L) {
            YtmCatalog.lastError = "YouTube Music: ссылка открылась, но размер аудио неизвестен"
            return null
        }
        val meta = directStreamMeta(stream, size).copy(sourceId = source)
        if (playback == YoutubeEngines.playback) matchCache[cacheKey] = meta to (currentTimeMillis() + MATCH_TTL_MS)
        return meta
    }

    /** Расширение соответствует фактическому контейнеру, а не только кодеку Opus/AAC. */
    internal fun audioContainerExtension(mimeType: String): String {
        val mime = mimeType.lowercase()
        return when {
            "mp4" in mime -> "m4a"
            "mpeg" in mime || "mp3" in mime -> "mp3"
            "ogg" in mime -> if ("opus" in mime) "opus" else "ogg"
            "webm" in mime || "opus" in mime -> "webm"
            else -> "m4a"
        }
    }

    /** Нормализация внешнего/прямого YTM-потока в единый формат плеера. */
    internal fun directStreamMeta(stream: YtmMatcher.AudioStream, size: Long): TrackStreamMeta {
        val codec = audioContainerExtension(stream.mimeType)
        return TrackStreamMeta(
            directUrl = stream.url,
            aesKey = ByteArray(0),
            codec = codec,
            bitrate = (stream.bitrate / 1000).takeIf { it > 0 },
            totalSizeBytes = size,
            encrypted = false,
            sourceId = YTM_DIRECT_SOURCE_ID,
            userAgent = stream.userAgent,
            loudnessDb = stream.loudnessDb,
            durationMs = stream.durationMs,
        )
    }

    /** Playback and prefetch share one lookup even when search and the saved queue use different prefixes. */
    internal suspend fun resolveYtmDirect(
        trackId: String,
        fetchSize: suspend (String) -> Long?,
        lookup: suspend (String) -> YtmMatcher.AudioStream? = UncensorSources::streamAny,
    ): TrackStreamMeta? {
        val videoId = YtmCatalog.videoIdOf(trackId) ?: return null
        val key = directKey(videoId)
        return resolveLocks.getOrPut(key) { Mutex() }.withLock {
            resolveYoutube(key, videoId, YTM_DIRECT_SOURCE_ID, fetchSize, lookup)
        }
    }

    /**
     * «Оригинал Deezer»: при живой сессии ([DeezerGateway]) — ПОЛНЫЙ трек
     * с CDN Deezer (зашифрован BF_CBC_STRIPE, дешифруется на лету); без
     * сессии бесплатный API отдаёт только 30-секундное превью — оно играет,
     * только если [allowPreview] (явный выбор пользователя в пикере).
     * Ключ кэша включает режим, чтобы вход/выход из аккаунта не оставлял
     * устаревший вариант.
     */
    internal suspend fun resolveDzOriginal(
        trackId: String,
        fetchSize: suspend (String) -> Long?,
        allowPreview: Boolean = true,
    ): TrackStreamMeta? {
        val loggedIn = DeezerGateway.isLoggedIn
        // У строгого скачивания отдельный ключ: закэшированное во время
        // воспроизведения превью не должно возвращаться до проверки allowPreview.
        val cacheKey = "$trackId#dz:${if (loggedIn) "full" else if (allowPreview) "prev" else "strict"}"
        val now = currentTimeMillis()
        // Проверка должна идти ДО чтения кэша: иначе превью, сохранённое
        // предыдущим воспроизведением, могло быть скачано как полный трек.
        if (!loggedIn && !allowPreview) return null
        matchCache[cacheKey]?.let { (cached, expiresAt) ->
            if (expiresAt > now && cached != null) return cached
        }
        val dzId = DeezerClient.deezerIdOf(trackId) ?: return null

        if (loggedIn) {
            DeezerGateway.getFullStream(dzId, probeSize = fetchSize)?.let { full ->
                val size = full.sizeBytes
                val meta = TrackStreamMeta(
                    directUrl = full.url,
                    aesKey = full.key,
                    codec = if (full.format == "FLAC") "flac" else "mp3",
                    bitrate = full.bitrate,
                    totalSizeBytes = size,
                    encrypted = false,
                    sourceId = DZ_FULL_SOURCE_ID,
                    dzBlowfish = true,
                )
                matchCache[cacheKey] = meta to (now + MATCH_TTL_MS)
                CoreLogger.i("YtmFallback", "Полный трек Deezer для $trackId (${full.format}, $size байт)")
                return meta
            }
            CoreLogger.d("YtmFallback", "Полный поток Deezer недоступен для $dzId: ${DeezerGateway.lastError}")
            // После входа превью нельзя молча выдавать за аккаунтный поток:
            // пользователь иначе получает ровно 30 секунд без причины сбоя.
            return null
        }

        val previewUrl = DeezerClient.getTrack(dzId)?.previewUrl ?: run {
            CoreLogger.d("YtmFallback", "Deezer не отдал превью для $dzId")
            return null
        }
        val meta = TrackStreamMeta(
            directUrl = previewUrl,
            aesKey = ByteArray(0),
            codec = "mp3",
            bitrate = 128,
            totalSizeBytes = fetchSize(previewUrl) ?: 0L,
            encrypted = false,
            sourceId = DZ_ORIGINAL_OVERRIDE,
        )
        matchCache[cacheKey] = meta to (now + MATCH_TTL_MS)
        CoreLogger.i("YtmFallback", "Оригинал Deezer для $trackId → превью 30 с")
        return meta
    }

    private const val MATCHER_VERSION = 2

    fun reportRejectedYoutubeUrl(trackId: String, meta: TrackStreamMeta) {
        val video = youtubeAudioId(trackId, getOverride(trackId)) ?: return
        youtubeStreamHealth.reject(video, meta.directUrl, meta.userAgent)
    }

    internal fun clearYoutubeStreams() {
        matchCache.keysSnapshot().filter { it.endsWith("#ytm") || "#ov:" in it }.forEach { matchCache.remove(it) }
        persistCache()
    }

    /** The selected delivery path changed. Preserve track identity, match context and user choices. */
    fun clearResolvedAudio() {
        youtubeStreamHealth.clear()
        matchCache.clear()
        persistCache()
    }

    fun clearCaches() {
        youtubeStreamHealth.clear()
        matchCache.clear()
        contexts.clear()
        persistCache()
    }
}
