package app.voinalyzer.cmp

import app.voinalyzer.cmp.dsp.VoiceAnalyzer
import app.voinalyzer.cmp.io.WavCodec
import app.voinalyzer.cmp.model.DEFAULT_TARGETS
import app.voinalyzer.cmp.model.TargetProfile
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class VoiceAnalyzerTest {

    @Test
    fun testSyntheticFemaleVsMaleSeparation() {
        val sr = 44100
        val femSamples = VoiceAnalyzer.synthesizeTestVoice("fem_balanced", sr)
        val mascSamples = VoiceAnalyzer.synthesizeTestVoice("masc_balanced", sr)

        val femReport = VoiceAnalyzer.analyzeFull(
            samples = femSamples,
            sampleRate = sr,
            targetProfile = TargetProfile.MTF,
            label = "test_fem",
            id = "rep_fem",
            timestampMs = 1L,
            enableOnnx = false,
        )
        val mascReport = VoiceAnalyzer.analyzeFull(
            samples = mascSamples,
            sampleRate = sr,
            targetProfile = TargetProfile.FTM,
            label = "test_masc",
            id = "rep_masc",
            timestampMs = 2L,
            enableOnnx = false,
        )

        val femF0 = assertNotNull(femReport.pitch.f0MedianHz)
        val mascF0 = assertNotNull(mascReport.pitch.f0MedianHz)
        assertTrue(femF0 in 190.0..245.0, "Expected female F0 around 218 Hz, got $femF0")
        assertTrue(mascF0 in 95.0..140.0, "Expected male F0 around 116 Hz, got $mascF0")

        val femVtl = assertNotNull(femReport.resonance.vtlCm)
        val mascVtl = assertNotNull(mascReport.resonance.vtlCm)
        assertTrue(femVtl < mascVtl - 2.0, "Expected female VTL ($femVtl) < male VTL ($mascVtl)")

        val femWeight = assertNotNull(femReport.weight.weightScore)
        val mascWeight = assertNotNull(mascReport.weight.weightScore)
        assertTrue(femWeight < mascWeight - 15.0, "Expected female weight ($femWeight) < male weight ($mascWeight)")

        // Unclamped HNR check (clean synth should exceed old 26.98 dB cap)
        val femHnr = assertNotNull(femReport.weight.hnrDb)
        assertTrue(femHnr > 27.5, "Expected unclamped HNR > 27.5 dB on clean synth, got $femHnr")

        // Waveform Jitter/Shimmer & Advanced acoustics populated
        assertNotNull(femReport.stability.jitterPct)
        assertNotNull(femReport.stability.shimmerPct)
        assertNotNull(femReport.advanced.piriformZeroHz)
        assertNotNull(femReport.advanced.modulation4HzScore)
        assertTrue(femReport.diagnostics.trainingPlan.isNotEmpty())
        assertEquals(6, femReport.diagnostics.pillarScores.size)

        // Custom reference target profile check
        val custom = VoiceAnalyzer.buildCustomTarget(femReport, "ideal")
        assertEquals(TargetProfile.CUSTOM, custom.profile)
        assertTrue(femF0 in custom.f0MinHz..custom.f0MaxHz)
    }

    @Test
    fun testOverfullBuzzyVsUnderfullHollowWeightSeparation() {
        val sr = 44100
        val overfull = VoiceAnalyzer.analyzeFull(
            samples = VoiceAnalyzer.synthesizeTestVoice("overfull_buzzy", sr),
            sampleRate = sr,
            targetProfile = TargetProfile.MTF,
            label = "test_overfull",
            id = "rep_over",
            timestampMs = 3L,
            enableOnnx = false,
        )
        val underfull = VoiceAnalyzer.analyzeFull(
            samples = VoiceAnalyzer.synthesizeTestVoice("underfull_hollow", sr),
            sampleRate = sr,
            targetProfile = TargetProfile.MTF,
            label = "test_underfull",
            id = "rep_under",
            timestampMs = 4L,
            enableOnnx = false,
        )

        val overW = assertNotNull(overfull.weight.weightScore)
        val underW = assertNotNull(underfull.weight.weightScore)
        assertTrue(overW > underW + 25.0, "Expected overfull weight ($overW) > underfull weight ($underW)")
        assertEquals("overfull_buzzy", overfull.fullness.quadrant)
        assertEquals("underfull_hollow", underfull.fullness.quadrant)
    }

    @Test
    fun testLiveChunkTelemetryAndWavCodecRoundTrip() {
        val sr = 44100
        val femSamples = VoiceAnalyzer.synthesizeTestVoice("fem_balanced", sr)
        val start = (0.20 * sr).toInt()
        val len = (0.16 * sr).toInt()
        val slice = femSamples.copyOfRange(start, start + len)

        // WavCodec encode -> decode round-trip
        val wavBytes = WavCodec.encodeMonoPcm16(slice, sr)
        val decoded = WavCodec.decode(wavBytes)
        assertEquals(sr, decoded.sampleRate)
        assertEquals(slice.size, decoded.samples.size)
        val maxErr = slice.indices.maxOf { abs(slice[it] - decoded.samples[it]) }
        assertTrue(maxErr < 0.001f, "Expected PCM-16 round-trip error < 0.001, got $maxErr")

        val tel = VoiceAnalyzer.analyzeLiveChunk(
            samples = decoded.samples,
            sr = sr,
            target = DEFAULT_TARGETS.getValue(TargetProfile.MTF),
        )
        assertTrue(tel.voiced, "Expected live vowel chunk to be voiced")
        val f0 = assertNotNull(tel.f0Hz)
        assertTrue(f0 in 190.0..245.0, "Expected live F0 near 218 Hz, got $f0")
        assertTrue(tel.inPitchTarget, "Expected live F0 in MTF target range")
    }
}
