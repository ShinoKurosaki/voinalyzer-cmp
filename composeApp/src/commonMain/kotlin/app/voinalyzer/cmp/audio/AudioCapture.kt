package app.voinalyzer.cmp.audio

expect fun currentTimeMillis(): Long

expect fun formatOneDecimal(value: Double): String
expect fun formatTwoDecimals(value: Double): String

/**
 * Cross-platform raw PCM audio capture abstraction.
 * - Android: AudioRecord (UNPROCESSED -> VOICE_RECOGNITION -> MIC) at 48 kHz mono PCM-16.
 * - Desktop JVM: javax.sound.sampled TargetDataLine at 48 kHz (fallback 44.1 kHz) mono PCM-16.
 */
expect class PlatformAudioRecorder() {
    val isRecording: Boolean
    val sampleRateHz: Int

    /**
     * Starts microphone capture on a background thread.
     * [onLiveChunk] receives rolling ~160ms FloatArray chunks (normalized -1..1) and sampleRateHz.
     * If [recordBuffer] is true, all samples are also accumulated for retrieval via [stop].
     */
    fun start(
        recordBuffer: Boolean,
        onLiveChunk: (FloatArray, Int) -> Unit,
        onError: (String) -> Unit,
    )

    /** Stops recording and returns accumulated PCM samples + sampleRateHz. */
    fun stop(): Pair<FloatArray, Int>
}
