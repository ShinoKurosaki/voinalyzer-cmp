package app.voinalyzer.cmp.ml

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
    val genderModelReady: Boolean,
    val modelDirHint: String,
)

/**
 * Cross-platform local ONNX Runtime engine (onnxruntime-android / onnxruntime-jvm).
 * Supports Silero VAD v5 (2.1 MB) and audEERING wav2vec2_age_gender ONNX when installed locally,
 * seamlessly returning null for automatic pure-DSP fallback when models are absent.
 */
expect object PlatformOnnxEngine {
    fun getStatus(): OnnxStatus
    fun detectSpeechSegments(samples: FloatArray, sampleRate: Int): OnnxVadResult?
    fun predictGenderPerceptual(
        samples: FloatArray,
        sampleRate: Int,
        sliceCentersSec: List<Double>,
    ): OnnxPerceptualResult?
}
