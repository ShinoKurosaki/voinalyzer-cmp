package app.voinalyzer.cmp.io

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Multiplatform WAV decoder & encoder.
 * Supports 8-bit unsigned PCM, 16-bit signed PCM, 24-bit signed PCM,
 * 32-bit signed PCM, and 32-bit IEEE float PCM (mono or multi-channel downmixed to mono).
 */
object WavCodec {

    data class DecodedAudio(
        val samples: FloatArray,
        val sampleRate: Int,
        val channels: Int,
        val bitsPerSample: Int,
    )

    fun decode(bytes: ByteArray): DecodedAudio {
        require(bytes.size >= 44) { "WAV 文件过短，无法解析音频头。" }
        val riff = ascii(bytes, 0, 4)
        val wave = ascii(bytes, 8, 4)
        require(riff == "RIFF" && wave == "WAVE") { "目前仅支持标准 RIFF/WAVE (.wav) 格式文件。" }

        var pos = 12
        var audioFormat = 1
        var numChannels = 1
        var sampleRate = 44100
        var bitsPerSample = 16
        var dataStart = -1
        var dataSize = 0

        while (pos + 8 <= bytes.size) {
            val chunkId = ascii(bytes, pos, 4)
            val chunkSize = readIntLE(bytes, pos + 4).coerceAtLeast(0)
            val payloadStart = pos + 8
            if (payloadStart > bytes.size) break
            val safeSize = min(chunkSize, bytes.size - payloadStart)

            when (chunkId) {
                "fmt " -> {
                    if (safeSize >= 16) {
                        audioFormat = readUShortLE(bytes, payloadStart)
                        numChannels = readUShortLE(bytes, payloadStart + 2).coerceAtLeast(1)
                        sampleRate = readIntLE(bytes, payloadStart + 4).coerceIn(4000, 384000)
                        bitsPerSample = readUShortLE(bytes, payloadStart + 14)
                        // WAVE_FORMAT_EXTENSIBLE (0xFFFE)
                        if (audioFormat == 0xFFFE && safeSize >= 40) {
                            audioFormat = readUShortLE(bytes, payloadStart + 24)
                        }
                    }
                }
                "data" -> {
                    dataStart = payloadStart
                    dataSize = safeSize
                    break
                }
            }
            pos = payloadStart + chunkSize + (chunkSize and 1)
        }

        require(dataStart >= 0 && dataSize > 0) { "WAV 文件中未找到有效音频数据块 (data)。" }
        require(audioFormat == 1 || audioFormat == 3) { "不支持的 WAV 编码格式 (format=$audioFormat)，请使用 PCM 或 IEEE Float WAV。" }

        val bytesPerSample = (bitsPerSample / 8).coerceAtLeast(1)
        val frameBytes = bytesPerSample * numChannels
        val totalFrames = dataSize / frameBytes
        val out = FloatArray(totalFrames)

        var idx = dataStart
        for (frame in 0 until totalFrames) {
            var sum = 0.0f
            for (ch in 0 until numChannels) {
                val sample = when {
                    audioFormat == 3 && bitsPerSample == 32 -> Float.fromBits(readIntLE(bytes, idx))
                    bitsPerSample == 8 -> ((bytes[idx].toInt() and 0xFF) - 128) / 128.0f
                    bitsPerSample == 16 -> readShortLE(bytes, idx) / 32768.0f
                    bitsPerSample == 24 -> readInt24LE(bytes, idx) / 8388608.0f
                    bitsPerSample == 32 -> (readIntLE(bytes, idx) / 2147483648.0).toFloat()
                    else -> throw IllegalArgumentException("不支持的位深：$bitsPerSample bit")
                }
                sum += sample
                idx += bytesPerSample
            }
            out[frame] = (sum / numChannels).coerceIn(-1.0f, 1.0f)
        }

        return DecodedAudio(out, sampleRate, numChannels, bitsPerSample)
    }

    fun encodeMonoPcm16(samples: FloatArray, sampleRate: Int): ByteArray {
        val dataBytes = samples.size * 2
        val out = ByteArray(44 + dataBytes)
        writeAscii(out, 0, "RIFF")
        writeIntLE(out, 4, 36 + dataBytes)
        writeAscii(out, 8, "WAVE")
        writeAscii(out, 12, "fmt ")
        writeIntLE(out, 16, 16)
        writeShortLE(out, 20, 1) // PCM
        writeShortLE(out, 22, 1) // Mono
        writeIntLE(out, 24, sampleRate)
        writeIntLE(out, 28, sampleRate * 2)
        writeShortLE(out, 32, 2)
        writeShortLE(out, 34, 16)
        writeAscii(out, 36, "data")
        writeIntLE(out, 40, dataBytes)
        var p = 44
        for (s in samples) {
            val v = (s.coerceIn(-1.0f, 1.0f) * 32767.0f).roundToInt().coerceIn(-32768, 32767)
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        CharArray(len) { i -> (b[off + i].toInt() and 0xFF).toChar() }.concatToString()

    private fun readUShortLE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readShortLE(b: ByteArray, off: Int): Short = readUShortLE(b, off).toShort()

    private fun readInt24LE(b: ByteArray, off: Int): Int {
        val v = (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16)
        return if ((v and 0x800000) != 0) v or -0x1000000 else v
    }

    private fun readIntLE(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun writeAscii(b: ByteArray, off: Int, s: String) {
        for (i in s.indices) b[off + i] = s[i].code.toByte()
    }

    private fun writeShortLE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun writeIntLE(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = ((v shr 16) and 0xFF).toByte()
        b[off + 3] = ((v shr 24) and 0xFF).toByte()
    }
}
