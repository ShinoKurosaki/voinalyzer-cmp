package app.voinalyzer.cmp

import app.voinalyzer.cmp.dsp.VoiceAnalyzer
import app.voinalyzer.cmp.model.DEFAULT_TARGETS
import app.voinalyzer.cmp.model.TargetProfile
import kotlin.test.Test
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
        )
        val mascReport = VoiceAnalyzer.analyzeFull(
            samples = mascSamples,
            sampleRate = sr,
            targetProfile = TargetProfile.FTM,
            label = "test_masc",
            id = "rep_masc",
            timestampMs = 2L,
        )

        val femF0 = assertNotNull(femReport.pitch.f0MedianHz)
        val mascF0 = assertNotNull(mascReport.pitch.f0MedianHz)
        assertTrue(femF0 in 190.0..245.0, "Expected female F0 around 218 Hz, got $femF0")
        assertTrue(mascF0 in 95.0..140.0, "Expected male F0 around 116 Hz, got $mascF0")

        val femVtl = assertNotNull(femReport.resonance.vtlCm)
        val mascVtl = assertNotNull(mascReport.resonance.vtlCm)
        assertTrue(femVtl < mascVtl, "Expected female VTL ($femVtl) < male VTL ($mascVtl)")

        val femWeight = assertNotNull(femReport.weight.weightScore)
        val mascWeight = assertNotNull(mascReport.weight.weightScore)
        assertTrue(femWeight < mascWeight, "Expected female weight ($femWeight) < male weight ($mascWeight)")

        assertTrue(femReport.diagnostics.trainingPlan.isNotEmpty(), "Expected training plan recommendations")
        assertTrue(femReport.diagnostics.pillarScores.size == 6, "Expected 6 pillar scores")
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
        )
        val underfull = VoiceAnalyzer.analyzeFull(
            samples = VoiceAnalyzer.synthesizeTestVoice("underfull_hollow", sr),
            sampleRate = sr,
            targetProfile = TargetProfile.MTF,
            label = "test_underfull",
            id = "rep_under",
            timestampMs = 4L,
        )

        val overW = assertNotNull(overfull.weight.weightScore)
        val underW = assertNotNull(underfull.weight.weightScore)
        assertTrue(overW > underW + 15.0, "Expected overfull weight ($overW) > underfull weight ($underW)")
    }

    @Test
    fun testLiveChunkTelemetry() {
        val sr = 44100
        val femSamples = VoiceAnalyzer.synthesizeTestVoice("fem_balanced", sr)
        // Take a 160ms slice from middle of first vowel
        val start = (0.20 * sr).toInt()
        val len = (0.16 * sr).toInt()
        val slice = femSamples.copyOfRange(start, start + len)

        val tel = VoiceAnalyzer.analyzeLiveChunk(
            samples = slice,
            sr = sr,
            target = DEFAULT_TARGETS.getValue(TargetProfile.MTF),
        )
        assertTrue(tel.voiced, "Expected live vowel chunk to be voiced")
        val f0 = assertNotNull(tel.f0Hz)
        assertTrue(f0 in 190.0..245.0, "Expected live F0 near 218 Hz, got $f0")
        assertTrue(tel.inPitchTarget, "Expected live F0 in MTF target range")
    }
}
