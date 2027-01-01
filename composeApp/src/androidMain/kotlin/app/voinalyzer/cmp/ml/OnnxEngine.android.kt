package app.voinalyzer.cmp.ml

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import app.voinalyzer.cmp.dsp.SignalMath
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.*

object AndroidContextHolder {
    @Volatile
    var appContext: Context? = null
}

actual object PlatformOnnxEngine {
    private val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private var vadSession: OrtSession? = null
    private var vadPathLoaded: String? = null

    private var genderSession: OrtSession? = null
    private var genderPathLoaded: String? = null
    private var genderInName: String? = null
    private var genderOutName: String? = null

    fun modelsDir(): File? {
        val ctx = AndroidContextHolder.appContext ?: return null
        val dir = File(ctx.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun ensureBundledSileroExtracted(): File? {
        val ctx = AndroidContextHolder.appContext ?: return null
        val dir = modelsDir() ?: return null
        val target = File(dir, "silero_vad.onnx")
        if (target.exists() && target.length() > 1000L) return target
        // Respect explicit user deletion marker
        if (File(dir, ".silero_deleted").exists()) return null
        return try {
            ctx.assets.open("models/silero_vad.onnx").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            if (target.exists() && target.length() > 1000L) target else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun findModel(vararg names: String): File? {
        if (names.contains("silero_vad.onnx")) {
            ensureBundledSileroExtracted()?.let { return it }
        }
        val dir = modelsDir() ?: return null
        for (n in names) {
            val f = File(dir, n)
            if (f.exists() && f.isFile && f.length() > 1000L) return f
        }
        return null
    }

    private fun findGenderModel(): File? {
        findModel("wav2vec2_large_age_gender_int8.onnx", "wav2vec2_age_gender.onnx")?.let { return it }
        val dir = modelsDir() ?: return null
        return dir.listFiles()?.firstOrNull {
            it.isFile && it.name.endsWith(".onnx", ignoreCase = true) &&
                (it.name.contains("wav2vec2", ignoreCase = true) || it.name.contains("gender", ignoreCase = true)) &&
                it.length() > 1000L
        }
    }

    private fun sizeMb(f: File?): Double? = f?.let { round(it.length() / (1024.0 * 1024.0) * 10.0) / 10.0 }

    actual fun getStatus(): OnnxStatus {
        val vadFile = findModel("silero_vad.onnx")
        val genderFile = findGenderModel()
        return OnnxStatus(
            sileroVadReady = vadFile != null,
            sileroVadSizeMb = sizeMb(vadFile),
            genderModelReady = genderFile != null,
            genderModelSizeMb = sizeMb(genderFile),
            modelDirHint = modelsDir()?.absolutePath ?: "files/models",
        )
    }

    @Synchronized
    private fun clearSlotCache(slot: OnnxModelSlot) {
        when (slot) {
            OnnxModelSlot.SILERO_VAD -> {
                runCatching { vadSession?.close() }
                vadSession = null
                vadPathLoaded = null
            }
            OnnxModelSlot.WAV2VEC2_GENDER -> {
                runCatching { genderSession?.close() }
                genderSession = null
                genderPathLoaded = null
                genderInName = null
                genderOutName = null
            }
        }
    }

    private fun resolveGenderOutputName(sess: OrtSession): String? {
        sess.outputNames.firstOrNull { it.contains("gender", ignoreCase = true) }?.let { return it }
        for ((name, info) in sess.outputInfo) {
            val ti = info.info as? TensorInfo ?: continue
            val lastDim = ti.shape.lastOrNull()
            if (lastDim == 2L || lastDim == 3L) return name
        }
        return null
    }

    @Synchronized
    actual fun validateAndInstallStagedModel(slot: OnnxModelSlot, stagedFilePath: String): Result<Double> {
        val dir = modelsDir() ?: return Result.failure(IllegalStateException("存储目录不可用"))
        val staged = File(stagedFilePath)
        if (!staged.exists() || staged.length() < 1024L) {
            return Result.failure(IllegalArgumentException("模型文件为空或不存在"))
        }
        return try {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setMemoryPatternOptimization(true)
            }
            env.createSession(staged.absolutePath, opts).use { testSess ->
                when (slot) {
                    OnnxModelSlot.SILERO_VAD -> {
                        if (!testSess.inputNames.contains("input") || !testSess.inputNames.contains("state")) {
                            throw IllegalArgumentException("不是有效的 Silero VAD v5 ONNX（需包含 input 与 state 节点）")
                        }
                    }
                    OnnxModelSlot.WAV2VEC2_GENDER -> {
                        if (testSess.inputNames.isEmpty() || testSess.outputNames.isEmpty()) {
                            throw IllegalArgumentException("模型缺少有效的输入或输出节点")
                        }
                        if (resolveGenderOutputName(testSess) == null) {
                            throw IllegalArgumentException("未检测到 2 维或 3 维性别输出头（支持 audEERING wav2vec2_age_gender）")
                        }
                    }
                }
            }
            clearSlotCache(slot)
            if (slot == OnnxModelSlot.SILERO_VAD) {
                File(dir, ".silero_deleted").delete()
            }
            val dest = File(dir, slot.fileName)
            if (dest.exists()) dest.delete()
            if (!staged.renameTo(dest)) {
                staged.inputStream().use { inp -> dest.outputStream().use { out -> inp.copyTo(out, 1024 * 1024) } }
                staged.delete()
            }
            Result.success(sizeMb(dest) ?: 0.0)
        } catch (t: Throwable) {
            runCatching { staged.delete() }
            Result.failure(IllegalArgumentException(t.message ?: "ONNX 校验失败"))
        }
    }

    @Synchronized
    actual fun deleteModel(slot: OnnxModelSlot): Boolean {
        clearSlotCache(slot)
        val dir = modelsDir() ?: return false
        var deleted = false
        val target = File(dir, slot.fileName)
        if (target.exists() && target.delete()) deleted = true
        if (slot == OnnxModelSlot.SILERO_VAD) {
            runCatching { File(dir, ".silero_deleted").writeText("1") }
        } else if (slot == OnnxModelSlot.WAV2VEC2_GENDER) {
            val alt = File(dir, "wav2vec2_age_gender.onnx")
            if (alt.exists() && alt.delete()) deleted = true
        }
        return deleted
    }

    @Synchronized
    private fun getOrLoadVadSession(): OrtSession? {
        val f = findModel("silero_vad.onnx") ?: return null
        if (vadSession != null && vadPathLoaded == f.absolutePath) return vadSession
        return try {
            val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            val s = env.createSession(f.absolutePath, opts)
            vadSession = s
            vadPathLoaded = f.absolutePath
            s
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    private fun getOrLoadGenderSession(): Triple<OrtSession, String, String>? {
        val f = findGenderModel() ?: return null
        if (genderSession != null && genderPathLoaded == f.absolutePath && genderInName != null && genderOutName != null) {
            return Triple(genderSession!!, genderInName!!, genderOutName!!)
        }
        return try {
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setMemoryPatternOptimization(true)
            }
            val s = env.createSession(f.absolutePath, opts)
            val inName = s.inputNames.firstOrNull() ?: return null
            val outName = resolveGenderOutputName(s) ?: return null
            genderSession = s
            genderPathLoaded = f.absolutePath
            genderInName = inName
            genderOutName = outName
            Triple(s, inName, outName)
        } catch (_: Throwable) {
            null
        }
    }

    actual fun detectSpeechSegments(samples: FloatArray, sampleRate: Int): OnnxVadResult? {
        val sess = getOrLoadVadSession() ?: return null
        return try {
            if (!sess.inputNames.contains("state")) return null
            val y16 = if (sampleRate == 16000) {
                samples
            } else {
                val ds = SignalMath.resampleLinear(DoubleArray(samples.size) { samples[it].toDouble() }, sampleRate.toDouble(), 16000.0)
                FloatArray(ds.size) { ds[it].toFloat() }
            }
            val totalSec = samples.size.toDouble() / sampleRate
            val chunkSize = 512
            val contextSize = 64
            var state = FloatArray(2 * 1 * 128)
            val context = FloatArray(contextSize)
            val probs = ArrayList<Float>(y16.size / chunkSize + 2)

            OnnxTensor.createTensor(env, 16000L).use { srTensor ->
                var start = 0
                while (start < y16.size) {
                    val x = FloatArray(contextSize + chunkSize)
                    context.copyInto(x, 0, 0, contextSize)
                    val avail = min(chunkSize, y16.size - start)
                    y16.copyInto(x, contextSize, start, start + avail)

                    OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1L, (contextSize + chunkSize).toLong())).use { inTensor ->
                        OnnxTensor.createTensor(env, FloatBuffer.wrap(state), longArrayOf(2L, 1L, 128L)).use { stateTensor ->
                            sess.run(mapOf("input" to inTensor, "state" to stateTensor, "sr" to srTensor)).use { result ->
                                probs.add(extractFirstFloat(result[0].value))
                                val nextState = flattenFloat3D(result[1].value)
                                if (nextState != null && nextState.size == state.size) state = nextState
                            }
                        }
                    }
                    x.copyInto(context, 0, x.size - contextSize, x.size)
                    start += chunkSize
                }
            }
            val hopSec = chunkSize.toDouble() / 16000.0
            val mask = BooleanArray(probs.size) { probs[it] > 0.40f }
            OnnxVadResult(segments = mergeAndPadSegments(mask, hopSec, totalSec), backend = "silero_vad_onnx")
        } catch (_: Throwable) {
            null
        }
    }

    actual fun predictGenderPerceptual(
        samples: FloatArray,
        sampleRate: Int,
        sliceCentersSec: List<Double>,
    ): OnnxPerceptualResult? {
        val (sess, inName, outName) = getOrLoadGenderSession() ?: return null
        if (sliceCentersSec.isEmpty()) return null
        return try {
            val y16 = if (sampleRate == 16000) {
                samples
            } else {
                val ds = SignalMath.resampleLinear(DoubleArray(samples.size) { samples[it].toDouble() }, sampleRate.toDouble(), 16000.0)
                FloatArray(ds.size) { ds[it].toFloat() }
            }
            val maxSlices = 10
            val chosen = if (sliceCentersSec.size > maxSlices) {
                val step = (sliceCentersSec.size - 1).toDouble() / (maxSlices - 1)
                List(maxSlices) { i -> sliceCentersSec[(i * step).toInt().coerceIn(0, sliceCentersSec.lastIndex)] }
            } else sliceCentersSec

            val halfWin = 16000
            val scores = mutableListOf<Pair<Double, Double>>()
            for (centerSec in chosen) {
                val cIdx = (centerSec * 16000.0).toInt()
                val s0 = max(0, cIdx - halfWin)
                val s1 = min(y16.size, cIdx + halfWin)
                if (s1 - s0 < 4000) continue
                val seg = FloatArray(s1 - s0)
                var mean = 0.0
                for (i in seg.indices) mean += y16[s0 + i]
                mean /= seg.size
                var varSum = 0.0
                for (i in seg.indices) {
                    val d = y16[s0 + i] - mean
                    varSum += d * d
                }
                val invStd = (1.0 / sqrt(varSum / seg.size + 1e-7)).toFloat()
                for (i in seg.indices) seg[i] = ((y16[s0 + i] - mean) * invStd).toFloat()

                OnnxTensor.createTensor(env, FloatBuffer.wrap(seg), longArrayOf(1L, seg.size.toLong())).use { inTensor ->
                    sess.run(mapOf(inName to inTensor), setOf(outName)).use { result ->
                        val raw = flattenFloatAny(result[0].value) ?: return@use
                        if (raw.size < 2) return@use
                        val probs = toProbs(raw)
                        val denom = probs[0] + probs[1]
                        val pct = if (denom > 1e-9) (probs[0] / denom * 100.0).coerceIn(0.0, 100.0) else 50.0
                        scores.add(centerSec to pct)
                    }
                }
            }
            if (scores.isEmpty()) return null
            val med = SignalMath.median(scores.map { it.second }) ?: return null
            OnnxPerceptualResult(med, scores, "wav2vec2_age_gender_onnx")
        } catch (_: Throwable) {
            null
        }
    }

    private fun toProbs(raw: DoubleArray): DoubleArray {
        val sum = raw.sum()
        if (raw.all { it in 0.0..1.0 } && abs(sum - 1.0) < 0.05) return raw
        val maxV = raw.maxOrNull() ?: 0.0
        val exps = DoubleArray(raw.size) { exp((raw[it] - maxV).coerceIn(-40.0, 40.0)) }
        val eSum = exps.sum() + 1e-12
        return DoubleArray(raw.size) { exps[it] / eSum }
    }

    private fun extractFirstFloat(v: Any?): Float = when (v) {
        is Float -> v
        is FloatArray -> v.firstOrNull() ?: 0f
        is Array<*> -> extractFirstFloat(v.firstOrNull())
        else -> 0f
    }

    private fun flattenFloat3D(v: Any?): FloatArray? {
        val a1 = v as? Array<*> ?: return null
        val out = ArrayList<Float>(256)
        for (p1 in a1) {
            val a2 = p1 as? Array<*> ?: continue
            for (p2 in a2) {
                val fa = p2 as? FloatArray ?: continue
                for (x in fa) out.add(x)
            }
        }
        return out.toFloatArray()
    }

    private fun flattenFloatAny(v: Any?): DoubleArray? {
        val out = ArrayList<Double>()
        fun walk(obj: Any?) {
            when (obj) {
                is Float -> out.add(obj.toDouble())
                is Double -> out.add(obj)
                is FloatArray -> for (x in obj) out.add(x.toDouble())
                is DoubleArray -> for (x in obj) out.add(x)
                is Array<*> -> for (x in obj) walk(x)
            }
        }
        walk(v)
        return if (out.isEmpty()) null else out.toDoubleArray()
    }

    private fun mergeAndPadSegments(
        mask: BooleanArray,
        hopSec: Double,
        totalSec: Double,
        minSpeechSec: Double = 0.12,
        minSilenceSec: Double = 0.18,
        padSec: Double = 0.04,
    ): List<Pair<Double, Double>> {
        val raw = mutableListOf<Pair<Double, Double>>()
        var inSeg = false
        var sIdx = 0
        for (i in mask.indices) {
            if (mask[i] && !inSeg) { inSeg = true; sIdx = i }
            else if (!mask[i] && inSeg) { inSeg = false; raw.add((sIdx * hopSec) to (i * hopSec)) }
        }
        if (inSeg) raw.add((sIdx * hopSec) to min(totalSec, mask.size * hopSec))
        val merged = mutableListOf<Pair<Double, Double>>()
        for ((s, e) in raw) {
            if (merged.isNotEmpty() && (s - merged.last().second) < minSilenceSec) {
                merged[merged.lastIndex] = merged.last().first to e
            } else merged.add(s to e)
        }
        val result = mutableListOf<Pair<Double, Double>>()
        for ((s, e) in merged) {
            if (e - s >= minSpeechSec) {
                val ps = max(0.0, s - padSec)
                val pe = min(totalSec, e + padSec)
                if (result.isNotEmpty() && ps <= result.last().second) {
                    result[result.lastIndex] = result.last().first to max(result.last().second, pe)
                } else result.add(ps to pe)
            }
        }
        return result
    }
}
