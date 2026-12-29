package app.voinalyzer.cmp.audio

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.concurrent.thread
import kotlin.math.max

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun formatOneDecimal(value: Double): String = String.format(Locale.US, "%.1f", value)
actual fun formatTwoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)

actual class PlatformAudioRecorder actual constructor() {
    private val active = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var line: TargetDataLine? = null
    private val bufferLock = Any()
    private var recorded = FloatArray(0)
    private var recordedSize = 0
    private var currentSr = 48000

    actual val isRecording: Boolean
        get() = active.get()

    actual val sampleRateHz: Int
        get() = currentSr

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

        val rates = intArrayOf(48000, 44100, 16000)
        var openedLine: TargetDataLine? = null
        var chosenSr = 48000

        for (sr in rates) {
            try {
                val fmt = AudioFormat(sr.toFloat(), 16, 1, true, false)
                val info = DataLine.Info(TargetDataLine::class.java, fmt)
                if (!AudioSystem.isLineSupported(info)) continue
                val tdl = AudioSystem.getLine(info) as TargetDataLine
                tdl.open(fmt, sr / 5 * 2)
                tdl.start()
                openedLine = tdl
                chosenSr = sr
                break
            } catch (_: Throwable) {
                // try next sample rate
            }
        }

        if (openedLine == null) {
            active.set(false)
            onError("无法打开桌面麦克风（Java Sound TargetDataLine），请检查系统麦克风设备。")
            return
        }

        line = openedLine
        currentSr = chosenSr

        val liveWindowSamples = (chosenSr * 0.16).toInt().coerceAtLeast(2048)
        val liveHopSamples = (chosenSr * 0.08).toInt().coerceAtLeast(1024)
        val ring = FloatArray(liveWindowSamples)
        var ringPos = 0
        var ringFilled = 0
        var sinceEmit = 0

        workerThread = thread(start = true, isDaemon = true, name = "VoinalyzerDesktopAudio") {
            val byteBuf = ByteArray(4096)
            try {
                while (active.get()) {
                    val bytesRead = openedLine.read(byteBuf, 0, byteBuf.size)
                    if (bytesRead <= 1) continue
                    val n = bytesRead / 2

                    if (recordBuffer) {
                        synchronized(bufferLock) {
                            val needed = recordedSize + n
                            if (needed > recorded.size) {
                                val nextCap = max(needed, recorded.size * 2 + chosenSr * 5)
                                recorded = recorded.copyOf(nextCap)
                            }
                            for (i in 0 until n) {
                                val lo = byteBuf[i * 2].toInt() and 0xFF
                                val hi = byteBuf[i * 2 + 1].toInt()
                                val sample = ((hi shl 8) or lo).toShort()
                                recorded[recordedSize++] = sample / 32768f
                            }
                        }
                    }

                    for (i in 0 until n) {
                        val lo = byteBuf[i * 2].toInt() and 0xFF
                        val hi = byteBuf[i * 2 + 1].toInt()
                        val sample = ((hi shl 8) or lo).toShort()
                        ring[ringPos] = sample / 32768f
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
                    onError("桌面录音线程异常：${t.message ?: "未知错误"}")
                }
            } finally {
                try {
                    openedLine.stop()
                } catch (_: Throwable) {
                }
                try {
                    openedLine.close()
                } catch (_: Throwable) {
                }
                line = null
                active.set(false)
            }
        }
    }

    actual fun stop(): Pair<FloatArray, Int> {
        active.set(false)
        try {
            line?.stop()
            line?.close()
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
