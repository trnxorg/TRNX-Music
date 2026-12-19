package io.github.audiz

import platform.AVFoundation.*
import platform.AVFAudio.*
import platform.Foundation.NSURL
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.Foundation.writeToFile
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotification
import platform.Foundation.NSError
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObjectProtocol
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.darwin.dispatch_queue_create
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import io.github.audiz.stream.AudioResourceLoaderDelegate
import io.github.audiz.stream.LocalStreamProxy
import io.github.audiz.util.extractIosMp4DurationMs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.github.audiz.util.AppLogger
import io.github.audiz.dsp.AudioVisualizer

@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
actual class AudioPlayer actual constructor() {

    private var avPlayer: AVPlayer? = null
    private var fadingAvPlayer: AVPlayer? = null
    private var crossfadeJob: Job? = null
    private val playerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var tempFilePath: String? = null
    private var currentResourceLoaderDelegate: AudioResourceLoaderDelegate? = null
    private var fadingResourceLoaderDelegate: AudioResourceLoaderDelegate? = null
    private var onCompletionListener: (() -> Unit)? = null
    private var onInterruptionListener: ((shouldPause: Boolean, canResume: Boolean) -> Unit)? = null
    private var onErrorListener: ((String) -> Unit)? = null
    private var onPlaybackStartedListener: (() -> Unit)? = null

    private var itemEndObserver: NSObjectProtocol? = null
    private var itemFailObserver: NSObjectProtocol? = null
    private var interruptionObserver: NSObjectProtocol? = null
    private var routeChangeObserver: NSObjectProtocol? = null

    init {
        try {
            val session = AVAudioSession.sharedInstance()
            session.setCategory(AVAudioSessionCategoryPlayback, error = null)
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Ошибка настройки AVAudioSession: ${e.message}", e)
        }
        setupSessionObservers()
    }

    private fun setupSessionObservers() {
        interruptionObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVAudioSessionInterruptionNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification: NSNotification? ->
            try {
                val userInfo = notification?.userInfo ?: return@addObserverForName
                val typeValue = (userInfo[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedLongValue
                if (typeValue == AVAudioSessionInterruptionTypeBegan) {
                    AppLogger.d("AudioPlayer", "Прерывание аудиосессии началось")
                    pause()
                    onInterruptionListener?.invoke(true, true)
                } else if (typeValue == AVAudioSessionInterruptionTypeEnded) {
                    val optionsValue = (userInfo[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedLongValue ?: 0uL
                    val shouldResume = (optionsValue and AVAudioSessionInterruptionOptionShouldResume) != 0uL
                    AppLogger.d("AudioPlayer", "Прерывание аудио закончилось. shouldResume=$shouldResume")
                    onInterruptionListener?.invoke(false, shouldResume)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLogger.e("AudioPlayer", "Ошибка обработки interruptionNotification: ${t.message}", t)
            }
        }

        routeChangeObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVAudioSessionRouteChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) { notification: NSNotification? ->
            try {
                val userInfo = notification?.userInfo ?: return@addObserverForName
                val reasonValue = (userInfo[AVAudioSessionRouteChangeReasonKey] as? NSNumber)?.unsignedLongValue
                if (reasonValue == AVAudioSessionRouteChangeReasonOldDeviceUnavailable) {
                    val previousRoute = userInfo[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription
                    val currentRoute = AVAudioSession.sharedInstance().currentRoute
                    val hadExternalOutput = previousRoute?.hasExternalOutput()
                    val hasExternalOutput = currentRoute.hasExternalOutput()
                    AppLogger.d("AudioPlayer", "Прежний аудиовыход отключён: внешний=$hadExternalOutput, текущий внешний=$hasExternalOutput")
                    if (hadExternalOutput != false && !hasExternalOutput) {
                        pause()
                        onInterruptionListener?.invoke(true, false)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                AppLogger.e("AudioPlayer", "Ошибка обработки routeChangeNotification: ${t.message}", t)
            }
        }
    }

    private fun AVAudioSessionRouteDescription.hasExternalOutput(): Boolean =
        outputs.filterIsInstance<AVAudioSessionPortDescription>().any { output ->
            output.portType != AVAudioSessionPortBuiltInSpeaker &&
                output.portType != AVAudioSessionPortBuiltInReceiver
        }

    private fun activateAudioSession(): Boolean = memScoped {
        val error = alloc<ObjCObjectVar<NSError?>>()
        error.value = null
        val activated = AVAudioSession.sharedInstance().setActive(true, error = error.ptr)
        if (!activated) {
            AppLogger.e("AudioPlayer", "Ошибка активации AVAudioSession: ${error.value?.localizedDescription}")
        }
        activated
    }

    private var timeObserverPlayer: AVPlayer? = null
    private var timeObserverToken: Any? = null
    private var onNearEndListener: (() -> Unit)? = null
    private var nearEndThresholdMs: Long = 8500L
    private var expectedDurationMs: Long = 0L
    private var hasTriggeredNearEnd: Boolean = false

    actual fun setOnNearEndListener(listener: (() -> Unit)?) {
        onNearEndListener = listener
    }

    actual fun updateNearEndThreshold(thresholdMs: Long, expectedDurationMs: Long) {
        this.nearEndThresholdMs = thresholdMs
        if (expectedDurationMs > 0L && (this.expectedDurationMs <= 0L || expectedDurationMs <= (this.expectedDurationMs * 1.35).toLong())) {
            this.expectedDurationMs = expectedDurationMs
        }
    }

    private fun detachTimeObserver() {
        val token = timeObserverToken
        val player = timeObserverPlayer
        timeObserverToken = null
        timeObserverPlayer = null
        if (token != null && player != null) {
            try {
                player.removeTimeObserver(token)
            } catch (_: Throwable) {}
        }
    }

    // AVFoundation на фрагментированных YouTube DASH M4A суммирует mvhd+mehd и возвращает 2x длительность.
    private fun resolveEffectiveDurationMs(rawItemMs: Long): Long {
        if (rawItemMs <= 0L) return expectedDurationMs.coerceAtLeast(0L)
        if (expectedDurationMs > 0L && rawItemMs > (expectedDurationMs * 1.35).toLong()) {
            return expectedDurationMs
        }
        return rawItemMs
    }

    private fun attachTimeObserver(player: AVPlayer) {
        detachTimeObserver()
        hasTriggeredNearEnd = false
        val interval = CMTimeMakeWithSeconds(0.25, 1000)
        timeObserverPlayer = player
        timeObserverToken = player.addPeriodicTimeObserverForInterval(
            interval = interval,
            queue = platform.darwin.dispatch_get_main_queue()
        ) { time ->
            try {
                val currentSec = CMTimeGetSeconds(time)
                if (currentSec.isNaN() || currentSec.isInfinite() || currentSec < 0.0) return@addPeriodicTimeObserverForInterval
                val currentMs = (currentSec * 1000.0).toLong()

                val currentItem = player.currentItem
                val durSec = if (currentItem != null) CMTimeGetSeconds(currentItem.duration) else Double.NaN
                val rawItemMs = if (!durSec.isNaN() && !durSec.isInfinite() && durSec > 0.0) {
                    (durSec * 1000.0).toLong()
                } else {
                    0L
                }
                val totalMs = resolveEffectiveDurationMs(rawItemMs)

                if (totalMs > 6000L && currentMs >= (totalMs - nearEndThresholdMs)) {
                    if (!hasTriggeredNearEnd) {
                        hasTriggeredNearEnd = true
                        onNearEndListener?.invoke()
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun attachItemObserver(playerItem: AVPlayerItem) {
        detachItemObserver()
        itemEndObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemDidPlayToEndTimeNotification,
            `object` = playerItem,
            queue = NSOperationQueue.mainQueue
        ) { _ ->
            AppLogger.d("AudioPlayer", "AVPlayerItem завершил воспроизведение трека")
            onCompletionListener?.invoke()
        }
        itemFailObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = AVPlayerItemFailedToPlayToEndTimeNotification,
            `object` = playerItem,
            queue = NSOperationQueue.mainQueue
        ) { notification ->
            val err = (notification?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey) as? NSError)
                ?.localizedDescription ?: "Ошибка воспроизведения потока"
            AppLogger.e("AudioPlayer", "AVPlayerItem завершился с ошибкой: $err")
            onErrorListener?.invoke(err)
        }
    }

    private fun detachItemObserver() {
        itemEndObserver?.let {
            NSNotificationCenter.defaultCenter.removeObserver(it)
        }
        itemEndObserver = null
        itemFailObserver?.let {
            NSNotificationCenter.defaultCenter.removeObserver(it)
        }
        itemFailObserver = null
    }

    private fun discardPlayer(player: AVPlayer) {
        try { player.pause() } catch (_: Throwable) {}
        try { player.replaceCurrentItemWithPlayerItem(null) } catch (_: Throwable) {}
    }

    private fun startIosCrossfade(
        newPlayer: AVPlayer,
        crossfadeMs: Long,
        newDelegate: AudioResourceLoaderDelegate? = null,
        initialExpectedDurationMs: Long = 0L,
    ) {
        crossfadeJob?.cancel()
        // Быстрое переключение треков: если предыдущий кроссфейд ещё не завершился, прежний «затухающий»
        // плеер немедленно глушим. Иначе он остаётся без ссылки и продолжает звучать поверх новых треков.
        val staleFading = fadingAvPlayer
        fadingAvPlayer = null
        if (staleFading != null && staleFading !== newPlayer) discardPlayer(staleFading)
        fadingResourceLoaderDelegate?.cancelAll()
        fadingResourceLoaderDelegate = null

        val outgoing = avPlayer
        val outgoingDelegate = currentResourceLoaderDelegate
        val canCrossfade = outgoing != null && outgoing !== newPlayer && crossfadeMs > 0L
        expectedDurationMs = initialExpectedDurationMs.coerceAtLeast(0L)

        if (canCrossfade && outgoing != null) {
            fadingTrackGain = activeTrackGain
            fadingAvPlayer = outgoing
            fadingResourceLoaderDelegate = outgoingDelegate
            avPlayer = newPlayer
            currentResourceLoaderDelegate = newDelegate
            attachTimeObserver(newPlayer)
            // Уходящий плеер продолжает звучать с текущей громкостью, пока новый плеер подготавливает и буферизует поток
            try { newPlayer.volume = 0f } catch (_: Throwable) {}

            val stepIntervalMs = 40L
            val steps = (crossfadeMs / stepIntervalMs).toInt().coerceAtLeast(1)

            crossfadeJob = playerScope.launch {
                // 1. Ожидаем, пока новый плеер реально начнет отдавать звук (буферизация чанков и старт ЦАП)
                var waitAttempts = 0
                while (waitAttempts < 60) {
                    val isNewPlaying = (newPlayer.timeControlStatus == AVPlayerTimeControlStatusPlaying) ||
                            ((newPlayer.rate) > 0f && CMTimeGetSeconds(newPlayer.currentTime()) > 0.02)
                    if (isNewPlaying) break
                    delay(50)
                    waitAttempts++
                }

                // 2. Только когда новый плеер физически зазвучал — плавно убавляем старый и наращиваем новый
                for (step in 1..steps) {
                    delay(stepIntervalMs)
                    val t = step.toFloat() / steps
                    val outFactor = kotlin.math.cos(t * (kotlin.math.PI / 2)).toFloat().coerceIn(0f, 1f)
                    val inFactor = kotlin.math.sin(t * (kotlin.math.PI / 2)).toFloat().coerceIn(0f, 1f)

                    val outGain = (volumeToGain(currentVolume * outFactor) * fadingTrackGain).coerceIn(0f, 1f)
                    val inGain = (volumeToGain(currentVolume * inFactor) * activeTrackGain).coerceIn(0f, 1f)

                    try { fadingAvPlayer?.volume = outGain } catch (_: Throwable) {}
                    try { newPlayer.volume = inGain } catch (_: Throwable) {}
                }

                fadingAvPlayer?.let { discardPlayer(it) }
                fadingAvPlayer = null
                fadingResourceLoaderDelegate?.cancelAll()
                fadingResourceLoaderDelegate = null
                newPlayer.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
            }
        } else {
            if (outgoing != null && outgoing !== newPlayer) discardPlayer(outgoing)
            if (outgoingDelegate !== newDelegate) outgoingDelegate?.cancelAll()
            fadingAvPlayer = null
            fadingResourceLoaderDelegate = null
            avPlayer = newPlayer
            currentResourceLoaderDelegate = newDelegate
            attachTimeObserver(newPlayer)
            newPlayer.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
        }
    }

    actual fun playFromBytes(bytes: ByteArray) = playFromBytes(bytes, 0L)

    actual fun playFromBytes(bytes: ByteArray, crossfadeMs: Long) {
        val ext = when {
            bytes.size >= 8 && bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
                    bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte() -> ".m4a"
            bytes.size >= 4 && bytes[0] == 'f'.code.toByte() && bytes[1] == 'L'.code.toByte() &&
                    bytes[2] == 'a'.code.toByte() && bytes[3] == 'C'.code.toByte() -> ".flac"
            else -> ".mp3"
        }
        val tmpPath = "${NSTemporaryDirectory()}ya_audio_${NSUUID.UUID().UUIDString}$ext"
        bytes.usePinned { pinned ->
            val data = NSData.create(bytes = pinned.addressOf(0), length = bytes.size.toULong())
            data.writeToFile(tmpPath, atomically = true)
        }
        tempFilePath = tmpPath
        playFileInternal(tmpPath, crossfadeMs)
    }

    actual fun playFromFile(filePath: String) = playFromFile(filePath, 0L)

    actual fun playFromFile(filePath: String, crossfadeMs: Long) {
        playFileInternal(filePath, crossfadeMs)
    }

    actual fun playFromUrl(url: String) = playFromUrl(url, 0L)

    actual fun playFromUrl(url: String, crossfadeMs: Long) {
        try {
            activateAudioSession()

            var newDelegate: AudioResourceLoaderDelegate? = null
            val playerItem = if (url.startsWith("yamusic-stream://")) {
                val nsUrl = NSURL.URLWithString(url) ?: return
                val queryParams = parseQueryParams(url)
                val trackIdWithExt = url.substringAfter("yamusic-stream://stream/").substringBefore("?")
                val trackId = trackIdWithExt.substringBeforeLast(".")
                val quality = queryParams["quality"] ?: "1"
                val title = queryParams["title"] ?: ""
                val artist = queryParams["artist"] ?: ""

                val delegate = LocalStreamProxy.createResourceLoaderDelegate(trackId, quality, title, artist)
                if (delegate != null) {
                    newDelegate = delegate
                    val asset = AVURLAsset(uRL = nsUrl, options = null)
                    val queue = dispatch_queue_create("io.github.audiz.resourceloader", null)
                    asset.resourceLoader.setDelegate(delegate, queue)
                    AppLogger.d("AudioPlayer", "Запуск воспроизведения через каноничный AVAssetResourceLoaderDelegate для трека $trackId ($quality)")
                    AVPlayerItem(asset = asset)
                } else {
                    AVPlayerItem(uRL = nsUrl)
                }
            } else {
                val nsUrl = NSURL.URLWithString(url) ?: return
                AVPlayerItem(uRL = nsUrl)
            }

            attachItemObserver(playerItem)
            IosAudioTapRegistry.attacher?.attachTap(playerItem)
            val newPlayer = AVPlayer(playerItem = playerItem)
            if (crossfadeMs > 0L && (avPlayer?.rate ?: 0f) > 0f) {
                newPlayer.volume = 0f
            } else {
                newPlayer.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
            }
            newPlayer.play()
            startIosCrossfade(newPlayer, crossfadeMs, newDelegate)
            onPlaybackStartedListener?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Ошибка воспроизведения url: ${e.message}", e)
        }
    }

    private fun parseQueryParams(url: String): Map<String, String> {
        val query = url.substringAfter("?", "")
        if (query.isEmpty()) return emptyMap()
        return query.split("&").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx != -1) {
                val key = part.substring(0, idx)
                val value = part.substring(idx + 1)
                key to decodeQueryParam(value)
            } else null
        }.toMap()
    }

    private fun decodeQueryParam(s: String): String {
        if (!s.contains('%') && !s.contains('+')) return s
        return try {
            val bytes = mutableListOf<Byte>()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '+' -> {
                        bytes.add(' '.code.toByte())
                        i++
                    }
                    c == '%' && i + 2 < s.length -> {
                        val hex = s.substring(i + 1, i + 3)
                        val byteVal = hex.toIntOrNull(16)
                        if (byteVal != null) {
                            bytes.add(byteVal.toByte())
                            i += 3
                        } else {
                            val charBytes = c.toString().encodeToByteArray()
                            for (b in charBytes) bytes.add(b)
                            i++
                        }
                    }
                    else -> {
                        val charBytes = c.toString().encodeToByteArray()
                        for (b in charBytes) bytes.add(b)
                        i++
                    }
                }
            }
            bytes.toByteArray().decodeToString()
        } catch (_: Throwable) {
            s
        }
    }

    private fun playFileInternal(filePath: String, crossfadeMs: Long = 0L) {
        try {
            activateAudioSession()
            val resolvedPath = resolveIosLocalPath(filePath)
            val mp4DurationMs = extractIosMp4DurationMs(resolvedPath)
            val url = NSURL.fileURLWithPath(resolvedPath)
            val playerItem = AVPlayerItem(uRL = url)
            attachItemObserver(playerItem)
            IosAudioTapRegistry.attacher?.attachTap(playerItem)
            val newPlayer = AVPlayer(playerItem = playerItem)
            if (crossfadeMs > 0L && (avPlayer?.rate ?: 0f) > 0f) {
                newPlayer.volume = 0f
            } else {
                newPlayer.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
            }
            newPlayer.play()
            startIosCrossfade(newPlayer, crossfadeMs, initialExpectedDurationMs = mp4DurationMs)
            onPlaybackStartedListener?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLogger.e("AudioPlayer", "Ошибка воспроизведения файла: ${e.message}", e)
        }
    }

    actual fun pause() {
        avPlayer?.pause()
        fadingAvPlayer?.pause()
    }

    actual fun resume(): Boolean {
        val player = avPlayer ?: return false
        if (!activateAudioSession()) return false
        player.play()
        fadingAvPlayer?.play()
        return true
    }

    actual fun stop() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        try {
            fadingAvPlayer?.pause()
        } catch (_: Throwable) {}
        fadingAvPlayer = null

        detachItemObserver()
        detachTimeObserver()
        expectedDurationMs = 0L
        avPlayer?.pause()
        avPlayer = null
        fadingResourceLoaderDelegate?.cancelAll()
        fadingResourceLoaderDelegate = null
        currentResourceLoaderDelegate?.cancelAll()
        currentResourceLoaderDelegate = null
        IosSpectrumFeed.reset()
        AudioVisualizer.reset()
        tempFilePath?.let {
            platform.Foundation.NSFileManager.defaultManager.removeItemAtPath(it, null)
            tempFilePath = null
        }
    }

    actual fun isPlaying(): Boolean {
        val isMainPlaying = (avPlayer?.timeControlStatus == AVPlayerTimeControlStatusPlaying) ||
                ((avPlayer?.rate ?: 0f) > 0f)
        val isFadingPlaying = (fadingAvPlayer?.rate ?: 0f) > 0f
        return isMainPlaying || isFadingPlaying
    }

    actual fun getDurationMs(): Long {
        val currentItem = avPlayer?.currentItem ?: return expectedDurationMs.coerceAtLeast(0L)
        val seconds = CMTimeGetSeconds(currentItem.duration)
        val rawMs = if (seconds.isNaN() || seconds.isInfinite() || seconds <= 0.0) 0L else (seconds * 1000).toLong()
        return resolveEffectiveDurationMs(rawMs)
    }

    actual fun getCurrentPositionMs(): Long {
        val player = avPlayer ?: return 0L
        val seconds = CMTimeGetSeconds(player.currentTime())
        return if (seconds.isNaN() || seconds.isInfinite()) 0L else (seconds * 1000).toLong()
    }

    actual fun seekTo(positionMs: Long) {
        val seconds = positionMs / 1000.0
        val targetTime = CMTimeMakeWithSeconds(seconds, 1000)
        IosSpectrumFeed.reset()
        AudioVisualizer.clearDelayQueue()
        avPlayer?.seekToTime(targetTime)
    }

    private var currentVolume: Float = 1f
    private var activeTrackGain: Float = 1f
    private var fadingTrackGain: Float = 1f

    actual fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        if (crossfadeJob?.isActive != true) {
            avPlayer?.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
        }
    }

    actual fun setTrackGain(gain: Float, resetAll: Boolean) {
        activeTrackGain = gain.coerceIn(0.1f, 3.0f)
        if (crossfadeJob?.isActive != true) {
            avPlayer?.volume = (volumeToGain(currentVolume) * activeTrackGain).coerceIn(0f, 1f)
        }
    }

    actual fun setOnCompletionListener(listener: (() -> Unit)?) {
        onCompletionListener = listener
    }

    actual fun setOnInterruptionListener(listener: ((shouldPause: Boolean, canResume: Boolean) -> Unit)?) {
        onInterruptionListener = listener
    }

    actual fun setOnErrorListener(listener: ((error: String) -> Unit)?) {
        onErrorListener = listener
    }

    actual fun setOnPlaybackStartedListener(listener: (() -> Unit)?) {
        onPlaybackStartedListener = listener
    }

    actual fun release() {
        stop()
        playerScope.cancel()
        interruptionObserver?.let {
            NSNotificationCenter.defaultCenter.removeObserver(it)
        }
        interruptionObserver = null
        routeChangeObserver?.let {
            NSNotificationCenter.defaultCenter.removeObserver(it)
        }
        routeChangeObserver = null
    }
}
