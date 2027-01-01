package app.voinalyzer.cmp.ml

enum class OnnxModelSlot(
    val id: String,
    val fileName: String,
    val labelZh: String,
) {
    SILERO_VAD("silero_vad_v5", "silero_vad.onnx", "Silero VAD v5"),
    WAV2VEC2_GENDER("wav2vec2_age_gender", "wav2vec2_large_age_gender_int8.onnx", "wav2vec2 性别感知"),
}

data class OnnxVadResult(
    val segments: List<Pair<Double, Double>>,
    val backend: String,
)

data class OnnxPerceptualResult(
    val overallFemininePct: Double,
    val sliceScores: List<Pair<Double, Double>>,
    val backend: String,
)

data class OnnxStatus(
    val sileroVadReady: Boolean,
    val sileroVadSizeMb: Double?,
    val genderModelReady: Boolean,
    val genderModelSizeMb: Double?,
    val modelDirHint: String,
)

/**
 * Cross-platform local ONNX Runtime engine (onnxruntime-android / onnxruntime-jvm).
 * Supports Silero VAD v5 and audEERING wav2vec2_age_gender ONNX with validation-backed
 * streaming import, deletion, and automatic pure-DSP fallback when absent.
 */
expect object PlatformOnnxEngine {
    fun getStatus(): OnnxStatus
    fun validateAndInstallStagedModel(slot: OnnxModelSlot, stagedFilePath: String): Result<Double>
    fun deleteModel(slot: OnnxModelSlot): Boolean
    fun detectSpeechSegments(samples: FloatArray, sampleRate: Int): OnnxVadResult?
    fun predictGenderPerceptual(
        samples: FloatArray,
        sampleRate: Int,
        sliceCentersSec: List<Double>,
    ): OnnxPerceptualResult?
}
