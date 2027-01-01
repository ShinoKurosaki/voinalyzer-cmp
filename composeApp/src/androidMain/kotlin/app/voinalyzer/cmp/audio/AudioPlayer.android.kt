package app.voinalyzer.cmp.audio

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max

actual class PlatformAudioPlayer actual constructor() {
    private var mp: MediaPlayer? = null
    private val playingFlag = AtomicBoolean(false)
    private var progressThread: Thread? = null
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

        try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(f.absolutePath)
                setOnCompletionListener {
                    playingFlag.set(false)
                    val dur = max(0, duration) / 1000.0
                    onProgressCb?.invoke(dur, dur)
                    onCompleteCb?.invoke()
                }
                setOnErrorListener { _, what, extra ->
                    playingFlag.set(false)
                    onError("播放失败 ($what/$extra)")
                    true
                }
                prepare()
                start()
            }
            mp = player
            playingFlag.set(true)
            startProgressLoop(player)
        } catch (t: Throwable) {
            playingFlag.set(false)
            loadedPath = null
            onError("播放失败：${t.message ?: "未知错误"}")
        }
    }

    private fun startProgressLoop(player: MediaPlayer) {
        progressThread = thread(start = true, isDaemon = true, name = "VoinalyzerPlayback") {
            while (playingFlag.get() && mp === player) {
                try {
                    val pos = max(0, player.currentPosition) / 1000.0
                    val dur = max(1, player.duration) / 1000.0
                    onProgressCb?.invoke(pos, dur)
                    Thread.sleep(80)
                } catch (_: Throwable) {
                    break
                }
            }
        }
    }

    actual fun pause() {
        val player = mp ?: return
        try {
            if (player.isPlaying) player.pause()
        } catch (_: Throwable) {
        }
        playingFlag.set(false)
    }

    actual fun resume() {
        val player = mp ?: return
        try {
            if (!player.isPlaying) {
                player.start()
                playingFlag.set(true)
                startProgressLoop(player)
            }
        } catch (_: Throwable) {
        }
    }

    actual fun seekTo(seconds: Double) {
        val player = mp ?: return
        try {
            val ms = (seconds * 1000.0).toInt().coerceIn(0, max(0, player.duration))
            player.seekTo(ms)
            onProgressCb?.invoke(ms / 1000.0, max(1, player.duration) / 1000.0)
        } catch (_: Throwable) {
        }
    }

    actual fun stop() {
        playingFlag.set(false)
        val player = mp
        mp = null
        loadedPath = null
        if (player != null) {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Throwable) {
            }
            try {
                player.release()
            } catch (_: Throwable) {
            }
        }
        progressThread = null
    }

    actual fun release() {
        stop()
    }
}
