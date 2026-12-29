package app.voinalyzer.cmp.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.max

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatOneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
actual fun formatTwoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)

actual class PlatformAudioRecorder actual constructor() {
    private val active = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private val bufferLock = Any()
    private var recorded = FloatArray(0)
    private var recordedSize = 0
    private var currentSr = 48000

    actual val isRecording: Boolean
        get() = active.get()

    actual val sampleRateHz: Int
        get() = currentSr

    @SuppressLint("MissingPermission")
    actual fun start(
        recordBuffer: Boolean,
        onLiveChunk: (FloatArray, Int) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (active.getAndSet(true)) return

        synchronized(bufferLock) {
            recorded = if (recordBuffer) FloatArray(48000 * 15) else FloatArray(0)
            recordedSize = 0
        }

        val sources = intArrayOf(
            MediaRecorder.AudioSource.UNPROCESSED,
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        val rates = intArrayOf(48000, 44100, 16000)

        var chosen: AudioRecord? = null
        var chosenSr = 48000
        var chosenBufBytes = 0

        outer@ for (sr in rates) {
            val minBuf = AudioRecord.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) continue
            val bufBytes = max(minBuf * 2, sr / 10 * 2) // >= 100ms
            for (src in sources) {
                try {
                    val rec = AudioRecord(
                        src,
                        sr,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufBytes,
                    )
                    if (rec.state == AudioRecord.STATE_INITIALIZED) {
                        chosen = rec
                        chosenSr = sr
                        chosenBufBytes = bufBytes
                        break@outer
                    } else {
                        rec.release()
                    }
                } catch (_: Throwable) {
                    // Try next source / rate
                }
            }
        }

        if (chosen == null) {
            active.set(false)
            onError("无法初始化安卓原生麦克风（AudioRecord），请检查录音权限是否已开启。")
            return
        }

        audioRecord = chosen
        currentSr = chosenSr

        try {
            chosen.startRecording()
        } catch (t: Throwable) {
            chosen.release()
            audioRecord = null
            active.set(false)
            onError("启动麦克风采集失败：${t.message ?: "权限不足或设备被占用"}")
            return
        }

        val liveWindowSamples = (chosenSr * 0.16).toInt().coerceAtLeast(2048)
        val liveHopSamples = (chosenSr * 0.08).toInt().coerceAtLeast(1024)
        val ring = FloatArray(liveWindowSamples)
        var ringPos = 0
        var ringFilled = 0
        var sinceEmit = 0

        workerThread = thread(start = true, isDaemon = true, name = "VoinalyzerAudioRecord") {
            val shortBuf = ShortArray(max(1024, chosenBufBytes / 4))
            try {
                while (active.get()) {
                    val n = chosen.read(shortBuf, 0, shortBuf.size)
                    if (n <= 0) continue

                    if (recordBuffer) {
                        synchronized(bufferLock) {
                            val needed = recordedSize + n
                            if (needed > recorded.size) {
                                val nextCap = max(needed, recorded.size * 2 + chosenSr * 5)
                                recorded = recorded.copyOf(nextCap)
                            }
                            for (i in 0 until n) {
                                recorded[recordedSize++] = shortBuf[i] / 32768f
                            }
                        }
                    }

                    for (i in 0 until n) {
                        ring[ringPos] = shortBuf[i] / 32768f
                        ringPos = (ringPos + 1) % liveWindowSamples
                        if (ringFilled < liveWindowSamples) ringFilled++
                        sinceEmit++
                        if (sinceEmit >= liveHopSamples && ringFilled >= liveWindowSamples) {
                            sinceEmit = 0
                            val ordered = FloatArray(liveWindowSamples)
                            val tailLen = liveWindowSamples - ringPos
                            ring.copyInto(ordered, 0, ringPos, liveWindowSamples)
                            if (ringPos > 0) ring.copyInto(ordered, tailLen, 0, ringPos)
                            onLiveChunk(ordered, chosenSr)
                        }
                    }
                }
            } catch (t: Throwable) {
                if (active.get()) {
                    onError("录音线程中断：${t.message ?: "未知错误"}")
                }
            } finally {
                try {
                    chosen.stop()
                } catch (_: Throwable) {
                }
                try {
                    chosen.release()
                } catch (_: Throwable) {
                }
                audioRecord = null
                active.set(false)
            }
        }
    }

    actual fun stop(): Pair<FloatArray, Int> {
        active.set(false)
        try {
            audioRecord?.stop()
        } catch (_: Throwable) {
        }
        try {
            workerThread?.join(450)
        } catch (_: Throwable) {
        }
        workerThread = null
        val out = synchronized(bufferLock) {
            recorded.copyOf(recordedSize)
        }
        return out to currentSr
    }
}
