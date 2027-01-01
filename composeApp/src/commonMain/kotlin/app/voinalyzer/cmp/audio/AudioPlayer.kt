package app.voinalyzer.cmp.audio

/**
 * Cross-platform local WAV audio player for post-analysis recording playback.
 * - Android: android.media.MediaPlayer
 * - Desktop JVM: javax.sound.sampled.Clip
 */
expect class PlatformAudioPlayer() {
    val isPlaying: Boolean
    val currentPath: String?

    fun play(
        wavPath: String,
        onProgress: (positionSec: Double, durationSec: Double) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit,
    )

    fun pause()
    fun resume()
    fun seekTo(seconds: Double)
    fun stop()
    fun release()
}
