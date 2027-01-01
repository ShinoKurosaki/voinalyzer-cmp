package app.voinalyzer.cmp.audio

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent
import kotlin.concurrent.thread
import kotlin.math.max

actual class PlatformAudioPlayer actual constructor() {
    private var clip: Clip? = null
    private val playingFlag = AtomicBoolean(false)
    private var pausedFlag = false
    private var loadedPath: String? = null
    private var onProgressCb: ((Double, Double) -> Unit)? = null
    private var onCompleteCb: (() -> Unit)? = null

    actual val isPlaying: Boolean
        get() = playingFlag.get()

    actual val currentPath: String?
        get() = loadedPath

    actual fun play(
        wavPath: String,
        onProgress: (positionSec: Double, durationSec: Double) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit,
    ) {
        stop()
        val f = File(wavPath)
        if (!f.exists() || f.length() < 44L) {
            onError("录音文件不存在")
            return
        }
        onProgressCb = onProgress
        onCompleteCb = onComplete
        loadedPath = wavPath
        pausedFlag = false

        try {
            val stream = AudioSystem.getAudioInputStream(f)
            val newClip = AudioSystem.getClip()
            newClip.open(stream)
            stream.close()
            newClip.addLineListener { ev ->
                if (ev.type == LineEvent.Type.STOP && !pausedFlag && playingFlag.getAndSet(false)) {
                    val dur = max(1L, newClip.microsecondLength) / 1_000_000.0
                    onProgressCb?.invoke(dur, dur)
                    onCompleteCb?.invoke()
                }
            }
            clip = newClip
            playingFlag.set(true)
            newClip.start()
            startProgressLoop(newClip)
        } catch (t: Throwable) {
            playingFlag.set(false)
            loadedPath = null
            onError("播放失败：${t.message ?: "音频设备不可用"}")
        }
    }

    private fun startProgressLoop(activeClip: Clip) {
        thread(start = true, isDaemon = true, name = "VoinalyzerDesktopPlayback") {
            while (playingFlag.get() && clip === activeClip) {
                try {
                    val pos = activeClip.microsecondPosition / 1_000_000.0
                    val dur = max(1L, activeClip.microsecondLength) / 1_000_000.0
                    onProgressCb?.invoke(pos, dur)
                    Thread.sleep(80)
                } catch (_: Throwable) {
                    break
                }
            }
        }
    }

    actual fun pause() {
        val c = clip ?: return
        pausedFlag = true
        playingFlag.set(false)
        try {
            c.stop()
        } catch (_: Throwable) {
        }
    }

    actual fun resume() {
        val c = clip ?: return
        pausedFlag = false
        if (c.microsecondPosition >= c.microsecondLength) {
            c.microsecondPosition = 0L
        }
        playingFlag.set(true)
        c.start()
        startProgressLoop(c)
    }

    actual fun seekTo(seconds: Double) {
        val c = clip ?: return
        val targetUs = (seconds * 1_000_000.0).toLong().coerceIn(0L, max(0L, c.microsecondLength))
        c.microsecondPosition = targetUs
        onProgressCb?.invoke(targetUs / 1_000_000.0, max(1L, c.microsecondLength) / 1_000_000.0)
    }

    actual fun stop() {
        pausedFlag = true
        playingFlag.set(false)
        val c = clip
        clip = null
        loadedPath = null
        if (c != null) {
            try {
                c.stop()
            } catch (_: Throwable) {
            }
            try {
                c.close()
            } catch (_: Throwable) {
            }
        }
    }

    actual fun release() {
        stop()
    }
}
