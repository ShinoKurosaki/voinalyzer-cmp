package app.voinalyzer.cmp.dsp

import app.voinalyzer.cmp.ml.PlatformOnnxEngine
import app.voinalyzer.cmp.model.*
import kotlin.math.*
import kotlin.random.Random

/**
 * Pure Kotlin Multiplatform voice analysis engine with full acoustic parity to Voinalyzer Python:
 * - Silero VAD v5 ONNX (when installed) + adaptive DSP fallback
 * - Two-pass Boersma-style Viterbi DP Pitch Tracking + unclamped HNR
 * - Adaptive Burg LPC Formants (F1-F4 & B1-B4) + VTL
 * - Iseli-Alwan (2007) H1*-H2* Formant Correction + LTAS Alpha Ratio + Adaptive Spectral Tilt + CPPS
 * - Fullness Balance Matrix + Fricative COG + VSA + Mandarin Macro-Intonation + Phrasing/Uptalk
 * - Cycle-by-cycle Waveform Jitter (%) & Shimmer (%) + Passaggio Breaks + Timeline Drift
 * - IAIF Glottal OQ/NAQ + Piriform Anti-Resonance Zero + Bark Sharpness + 4Hz Modulation + VOT/Breaths
 * - Optional audEERING wav2vec2_age_gender ONNX perceptual scoring + DSP acoustic composite fallback
 */
object VoiceAnalyzer {

    private fun clamp(v: Double, lo: Double = 0.0, hi: Double = 100.0): Double = v.coerceIn(lo, hi)
    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
    private fun sigmoid(x: Double): Double = 1.0 / (1.0 + exp(-x.coerceIn(-20.0, 20.0)))

    private data class PitchCandidate(val f0Hz: Double, val strength: Double, val hnrDb: Double)

    /** Extract top-K Boersma normalized autocorrelation pitch candidates on one frame. */
    private fun extractFramePitchCandidates(
        frame: DoubleArray,
        sr: Double,
        fMin: Double,
        fMax: Double,
        maxCandidates: Int = 4,
    ): List<PitchCandidate> {
        val n = frame.size
        val win = SignalMath.hannWindow(n)
        var mean = 0.0
        for (v in frame) mean += v
        mean /= n

        val x = DoubleArray(n) { i -> (frame[i] - mean) * win[i] }
        val r0 = x.sumOf { it * it }
        if (r0 <= 1e-10) return emptyList()

        val lagMin = max(2, floor(sr / fMax).toInt())
        val lagMax = min(n / 2 - 1, ceil(sr / fMin).toInt())
        if (lagMin + 2 >= lagMax) return emptyList()

        val nfft = SignalMath.nextPow2(n * 2)
        val re = DoubleArray(nfft)
        val im = DoubleArray(nfft)
        for (i in 0 until n) re[i] = x[i]
        SignalMath.fft(re, im, false)
        for (k in 0 until nfft) {
            val p = re[k] * re[k] + im[k] * im[k]
            re[k] = p; im[k] = 0.0
        }
        SignalMath.fft(re, im, true)

        val wRe = DoubleArray(nfft)
        val wIm = DoubleArray(nfft)
        for (i in 0 until n) wRe[i] = win[i]
        SignalMath.fft(wRe, wIm, false)
        for (k in 0 until nfft) {
            val p = wRe[k] * wRe[k] + wIm[k] * wIm[k]
            wRe[k] = p; wIm[k] = 0.0
        }
        SignalMath.fft(wRe, wIm, true)

        val acf0 = re[0]
        val w0 = wRe[0]
        if (acf0 <= 1e-12 || w0 <= 1e-12) return emptyList()

        val normR = DoubleArray(lagMax + 2)
        for (lag in (lagMin - 1)..(lagMax + 1)) {
            if (lag in 1 until nfft) {
                val wr = wRe[lag] / w0
                normR[lag] = if (wr > 0.15) (re[lag] / acf0) / wr else 0.0
            }
        }

        val cands = mutableListOf<PitchCandidate>()
        for (lag in lagMin..lagMax) {
            val rC = normR[lag]
            if (rC < 0.40) continue
            if (rC >= normR[lag - 1] && rC >= normR[lag + 1]) {
                var refinedLag = lag.toDouble()
                val rL = normR[lag - 1]
                val rR = normR[lag + 1]
                val denom = 2.0 * (2.0 * rC - rL - rR)
                if (abs(denom) > 1e-9) {
                    refinedLag += ((rR - rL) / denom).coerceIn(-0.5, 0.5)
                }
                val f0 = sr / refinedLag
                if (f0 in fMin..fMax) {
                    // Unclamped HNR up to ~40 dB (0.9999) instead of 26.98 dB cap
                    val rClamped = rC.coerceIn(0.01, 0.9999)
                    val hnr = 10.0 * log10(rClamped / (1.0 - rClamped))
                    // Boersma (1993) octave cost: mildly penalize longer lags (subharmonics) so true F0 wins over F0/2, F0/3
                    val boersmaScore = rC - 0.015 * log2((fMax / f0).coerceAtLeast(1.0))
                    cands.add(PitchCandidate(f0, boersmaScore.coerceIn(0.0, 1.0), hnr))
                }
            }
        }
        return cands.sortedByDescending { it.strength }.take(maxCandidates)
    }

    /** Single-frame best pitch & HNR (used for fast live chunks). */
    private fun estimateFramePitchAndHnr(
        frame: DoubleArray,
        sr: Double,
        fMin: Double,
        fMax: Double,
    ): Pair<Double, Double> {
        val best = extractFramePitchCandidates(frame, sr, fMin, fMax, maxCandidates = 2).firstOrNull()
        return if (best != null && best.strength >= 0.42) best.f0Hz to best.hnrDb else (0.0 to 0.0)
    }

    /**
     * Global Boersma-style Viterbi Dynamic Programming pitch tracker across speech frames.
     * Prevents octave halving/doubling jumps and isolated spurious voicing blips.
     */
    private fun trackPitchViterbi(
        y: DoubleArray,
        sr: Double,
        hop: Int,
        winLen: Int,
        nFrames: Int,
        speechMask: BooleanArray,
        fMin: Double,
        fMax: Double,
    ): Pair<DoubleArray, DoubleArray> {
        val allCands = Array<List<PitchCandidate>>(nFrames) { emptyList() }
        for (i in 0 until nFrames) {
            if (!speechMask[i]) continue
            val s0 = i * hop
            if (s0 + winLen > y.size) continue
            allCands[i] = extractFramePitchCandidates(y.copyOfRange(s0, s0 + winLen), sr, fMin, fMax, 4)
        }

        // State 0 = unvoiced; State 1..k = candidate k-1
        val dp = Array(nFrames) { i -> DoubleArray(allCands[i].size + 1) { -1e12 } }
        val back = Array(nFrames) { i -> IntArray(allCands[i].size + 1) { 0 } }

        val voicingThreshold = 0.45
        val voicedUnvoicedCost = 0.14
        val octaveJumpCost = 0.35

        for (i in 0 until nFrames) {
            val cands = allCands[i]
            val nStates = cands.size + 1
            for (s in 0 until nStates) {
                val localScore = if (s == 0) voicingThreshold else cands[s - 1].strength
                if (i == 0) {
                    dp[i][s] = localScore
                    back[i][s] = 0
                } else {
                    val prevCands = allCands[i - 1]
                    val prevStates = prevCands.size + 1
                    var bestVal = -1e12
                    var bestPrev = 0
                    for (ps in 0 until prevStates) {
                        val transCost = when {
                            s == 0 && ps == 0 -> 0.0
                            s == 0 || ps == 0 -> voicedUnvoicedCost
                            else -> {
                                val octDiff = abs(log2(cands[s - 1].f0Hz / prevCands[ps - 1].f0Hz))
                                octaveJumpCost * octDiff
                            }
                        }
                        val score = dp[i - 1][ps] + localScore - transCost
                        if (score > bestVal) {
                            bestVal = score
                            bestPrev = ps
                        }
                    }
                    dp[i][s] = bestVal
                    back[i][s] = bestPrev
                }
            }
        }

        val f0Out = DoubleArray(nFrames)
        val hnrOut = DoubleArray(nFrames) { Double.NaN }
        var curState = 0
        var bestLast = -1e12
        for (s in dp[nFrames - 1].indices) {
            if (dp[nFrames - 1][s] > bestLast) {
                bestLast = dp[nFrames - 1][s]
                curState = s
            }
        }
        for (i in nFrames - 1 downTo 0) {
            if (curState > 0) {
                val c = allCands[i][curState - 1]
                f0Out[i] = c.f0Hz
                hnrOut[i] = c.hnrDb
            }
            curState = back[i][curState]
        }
        return f0Out to hnrOut
    }

    /**
     * Noise-robust cycle-by-cycle Jitter (local %) & Shimmer (local %):
     * Uses zero-phase low-pass pre-filtering (~2.4x F0) + Praat-style waveform cross-correlation
     * period tracking across consecutive glottal cycles, giving strong immunity to 12 dB room noise.
     */
    private fun computeWaveformJitterShimmer(
        y: DoubleArray,
        sr: Double,
        hop: Int,
        winLen: Int,
        f0Arr: DoubleArray,
        voicedMask: BooleanArray,
    ): Pair<Double?, Double?> {
        val jitterPairs = mutableListOf<Double>()
        val shimmerPairs = mutableListOf<Double>()
        val nFrames = voicedMask.size

        var idx = 0
        while (idx < nFrames) {
            if (!voicedMask[idx]) { idx++; continue }
            val segStartF = idx
            while (idx < nFrames && voicedMask[idx]) idx++
            val segEndF = idx - 1
            if (segEndF - segStartF < 3) continue

            val sStart = segStartF * hop + winLen / 4
            val sEnd = min(y.size - 2, segEndF * hop + winLen * 3 / 4)
            val segLen = sEnd - sStart
            if (segLen < (sr * 0.05).toInt()) continue

            val segF0s = (segStartF..segEndF).map { f0Arr[it] }.filter { it > 55.0 }
            val segF0Med = SignalMath.median(segF0s) ?: continue
            val rawSeg = DoubleArray(segLen) { k -> y[sStart + k] }
            // Zero-phase 2-pole Butterworth low-pass removes HF room noise while preserving F0 + H2 shape
            val cutoffHz = (segF0Med * 2.6).coerceIn(360.0, min(1800.0, sr * 0.35))
            val filt = zeroPhaseLowPass(rawSeg, cutoffHz, sr)

            val periods = mutableListOf<Double>()
            val amps = mutableListOf<Double>()

            val expectedInit = (sr / segF0Med).toInt().coerceAtLeast(16)
            var cur = 0
            // Start at first clean peak within first pitch period
            var bestV = -1e9
            var initPeak = 0
            val initLim = min(segLen - 2, expectedInit)
            for (p in 0 until initLim) {
                if (filt[p] > bestV) { bestV = filt[p]; initPeak = p }
            }
            cur = initPeak

            while (true) {
                val globalPos = sStart + cur
                val frameIdx = ((globalPos - winLen / 2).toDouble() / hop).roundToInt().coerceIn(segStartF, segEndF)
                val f0Local = f0Arr[frameIdx].coerceIn(60.0, 520.0)
                val expT = sr / f0Local
                val tWin = expT.roundToInt().coerceAtLeast(12)
                val lagLo = max(10, (expT * 0.78).toInt())
                val lagHi = (expT * 1.22).toInt()
                if (cur + lagHi + tWin >= segLen - 1) break

                // Normalized waveform cross-correlation between cycle [cur, cur+tWin) and [cur+lag, cur+lag+tWin)
                var e0 = 0.0
                for (k in 0 until tWin) { val v = filt[cur + k]; e0 += v * v }
                if (e0 <= 1e-12) break

                val corr = DoubleArray(lagHi - lagLo + 1)
                var bestIdx = 0
                var bestC = -1e9
                for (lag in lagLo..lagHi) {
                    var num = 0.0
                    var e1 = 0.0
                    val off = cur + lag
                    for (k in 0 until tWin) {
                        val a = filt[cur + k]
                        val b = filt[off + k]
                        num += a * b
                        e1 += b * b
                    }
                    val c = if (e1 > 1e-12) num / sqrt(e0 * e1) else -1.0
                    val ci = lag - lagLo
                    corr[ci] = c
                    if (c > bestC) { bestC = c; bestIdx = ci }
                }

                if (bestC < 0.55) {
                    cur += tWin
                    continue
                }

                var refinedPeriod = (lagLo + bestIdx).toDouble()
                if (bestIdx in 1 until corr.lastIndex) {
                    val cL = corr[bestIdx - 1]; val cC = corr[bestIdx]; val cR = corr[bestIdx + 1]
                    val denom = 2.0 * (2.0 * cC - cL - cR)
                    if (abs(denom) > 1e-9) {
                        refinedPeriod += ((cR - cL) / denom).coerceIn(-0.5, 0.5)
                    }
                }

                val stepInt = refinedPeriod.roundToInt().coerceAtLeast(10)
                // RMS cycle amplitude on filtered waveform for noise-stable Shimmer
                var sqCycle = 0.0
                val ampEnd = min(segLen, cur + stepInt)
                for (k in cur until ampEnd) {
                    val v = filt[k]
                    sqCycle += v * v
                }
                val cycleRms = sqrt(sqCycle / max(1, ampEnd - cur)).coerceAtLeast(1e-7)

                periods.add(refinedPeriod)
                amps.add(cycleRms)
                cur += stepInt
            }

            if (periods.size >= 4) {
                var sumDiffT = 0.0
                var sumT = 0.0
                var sumDiffA = 0.0
                var sumA = 0.0
                var validPairs = 0
                for (k in 1 until periods.size) {
                    val ratio = max(periods[k], periods[k - 1]) / min(periods[k], periods[k - 1]).coerceAtLeast(1e-6)
                    if (ratio <= 1.25) {
                        sumDiffT += abs(periods[k] - periods[k - 1])
                        sumT += periods[k]
                        sumDiffA += abs(amps[k] - amps[k - 1])
                        sumA += amps[k]
                        validPairs++
                    }
                }
                if (validPairs >= 3 && sumT > 0.0 && sumA > 0.0) {
                    jitterPairs.add((sumDiffT / validPairs) / (sumT / validPairs) * 100.0)
                    shimmerPairs.add((sumDiffA / validPairs) / (sumA / validPairs) * 100.0)
                }
            }
        }
        return SignalMath.median(jitterPairs) to SignalMath.median(shimmerPairs)
    }

    /** Zero-phase (forward + backward) 2nd-order Butterworth low-pass filter. */
    private fun zeroPhaseLowPass(x: DoubleArray, cutoffHz: Double, sr: Double): DoubleArray {
        val wc = tan(PI * (cutoffHz / sr).coerceIn(0.005, 0.45))
        val k1 = sqrt(2.0) * wc
        val k2 = wc * wc
        val a0 = 1.0 + k1 + k2
        val b0 = k2 / a0
        val b1 = 2.0 * b0
        val b2 = b0
        val a1 = 2.0 * (k2 - 1.0) / a0
        val a2 = (1.0 - k1 + k2) / a0

        val fwd = DoubleArray(x.size)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val xi = x[i]
            val yi = b0 * xi + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            fwd[i] = yi
            x2 = x1; x1 = xi; y2 = y1; y1 = yi
        }
        val bwd = DoubleArray(x.size)
        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
        for (i in x.size - 1 downTo 0) {
            val xi = fwd[i]
            val yi = b0 * xi + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            bwd[i] = yi
            x2 = x1; x1 = xi; y2 = y1; y1 = yi
        }
        return bwd
    }

    /** Extract Burg formants F1-F4 and B1-B4 from a voiced frame downsampled to 2 * maxFormant. */
    private fun extractFrameFormants(
        frame: DoubleArray,
        sr: Double,
        maxFormantHz: Double,
    ): List<SignalMath.FormantPeak> {
        val targetSr = min(sr, maxFormantHz * 2.0)
        val ds = SignalMath.resampleLinear(frame, sr, targetSr)
        val pre = SignalMath.preEmphasis(ds, targetSr, 50.0)
        val win = SignalMath.hannWindow(pre.size)
        val wPre = DoubleArray(pre.size) { i -> pre[i] * win[i] }
        val lpc = SignalMath.burgLpc(wPre, 10)
        return SignalMath.extractFormantsFromLpc(lpc, targetSr)
    }

    /** Build a custom target profile centered on a user-imported/recorded reference voice. */
    fun buildCustomTarget(report: VoiceReport, refName: String = "参考声"): TargetRanges {
        val f0 = report.pitch.f0MedianHz ?: 185.0
        val vtl = report.resonance.vtlCm ?: 14.8
        val size = report.resonance.sizeScore ?: 65.0
        val wt = report.weight.weightScore ?: 38.0
        val fric = report.style.fricativeCogHz ?: 6200.0
        return TargetRanges(
            profile = TargetProfile.CUSTOM,
            labelZh = "参考声：$refName",
            f0MinHz = round1(max(65.0, f0 * 0.88)),
            f0MaxHz = round1(min(420.0, f0 * 1.12)),
            vtlMinCm = round2(max(12.2, vtl - 0.75)),
            vtlMaxCm = round2(min(19.5, vtl + 0.75)),
            sizeMin = round1(clamp(size - 12.0)),
            sizeMax = round1(clamp(size + 12.0)),
            weightMin = round1(clamp(wt - 13.0)),
            weightMax = round1(clamp(wt + 13.0)),
            fricativeMinHz = round1(max(2500.0, fric - 1100.0)),
            fricativeMaxHz = round1(min(11000.0, fric + 1100.0)),
        )
    }

    /** Fast <10ms real-time chunk analyzer for Compose Live Monitor. */
    fun analyzeLiveChunk(
        samples: FloatArray,
        sr: Int,
        target: TargetRanges,
    ): LiveTelemetry {
        if (samples.size < 256) return LiveTelemetry(voiced = false, rmsDb = -80.0, clipping = false)

        val decim = if (sr > 48000) max(1, (sr / 48000.0).roundToInt()) else 1
        val effSr = sr.toDouble() / decim
        val n = samples.size / decim
        val y = DoubleArray(n) { i -> samples[i * decim].toDouble() }
        val mean = y.average()
        var sumSq = 0.0
        var maxAbs = 0.0
        for (i in 0 until n) {
            y[i] -= mean
            sumSq += y[i] * y[i]
            maxAbs = max(maxAbs, abs(y[i]))
        }
        val rmsDb = 20.0 * log10(sqrt(sumSq / n + 1e-12) + 1e-12)
        val clipping = maxAbs >= 0.985

        if (rmsDb < -46.0 || n / effSr < 0.045) {
            return LiveTelemetry(voiced = false, rmsDb = round1(rmsDb), clipping = clipping)
        }

        val safeFloor = max(65.0, min(170.0, 3.2 / (n / effSr)))
        val (f0, _) = estimateFramePitchAndHnr(y, effSr, safeFloor, 520.0)
        if (f0 <= 60.0) {
            return LiveTelemetry(voiced = false, rmsDb = round1(rmsDb), clipping = clipping)
        }

        val maxFormant = when {
            f0 < 145.0 -> 5000.0
            f0 < 200.0 -> 5500.0
            else -> 5800.0
        }.coerceAtMost(effSr * 0.47)

        val formants = extractFrameFormants(y, effSr, maxFormant)
        val f1Peak = formants.firstOrNull { it.freqHz in 160.0..1150.0 }
        val f3 = formants.firstOrNull { it.freqHz in 1750.0..4100.0 }?.freqHz
        val f4 = formants.firstOrNull { it.freqHz in 2750.0..5350.0 && (f3 == null || it.freqHz > f3 + 350.0) }?.freqHz
        val cCm = 35000.0
        val vtlParts = mutableListOf<Pair<Double, Double>>()
        if (f3 != null) vtlParts.add(0.45 to (5.0 * cCm / (4.0 * f3)))
        if (f4 != null) vtlParts.add(0.55 to (7.0 * cCm / (4.0 * f4)))
        val vtlCm = if (vtlParts.isNotEmpty()) {
            vtlParts.sumOf { it.first * it.second } / vtlParts.sumOf { it.first }
        } else null
        val sizeScore = vtlCm?.let { clamp((19.2 - it) / (19.2 - 12.8) * 100.0) }

        val win = SignalMath.hannWindow(n)
        val nfft = SignalMath.nextPow2(n * 2)
        val mag = SignalMath.rfftMagnitude(DoubleArray(n) { i -> y[i] * win[i] }, nfft)
        val df = effSr / nfft
        val h1 = peakDb(mag, df, f0 * 0.85, f0 * 1.15)
        val h2 = peakDb(mag, df, 2.0 * f0 * 0.85, 2.0 * f0 * 1.15)
        val wParts = mutableListOf<Pair<Double, Double>>()
        if (h1 != null && h2 != null) {
            val h1h2Corr = correctH1H2ForFormants(h1 - h2, f0, f1Peak?.freqHz, f1Peak?.bandwidthHz, effSr)
            wParts.add(0.60 to clamp((15.0 - h1h2Corr) / 14.0 * 100.0))
        }
        val loE = bandEnergy(mag, df, 50.0, 1000.0)
        val hiE = bandEnergy(mag, df, 1000.0, min(5000.0, effSr * 0.48))
        if (loE > 1e-12 && hiE > 1e-12) {
            val alpha = 10.0 * log10(hiE / loE)
            wParts.add(0.40 to clamp((alpha - (-24.0)) / 18.0 * 100.0))
        }
        val weightScore = if (wParts.isNotEmpty()) {
            wParts.sumOf { it.first * it.second } / wParts.sumOf { it.first }
        } else null

        val quadZh = if (sizeScore != null && weightScore != null) {
            val gap = weightScore - (84.0 - 0.64 * sizeScore)
            when {
                gap > 18.0 -> "过满 / 嗡嗡感"
                gap < -18.0 -> "空洞 / 发虚"
                sizeScore >= 60.0 -> "明亮平衡"
                sizeScore <= 40.0 -> "浑厚平衡"
                else -> "中性平衡"
            }
        } else null

        return LiveTelemetry(
            voiced = true,
            rmsDb = round1(rmsDb),
            clipping = clipping,
            f0Hz = round1(f0),
            inPitchTarget = f0 in target.f0MinHz..target.f0MaxHz,
            vtlCm = vtlCm?.let(::round2),
            sizeScore = sizeScore?.let(::round1),
            weightScore = weightScore?.let(::round1),
            quadrantZh = quadZh,
        )
    }

    private fun peakDb(mag: DoubleArray, df: Double, fLo: Double, fHi: Double): Double? {
        val i0 = max(1, floor(fLo / df).toInt())
        val i1 = min(mag.size - 1, ceil(fHi / df).toInt())
        if (i0 > i1) return null
        var best = 0.0
        for (i in i0..i1) if (mag[i] > best) best = mag[i]
        return 20.0 * log10(best + 1e-12)
    }

    /** Iseli-Alwan (2007) formant correction for H1* - H2*. */
    private fun correctH1H2ForFormants(
        rawH1MinusH2: Double,
        f0Hz: Double,
        f1Hz: Double?,
        b1Hz: Double?,
        sr: Double,
    ): Double {
        if (f1Hz == null || f1Hz <= 120.0) return rawH1MinusH2
        val bw = (b1Hz ?: 90.0).coerceIn(45.0, 260.0)
        fun resonatorGainDb(f: Double): Double {
            val r = exp(-PI * bw / sr)
            val theta = 2.0 * PI * f1Hz / sr
            val omega = 2.0 * PI * f / sr
            val d1 = (1.0 - 2.0 * r * cos(omega - theta) + r * r).coerceAtLeast(1e-12)
            val d2 = (1.0 - 2.0 * r * cos(omega + theta) + r * r).coerceAtLeast(1e-12)
            return -10.0 * log10(d1 * d2)
        }
        val gainDiff = (resonatorGainDb(f0Hz) - resonatorGainDb(2.0 * f0Hz)).coerceIn(-16.0, 16.0)
        return rawH1MinusH2 - gainDiff
    }

    private fun bandEnergy(mag: DoubleArray, df: Double, fLo: Double, fHi: Double): Double {
        val i0 = max(0, floor(fLo / df).toInt())
        val i1 = min(mag.size - 1, ceil(fHi / df).toInt())
        var sum = 0.0
        for (i in i0..i1) sum += mag[i] * mag[i]
        return sum
    }

    /** Full offline multi-dimension analysis pipeline (Android & Desktop JVM). */
    fun analyzeFull(
        samples: FloatArray,
        sampleRate: Int,
        targetProfile: TargetProfile,
        label: String,
        id: String,
        timestampMs: Long,
        customTarget: TargetRanges? = null,
        enableOnnx: Boolean = true,
        savedWavPath: String? = null,
    ): VoiceReport {
        val target = if (targetProfile == TargetProfile.CUSTOM && customTarget != null) {
            customTarget
        } else {
            DEFAULT_TARGETS[targetProfile] ?: DEFAULT_TARGETS.getValue(TargetProfile.MTF)
        }
        val sr = sampleRate.toDouble()
        val durationSec = samples.size / sr
        require(durationSec >= 0.30) { "录音时长过短（仅 ${round2(durationSec)} 秒），请至少录制 1 秒以上人声。" }

        val y = DoubleArray(samples.size) { samples[it].toDouble() }
        val dc = y.average()
        var clipCount = 0
        for (i in y.indices) {
            y[i] -= dc
            if (abs(y[i]) >= 0.995) clipCount++
        }
        val clipRatio = clipCount.toDouble() / y.size

        // 1. Frame-level RMS + ZCR + Silero ONNX VAD (with adaptive DSP fallback)
        val hop = max(1, (0.015 * sr).toInt())
        val winLen = max(256, (0.045 * sr).toInt())
        val nFrames = max(1, 1 + (y.size - winLen) / hop)
        val times = DoubleArray(nFrames) { i -> (i * hop + winLen * 0.5) / sr }
        val rmsDbArr = DoubleArray(nFrames)
        val zcrArr = DoubleArray(nFrames)

        for (i in 0 until nFrames) {
            val s0 = i * hop
            var sq = 0.0
            var zc = 0
            for (k in 0 until winLen) {
                val v = y[s0 + k]
                sq += v * v
                if (k > 0 && (v >= 0.0) != (y[s0 + k - 1] >= 0.0)) zc++
            }
            rmsDbArr[i] = 20.0 * log10(sqrt(sq / winLen + 1e-12) + 1e-12)
            zcrArr[i] = zc.toDouble() / winLen
        }

        val noiseFloor = SignalMath.percentile(rmsDbArr.toList(), 15.0) ?: -60.0
        val speechPeak = SignalMath.percentile(rmsDbArr.toList(), 92.0) ?: -40.0
        val snrDb = (speechPeak - noiseFloor).coerceIn(0.0, 60.0)

        val onnxVad = if (enableOnnx) PlatformOnnxEngine.detectSpeechSegments(samples, sampleRate) else null
        val vadBackend: String
        val segments: List<Pair<Double, Double>>
        val speechMask: BooleanArray

        if (onnxVad != null && onnxVad.segments.isNotEmpty()) {
            vadBackend = onnxVad.backend
            segments = onnxVad.segments
            speechMask = BooleanArray(nFrames) { i ->
                val t = times[i]
                segments.any { (s, e) -> t in s..e }
            }
        } else {
            vadBackend = "dsp_adaptive_vad"
            val vadThresh = max(noiseFloor + min(9.0, (speechPeak - noiseFloor) * 0.25), max(speechPeak - 32.0, -52.0))
            speechMask = BooleanArray(nFrames) { i ->
                if (speechPeak - noiseFloor < 4.0) speechPeak > -44.0
                else rmsDbArr[i] > vadThresh || (rmsDbArr[i] > vadThresh - 6.0 && zcrArr[i] > 0.14)
            }
            val segList = mutableListOf<Pair<Double, Double>>()
            var inSeg = false
            var segStart = 0.0
            for (i in 0 until nFrames) {
                if (speechMask[i] && !inSeg) { inSeg = true; segStart = times[i] }
                else if (!speechMask[i] && inSeg) {
                    inSeg = false
                    if (times[i] - segStart >= 0.12) segList.add(segStart to times[i])
                }
            }
            if (inSeg && times.last() - segStart >= 0.12) segList.add(segStart to times.last())
            segments = segList
        }
        val speechDurationSec = segments.sumOf { it.second - it.first }

        // 2. Two-pass Global Viterbi DP Pitch & Unclamped HNR
        val (f0Pass1, hnrPass1) = trackPitchViterbi(y, sr, hop, winLen, nFrames, speechMask, 60.0, 520.0)
        val p1Voiced = f0Pass1.filter { it > 55.0 }
        val (f0Arr, hnrArr) = if (p1Voiced.size >= 5) {
            val q1 = SignalMath.percentile(p1Voiced, 25.0) ?: 90.0
            val q3 = SignalMath.percentile(p1Voiced, 75.0) ?: 240.0
            val fl = (0.70 * q1).coerceIn(55.0, 140.0)
            val ce = (1.80 * q3).coerceIn(260.0, 560.0)
            if (ce > fl + 40.0) {
                trackPitchViterbi(y, sr, hop, winLen, nFrames, speechMask, fl, ce)
            } else {
                f0Pass1 to hnrPass1
            }
        } else {
            f0Pass1 to hnrPass1
        }

        val voicedMask = BooleanArray(nFrames) { i -> speechMask[i] && f0Arr[i] > 55.0 }
        val voicedF0 = (0 until nFrames).filter { voicedMask[it] }.map { f0Arr[it] }
        val f0Med = SignalMath.median(voicedF0)
        val f0P10 = SignalMath.percentile(voicedF0, 10.0)
        val f0P90 = SignalMath.percentile(voicedF0, 90.0)
        val rangeSt = if (f0P10 != null && f0P90 != null && f0P10 > 0) 12.0 * log2(f0P90 / f0P10) else null
        val targetZoneRatio = if (voicedF0.isNotEmpty()) {
            voicedF0.count { it in target.f0MinHz..target.f0MaxHz }.toDouble() / voicedF0.size
        } else null
        val speechCount = max(1, speechMask.count { it })
        val pitchMetrics = PitchMetrics(
            f0MedianHz = f0Med?.let(::round1),
            f0P10Hz = f0P10?.let(::round1),
            f0P90Hz = f0P90?.let(::round1),
            rangeSemitones = rangeSt?.let(::round2),
            targetZoneRatio = targetZoneRatio?.let(::round3),
            voicedRatio = round3(voicedF0.size.toDouble() / speechCount),
        )

        // 3. Adaptive Burg Formants (F1-F4 & B1-B4) + H1*-H2* + Fry + Nasality + IAIF
        val maxFormant = when {
            f0Med == null -> 5500.0
            f0Med < 145.0 -> 5000.0
            f0Med < 200.0 -> 5500.0
            else -> 5800.0
        }.coerceAtMost(sr * 0.47)

        val voicedIdx = (0 until nFrames).filter { voicedMask[it] }
        val stepSample = max(1, voicedIdx.size / 140)
        val f1List = mutableListOf<Double>(); val b1List = mutableListOf<Double>()
        val f2List = mutableListOf<Double>(); val b2List = mutableListOf<Double>()
        val f3List = mutableListOf<Double>(); val b3List = mutableListOf<Double>()
        val f4List = mutableListOf<Double>(); val b4List = mutableListOf<Double>()
        val f1f2Pairs = mutableListOf<Pair<Double, Double>>()
        val h1h2List = mutableListOf<Double>()
        val a1p0List = mutableListOf<Double>()
        val cppsList = mutableListOf<Double>()
        val oqList = mutableListOf<Double>()
        val naqList = mutableListOf<Double>()
        var fryHits = 0
        var fryTotal = 0

        val frameVtl = DoubleArray(nFrames) { Double.NaN }
        val frameWeight = DoubleArray(nFrames) { Double.NaN }
        val winHann = SignalMath.hannWindow(winLen)
        val nfft = SignalMath.nextPow2(winLen * 4)
        val df = sr / nfft
        val cCm = 35000.0

        for (kIdx in voicedIdx.indices step stepSample) {
            val i = voicedIdx[kIdx]
            val f0 = f0Arr[i]
            val frame = y.copyOfRange(i * hop, i * hop + winLen)

            val peaks = extractFrameFormants(frame, sr, maxFormant)
            val p1 = peaks.firstOrNull { it.freqHz in 160.0..1150.0 }
            val p2 = peaks.firstOrNull { it.freqHz in 650.0..3100.0 && (p1 == null || it.freqHz > p1.freqHz + 180.0) }
            val p3 = peaks.firstOrNull { it.freqHz in 1750.0..4100.0 && (p2 == null || it.freqHz > p2.freqHz + 250.0) }
            val p4 = peaks.firstOrNull { it.freqHz in 2750.0..5350.0 && (p3 == null || it.freqHz > p3.freqHz + 300.0) }

            if (p1 != null) { f1List.add(p1.freqHz); b1List.add(p1.bandwidthHz) }
            if (p2 != null) { f2List.add(p2.freqHz); b2List.add(p2.bandwidthHz) }
            if (p1 != null && p2 != null) f1f2Pairs.add(p1.freqHz to p2.freqHz)
            if (p3 != null) { f3List.add(p3.freqHz); b3List.add(p3.bandwidthHz) }
            if (p4 != null) { f4List.add(p4.freqHz); b4List.add(p4.bandwidthHz) }

            val vParts = mutableListOf<Pair<Double, Double>>()
            if (p3 != null) vParts.add(0.45 to (5.0 * cCm / (4.0 * p3.freqHz)))
            if (p4 != null) vParts.add(0.55 to (7.0 * cCm / (4.0 * p4.freqHz)))
            if (vParts.isNotEmpty()) {
                frameVtl[i] = vParts.sumOf { it.first * it.second } / vParts.sumOf { it.first }
            }

            val wFrame = DoubleArray(winLen) { j -> frame[j] * winHann[j] }
            val mag = SignalMath.rfftMagnitude(wFrame, nfft)
            val h1 = peakDb(mag, df, f0 * 0.85, f0 * 1.15)
            val h2 = peakDb(mag, df, 2.0 * f0 * 0.85, 2.0 * f0 * 1.15)
            if (h1 != null && h2 != null) {
                val diff = correctH1H2ForFormants(h1 - h2, f0, p1?.freqHz, p1?.bandwidthHz, sr)
                h1h2List.add(diff)
                frameWeight[i] = clamp((15.0 - diff) / 14.0 * 100.0)
            }

            fryTotal++
            var isFry = f0Med != null && f0 < min(82.0, 0.58 * f0Med)
            if (!isFry && f0 >= 90.0 && h1 != null) {
                val sub = peakDb(mag, df, f0 * 0.42, f0 * 0.58)
                if (sub != null && sub > h1 - 6.0) isFry = true
            }
            if (isFry) fryHits++

            if (p1 != null && p1.freqHz > 460.0) {
                val a1 = peakDb(mag, df, p1.freqHz - 80.0, p1.freqHz + 80.0)
                val p0 = peakDb(mag, df, 220.0, 400.0)
                if (a1 != null && p0 != null) a1p0List.add(a1 - p0)
            }

            computeFrameCpp(mag, sr)?.let { cppsList.add(it) }
            estimateFrameIaif(frame, sr, f0)?.let { (oq, naq) -> oqList.add(oq); naqList.add(naq) }
        }

        val f1Med = SignalMath.median(f1List); val b1Med = SignalMath.median(b1List)
        val f2Med = SignalMath.median(f2List); val b2Med = SignalMath.median(b2List)
        val f3Med = SignalMath.median(f3List); val b3Med = SignalMath.median(b3List)
        val f4Med = SignalMath.median(f4List); val b4Med = SignalMath.median(b4List)
        val dispHz = when {
            f1Med != null && f4Med != null -> (f4Med - f1Med) / 3.0
            f1Med != null && f3Med != null -> (f3Med - f1Med) / 2.0
            else -> null
        }
        val vtlPartsAll = mutableListOf<Pair<Double, Double>>()
        if (f3Med != null) vtlPartsAll.add(0.45 to (5.0 * cCm / (4.0 * f3Med)))
        if (f4Med != null) vtlPartsAll.add(0.55 to (7.0 * cCm / (4.0 * f4Med)))
        val vtlCm = if (vtlPartsAll.isNotEmpty()) {
            vtlPartsAll.sumOf { it.first * it.second } / vtlPartsAll.sumOf { it.first }
        } else null
        val sizeScore = vtlCm?.let { clamp((19.2 - it) / (19.2 - 12.8) * 100.0) }

        val resonanceMetrics = ResonanceMetrics(
            f1Hz = f1Med?.let(::round1),
            f2Hz = f2Med?.let(::round1),
            f3Hz = f3Med?.let(::round1),
            f4Hz = f4Med?.let(::round1),
            b1Hz = b1Med?.let(::round1),
            b2Hz = b2Med?.let(::round1),
            b3Hz = b3Med?.let(::round1),
            b4Hz = b4Med?.let(::round1),
            dispersionHz = dispHz?.let(::round1),
            vtlCm = vtlCm?.let(::round2),
            sizeScore = sizeScore?.let(::round1),
        )

        // 4. Voiced LTAS, Alpha Ratio, Adaptive Spectral Tilt, Piriform Zero, Bark Sharpness
        val voicedSamples = collectMaskedSamples(y, hop, voicedMask)
        val speechSamples = collectMaskedSamples(y, hop, speechMask)
        val activeForPsd = if (voicedSamples.size >= 512) voicedSamples else speechSamples

        var alphaRatio: Double? = null
        var spectralTilt: Double? = null
        var effBw = sr / 2.0
        var sharpnessAcum: Double? = null
        var piriformZeroHz: Double? = null

        if (activeForPsd.size >= 512) {
            val (freqs, psd) = SignalMath.welchPsd(activeForPsd, sr, 2048)
            var eLo = 0.0; var eHi = 0.0; var corePeakDb = -200.0
            val tiltX = mutableListOf<Double>(); val tiltY = mutableListOf<Double>()
            val dfW = if (freqs.size > 1) freqs[1] - freqs[0] else 1.0
            val tiltLo = max(120.0, (f0Med ?: 120.0) * 0.90)

            var minPiriDb = 1e9
            var minPiriHz: Double? = null

            for (k in freqs.indices) {
                val f = freqs[k]
                val p = psd[k]
                val db = 10.0 * log10(p + 1e-18)
                if (f in 250.0..min(3000.0, sr * 0.45)) corePeakDb = max(corePeakDb, db)
                if (f in 50.0..1000.0) eLo += p * dfW
                if (f in 1000.0..min(5000.0, sr * 0.48)) eHi += p * dfW
                if (f in tiltLo..min(4000.0, sr * 0.45)) {
                    tiltX.add(log2(f)); tiltY.add(db)
                }
                if (f in 4000.0..min(6500.0, sr * 0.45) && db < minPiriDb) {
                    minPiriDb = db; minPiriHz = f
                }
            }
            if (eLo > 1e-15 && eHi > 1e-15) alphaRatio = 10.0 * log10(eHi / eLo)
            spectralTilt = SignalMath.linearSlope(tiltX, tiltY)
            piriformZeroHz = minPiriHz

            var highestF = 0.0
            for (k in freqs.indices) {
                val db = 10.0 * log10(psd[k] + 1e-18)
                if (db >= corePeakDb - 42.0) highestF = freqs[k]
            }
            if (highestF > 300.0) effBw = min(highestF, sr / 2.0)
            sharpnessAcum = computeBarkSharpness(freqs, psd, sr)
        }

        val h1h2Med = SignalMath.median(h1h2List)
        val cppsMed = SignalMath.median(cppsList)
        val hnrMed = SignalMath.median(hnrArr.filter { it.isFinite() })

        val wPartsAll = mutableListOf<Pair<Double, Double>>()
        if (h1h2Med != null) wPartsAll.add(0.50 to clamp((15.0 - h1h2Med) / 14.0 * 100.0))
        if (spectralTilt != null) wPartsAll.add(0.30 to clamp((spectralTilt - (-16.0)) / 10.0 * 100.0))
        if (alphaRatio != null) wPartsAll.add(0.20 to clamp((alphaRatio - (-24.0)) / 18.0 * 100.0))
        val weightScore = if (wPartsAll.isNotEmpty()) {
            wPartsAll.sumOf { it.first * it.second } / wPartsAll.sumOf { it.first }
        } else null

        val bPartsAll = mutableListOf<Pair<Double, Double>>()
        if (h1h2Med != null) bPartsAll.add(0.45 to clamp((h1h2Med - 2.5) / 14.0 * 100.0))
        if (hnrMed != null) bPartsAll.add(0.40 to clamp((22.0 - hnrMed) / 16.0 * 100.0))
        if (spectralTilt != null) bPartsAll.add(0.15 to clamp((-6.0 - spectralTilt) / 10.0 * 100.0))
        val breathinessScore = if (bPartsAll.isNotEmpty()) {
            bPartsAll.sumOf { it.first * it.second } / bPartsAll.sumOf { it.first }
        } else null

        val weightMetrics = WeightMetrics(
            alphaRatioDb = alphaRatio?.let(::round2),
            spectralTiltDbPerOct = spectralTilt?.let(::round2),
            h1H2Db = h1h2Med?.let(::round2),
            cppsDb = cppsMed?.let(::round2),
            hnrDb = hnrMed?.let(::round2),
            weightScore = weightScore?.let(::round1),
            breathinessScore = breathinessScore?.let(::round1),
        )

        val fullness = computeFullness(sizeScore, weightScore, breathinessScore, hnrMed)

        // 5. Style, Mandarin Prosody, VOT, Inhalation Breaths, 4Hz Modulation & Phrasing
        val fricCogs = mutableListOf<Double>()
        for (i in 0 until nFrames) {
            if (!speechMask[i] || voicedMask[i] || zcrArr[i] < 0.14) continue
            val frame = y.copyOfRange(i * hop, i * hop + winLen)
            val wFrame = DoubleArray(winLen) { j -> frame[j] * winHann[j] }
            val mag = SignalMath.rfftMagnitude(wFrame, nfft)
            var eHi = 0.0; var eLo = 0.0; var numCog = 0.0
            for (k in mag.indices) {
                val f = k * df; val p = mag[k] * mag[k]
                if (f >= 2500.0) { eHi += p; numCog += f * p }
                else if (f >= 200.0) eLo += p
            }
            if (eHi > eLo * 0.8 && eHi > 1e-10) fricCogs.add(numCog / eHi)
        }
        val fricCogMed = SignalMath.median(fricCogs)
        val vsaHz2 = if (f1f2Pairs.size >= 10) SignalMath.convexHullArea(f1f2Pairs) else null

        val attacksMs = mutableListOf<Double>()
        val votList = mutableListOf<Double>()
        val uptalkFlags = mutableListOf<Boolean>()
        val clauseDrops = mutableListOf<Double>()
        val hopSec = hop / sr

        for ((s, e) in segments) {
            if (e - s < 0.15) continue
            val i0 = max(0, ((s - 0.01) / hopSec).toInt())
            val i1 = min(nFrames - 1, ((min(e, s + 0.20)) / hopSec).toInt())
            if (i1 - i0 >= 3) {
                val lin = (i0..i1).map { 10.0.pow(rmsDbArr[it] / 20.0) }
                val pk = lin.maxOrNull() ?: 0.0
                if (pk > 1e-6) {
                    val t10 = lin.indexOfFirst { it >= 0.10 * pk }
                    val t90 = lin.indexOfFirst { it >= 0.90 * pk }
                    if (t10 >= 0 && t90 > t10) attacksMs.add((t90 - t10) * hopSec * 1000.0)
                }
            }
            // VOT proxy: unvoiced onset burst leading into first voiced frame
            val segFirst = max(0, (s / hopSec).toInt())
            val segLast = min(nFrames - 1, (e / hopSec).toInt())
            val firstVoiced = (segFirst..segLast).firstOrNull { voicedMask[it] }
            if (firstVoiced != null && firstVoiced > segFirst) {
                val votMs = (firstVoiced - segFirst) * hopSec * 1000.0
                if (votMs in 12.0..160.0) votList.add(votMs)
            }
            // Clause-level uptalk & head-to-tail pitch drop
            if (e - s >= 0.70) {
                val segVoiced = (segFirst..segLast).filter { voicedMask[it] }
                if (segVoiced.size >= 8) {
                    val head = segVoiced.take(max(2, segVoiced.size / 3)).map { f0Arr[it] }
                    val tail = segVoiced.takeLast(max(2, segVoiced.size / 3)).map { f0Arr[it] }
                    val hMed = SignalMath.median(head)
                    val tMed = SignalMath.median(tail)
                    if (hMed != null && tMed != null && hMed > 0 && tMed > 0) {
                        clauseDrops.add(12.0 * log2(tMed / hMed))
                    }
                    val last350 = segVoiced.filter { times[it] >= times[segVoiced.last()] - 0.35 }
                    if (last350.size >= 4) {
                        val refF = f0Arr[last350.first()]
                        val slp = SignalMath.linearSlope(
                            last350.map { times[it] },
                            last350.map { 12.0 * log2(f0Arr[it] / refF) },
                        )
                        if (slp != null) uptalkFlags.add(slp > 1.5)
                    }
                }
            }
        }
        val onsetMs = SignalMath.median(attacksMs)
        val hardOnsetRatio = if (attacksMs.isNotEmpty()) attacksMs.count { it < 25.0 }.toDouble() / attacksMs.size else null

        // Inhalation breath detection in gaps between speech segments
        val breathCogs = mutableListOf<Double>()
        var breathCount = 0
        for (i in 1 until segments.size) {
            val gapStart = segments[i - 1].second
            val gapEnd = segments[i].first
            val gapDur = gapEnd - gapStart
            if (gapDur !in 0.15..1.20) continue
            val g0 = max(0, (gapStart / hopSec).toInt())
            val g1 = min(nFrames - 1, (gapEnd / hopSec).toInt())
            if (g1 <= g0 + 2) continue
            val gapRms = (g0..g1).map { rmsDbArr[it] }.average()
            val gapZcr = (g0..g1).map { zcrArr[it] }.average()
            if (gapRms in (noiseFloor + 3.0)..(speechPeak - 10.0) && gapZcr > 0.10) {
                breathCount++
                val midF = (g0 + g1) / 2
                val frame = y.copyOfRange(midF * hop, min(y.size, midF * hop + winLen))
                if (frame.size == winLen) {
                    val mag = SignalMath.rfftMagnitude(DoubleArray(winLen) { j -> frame[j] * winHann[j] }, nfft)
                    var eTot = 0.0; var num = 0.0
                    for (k in mag.indices) {
                        val f = k * df
                        if (f in 500.0..8000.0) { val p = mag[k] * mag[k]; eTot += p; num += f * p }
                    }
                    if (eTot > 1e-12) breathCogs.add(num / eTot)
                }
            }
        }
        val avgBreathGroupSec = if (segments.isNotEmpty()) {
            val groups = max(1, breathCount + 1)
            speechDurationSec / groups
        } else null

        // 4 Hz speech modulation fluctuation index (syllable envelope rhythm)
        val modulation4Hz = compute4HzModulation(rmsDbArr, 1.0 / hopSec)

        // Tone-removed Mandarin macro-intonation
        var macroSd: Double? = null
        if (voicedIdx.size >= 15 && f0Med != null) {
            val stArr = DoubleArray(nFrames)
            var last = 0.0
            for (i in 0 until nFrames) {
                if (voicedMask[i]) last = 12.0 * log2(f0Arr[i] / f0Med)
                stArr[i] = last
            }
            val smooth = SignalMath.gaussianSmooth1D(stArr, 0.35 / hopSec)
            macroSd = SignalMath.stdDev(voicedIdx.map { smooth[it] })
        }

        val styleMetrics = StyleProsodyMetrics(
            fricativeCogHz = fricCogMed?.let(::round1),
            vsaHz2 = vsaHz2?.let { round(it) },
            onsetAttackMs = onsetMs?.let(::round1),
            hardOnsetRatio = hardOnsetRatio?.let(::round3),
            macroIntonationSdSt = macroSd?.let(::round2),
            vocalFryRatio = if (fryTotal > 0) round3(fryHits.toDouble() / fryTotal) else null,
            nasalityA1P0Db = SignalMath.median(a1p0List)?.let(::round2),
        )

        // 6. Stability, Passaggio, True Waveform Jitter/Shimmer & Timeline
        val passaggio = mutableListOf<PassaggioEvent>()
        var maxVoicedRun = 0; var curRun = 0
        for (i in 0 until nFrames) {
            if (voicedMask[i]) { curRun++; maxVoicedRun = max(maxVoicedRun, curRun) } else curRun = 0
        }
        for (k in 1 until voicedIdx.size) {
            val prev = voicedIdx[k - 1]
            val curr = voicedIdx[k]
            if (times[curr] - times[prev] <= 0.04) {
                val jump = 12.0 * log2(f0Arr[curr] / f0Arr[prev])
                if (abs(jump) >= 5.0 && passaggio.size < 12) {
                    passaggio.add(
                        PassaggioEvent(
                            timeSec = round2(times[curr]),
                            fromHz = round1(f0Arr[prev]),
                            toHz = round1(f0Arr[curr]),
                            jumpSemitones = round1(jump),
                        )
                    )
                }
            }
        }
        val (jitterPct, shimmerPct) = computeWaveformJitterShimmer(y, sr, hop, winLen, f0Arr, voicedMask)

        // Sliding window timeline (2s window, 1s step)
        val rawTimeline = mutableListOf<TimelinePoint>()
        val wSec = if (durationSec >= 5.0) 2.0 else 1.0
        val stSec = if (durationSec >= 5.0) 1.0 else 0.5
        var tCur = 0.0
        while (tCur < durationSec - 0.15) {
            val tEnd = min(durationSec, tCur + wSec)
            val tMid = (tCur + tEnd) * 0.5
            val inWin = (0 until nFrames).filter { voicedMask[it] && times[it] in tCur..tEnd }
            if (inWin.size >= 3) {
                val f0W = SignalMath.median(inWin.map { f0Arr[it] })
                val vtlW = SignalMath.median(inWin.map { frameVtl[it] }.filter { it.isFinite() })
                val wW = SignalMath.median(inWin.map { frameWeight[it] }.filter { it.isFinite() })
                val femT = computePerceptualScore(f0W, vtlW, wW)
                rawTimeline.add(
                    TimelinePoint(
                        timeSec = round2(tMid),
                        f0Hz = f0W?.let(::round1),
                        vtlCm = vtlW?.let(::round2),
                        weightScore = wW?.let(::round1),
                        feminineTendency = femT?.let(::round1),
                    )
                )
            }
            tCur += stSec
        }

        // Optional real wav2vec2_age_gender ONNX perceptual scoring
        val onnxPerc = if (enableOnnx && rawTimeline.isNotEmpty()) {
            PlatformOnnxEngine.predictGenderPerceptual(samples, sampleRate, rawTimeline.map { it.timeSec })
        } else null

        val timeline = if (onnxPerc != null && onnxPerc.sliceScores.isNotEmpty()) {
            val scoreMap = onnxPerc.sliceScores.toMap()
            rawTimeline.map { pt ->
                val neural = scoreMap[pt.timeSec]
                if (neural != null) pt.copy(feminineTendency = round1(neural)) else pt
            }
        } else rawTimeline

        val f0Drift = if (timeline.size >= 5 && (timeline.last().timeSec - timeline.first().timeSec) >= 8.0 && f0Med != null) {
            val pts = timeline.filter { it.f0Hz != null }
            SignalMath.linearSlope(pts.map { it.timeSec }, pts.map { 12.0 * log2(it.f0Hz!! / f0Med) })?.times(60.0)
        } else null

        val vtlDrift = if (timeline.size >= 5 && (timeline.last().timeSec - timeline.first().timeSec) >= 8.0) {
            val pts = timeline.filter { it.vtlCm != null }
            SignalMath.linearSlope(pts.map { it.timeSec }, pts.map { it.vtlCm!! })?.times(60.0)
        } else null

        val roughness = ((shimmerPct ?: 2.0) * 6.0 + max(0.0, 18.0 - (hnrMed ?: 16.0)) * 3.0).coerceIn(0.0, 100.0)
        var strainFlags = 0
        if (jitterPct != null && jitterPct > 1.8) strainFlags++
        if (shimmerPct != null && shimmerPct > 6.5) strainFlags++
        if (roughness > 58.0) strainFlags++
        if (h1h2Med != null && h1h2Med < 0.0) strainFlags++
        val strainRisk = when {
            strainFlags >= 3 -> "high"
            strainFlags >= 2 -> "moderate"
            else -> "low"
        }

        var breathFlags = 0
        if (breathinessScore != null && breathinessScore >= 68.0) breathFlags++
        if (hnrMed != null && hnrMed < 10.5) breathFlags++
        if (h1h2Med != null && h1h2Med > 12.5) breathFlags++
        val breathRisk = when {
            breathFlags >= 3 -> "high"
            breathFlags >= 2 -> "moderate"
            else -> "low"
        }

        val healthNotes = mutableListOf<String>()
        if (strainRisk == "high") healthNotes.add("检测到较明显的声带紧绷/挤压代偿风险，建议立即暂停高强度练习并做 SOVT 吸管/哼鸣放松。")
        else if (strainRisk == "moderate") healthNotes.add("存在轻度发声紧绷倾向，注意放松下颌、舌根与颈前肌群。")
        if (breathRisk == "high") healthNotes.add("气声漏气成分偏重（HNR 偏低），建议把“大漏气”调整为“轻触闭合的薄声带振动”。")
        if (passaggio.size >= 3) healthNotes.add("检测到 ${passaggio.size} 次 >5 半音音高断层，建议通过小音量 ng 滑音平滑过渡换声点。")
        if (healthNotes.isEmpty()) healthNotes.add("声带振动稳定性与发声效率处于安全舒适区间，未发现明显挤压或过度漏气风险。")

        val stabilityMetrics = StabilityHealthMetrics(
            f0DriftStPerMin = f0Drift?.let(::round2),
            vtlDriftCmPerMin = vtlDrift?.let(::round2),
            pitchBreakCount = passaggio.size,
            jitterPct = jitterPct?.let(::round2),
            shimmerPct = shimmerPct?.let(::round2),
            roughnessScore = round1(roughness),
            strainRisk = strainRisk,
            breathinessRisk = breathRisk,
            maxVoicedSec = round2(maxVoicedRun * hopSec),
            healthNotes = healthNotes,
            timeline = timeline,
            passaggioEvents = passaggio,
        )

        // 7. Quality Report
        val qWarns = mutableListOf<String>()
        if (sampleRate < 16000 || effBw < 6000.0) qWarns.add("有效频宽偏窄（约 ${effBw.roundToInt()} Hz），清擦音 COG 与高频声带重量置信度降低。")
        if (snrDb < 12.0) qWarns.add("环境信噪比偏低（约 ${round1(snrDb)} dB），背景噪声可能影响 HNR 与微扰精度。")
        if (clipRatio > 0.002) qWarns.add("检测到音频削波失真（${round2(clipRatio * 100)}%），请适当拉远麦距。")
        if (speechDurationSec < 2.0) qWarns.add("有效纯人声偏短（${round1(speechDurationSec)}s），建议录制 5–30 秒以上获取更稳统计。")
        val qStatus = when {
            speechDurationSec < 1.0 || snrDb < 8.0 || clipRatio > 0.02 -> "poor"
            qWarns.isNotEmpty() -> "warn"
            else -> "good"
        }
        val qualityReport = QualityReport(
            sampleRateHz = sampleRate,
            durationSec = round2(durationSec),
            speechDurationSec = round2(speechDurationSec),
            effectiveBandwidthHz = round1(effBw),
            snrDb = round1(snrDb),
            clippingRatio = round3(clipRatio),
            status = qStatus,
            vadBackend = vadBackend,
            warnings = qWarns,
        )

        // 8. Phase 3 Advanced & Perceptual Outliers
        val overallFem = onnxPerc?.overallFemininePct ?: SignalMath.median(timeline.mapNotNull { it.feminineTendency })
        val perceptualBackend = onnxPerc?.backend ?: "dsp_acoustic_composite"
        val outlierNotes = when (target.profile) {
            TargetProfile.MTF -> timeline.filter { (it.feminineTendency ?: 100.0) < 60.0 }
                .sortedBy { it.feminineTendency }.take(3)
                .map { "${it.timeSec}s：听觉倾向 ${it.feminineTendency}/100（F0=${it.f0Hz ?: "—"} Hz, VTL=${it.vtlCm ?: "—"} cm）" }
            TargetProfile.FTM -> timeline.filter { (it.feminineTendency ?: 0.0) > 40.0 }
                .sortedByDescending { it.feminineTendency }.take(3)
                .map { "${it.timeSec}s：听觉倾向 ${it.feminineTendency}/100（F0=${it.f0Hz ?: "—"} Hz, VTL=${it.vtlCm ?: "—"} cm）" }
            TargetProfile.ANDROGYNOUS, TargetProfile.CUSTOM -> timeline.filter { abs((it.feminineTendency ?: 50.0) - 50.0) > 22.0 }
                .sortedByDescending { abs((it.feminineTendency ?: 50.0) - 50.0) }.take(3)
                .map { "${it.timeSec}s：听觉倾向 ${it.feminineTendency}/100（F0=${it.f0Hz ?: "—"} Hz）" }
        }

        val advanced = AdvancedMetrics(
            glottalOq = SignalMath.median(oqList)?.let(::round3),
            glottalNaq = SignalMath.median(naqList)?.let(::round3),
            piriformZeroHz = piriformZeroHz?.let(::round1),
            sharpnessAcum = sharpnessAcum?.let(::round2),
            modulation4HzScore = modulation4Hz?.let(::round1),
            votProxyMs = SignalMath.median(votList)?.let(::round1),
            breathCount = breathCount,
            breathCentroidHz = SignalMath.median(breathCogs)?.let(::round1),
            avgBreathGroupSec = avgBreathGroupSec?.let(::round2),
            uptalkRatio = if (uptalkFlags.isNotEmpty()) round3(uptalkFlags.count { it }.toDouble() / uptalkFlags.size) else null,
            clauseDropSt = SignalMath.median(clauseDrops)?.let(::round2),
            f2F1Ratio = if (f1Med != null && f2Med != null && f1Med > 0) round2(f2Med / f1Med) else null,
            f3F2Ratio = if (f2Med != null && f3Med != null && f2Med > 0) round2(f3Med / f2Med) else null,
            overallFeminineTendency = overallFem?.let(::round1),
            perceptualBackend = perceptualBackend,
            outlierNotes = outlierNotes,
        )

        val diagnostics = DiagnosticsEngine.evaluate(
            target, pitchMetrics, resonanceMetrics, weightMetrics, fullness, styleMetrics, stabilityMetrics, advanced
        )

        return VoiceReport(
            id = id,
            label = label,
            timestampMs = timestampMs,
            target = target,
            quality = qualityReport,
            pitch = pitchMetrics,
            resonance = resonanceMetrics,
            weight = weightMetrics,
            fullness = fullness,
            style = styleMetrics,
            stability = stabilityMetrics,
            advanced = advanced,
            diagnostics = diagnostics,
            savedWavPath = savedWavPath,
        )
    }

    private fun compute4HzModulation(rmsDbArr: DoubleArray, frameRateHz: Double): Double? {
        if (rmsDbArr.size < 32) return null
        val env = DoubleArray(rmsDbArr.size) { 10.0.pow(rmsDbArr[it] / 20.0) }
        val mean = env.average()
        val centered = DoubleArray(env.size) { env[it] - mean }
        val win = SignalMath.hannWindow(centered.size)
        val nfft = SignalMath.nextPow2(centered.size)
        val mag = SignalMath.rfftMagnitude(DoubleArray(centered.size) { centered[it] * win[it] }, nfft)
        val df = frameRateHz / nfft
        var e4 = 0.0; var eTot = 0.0
        for (k in 1 until mag.size) {
            val f = k * df
            val p = mag[k] * mag[k]
            if (f in 0.5..16.0) eTot += p
            if (f in 2.0..6.5) e4 += p
        }
        return if (eTot > 1e-12) clamp((e4 / eTot) * 140.0) else null
    }

    private fun computePerceptualScore(f0: Double?, vtl: Double?, weight: Double?): Double? {
        val parts = mutableListOf<Pair<Double, Double>>()
        if (vtl != null) parts.add(0.45 to sigmoid((15.75 - vtl) * 1.15) * 100.0)
        if (f0 != null) parts.add(0.30 to sigmoid((f0 - 165.0) / 28.0) * 100.0)
        if (weight != null) parts.add(0.25 to sigmoid((50.0 - weight) / 18.0) * 100.0)
        if (parts.isEmpty()) return null
        return parts.sumOf { it.first * it.second } / parts.sumOf { it.first }
    }

    private fun computeFrameCpp(mag: DoubleArray, sr: Double): Double? {
        val nfft = (mag.size - 1) * 2
        val re = DoubleArray(nfft)
        val im = DoubleArray(nfft)
        for (k in mag.indices) {
            val l = 20.0 * log10(mag[k] + 1e-12)
            re[k] = l
            if (k in 1 until mag.size - 1) re[nfft - k] = l
        }
        SignalMath.fft(re, im, inverse = true)
        val qMin = max(2, (sr / 420.0).toInt())
        val qMax = min(nfft / 2 - 1, (sr / 65.0).toInt())
        if (qMin >= qMax) return null
        var pk = -1e9; var sum = 0.0
        for (q in qMin..qMax) {
            val v = abs(re[q])
            sum += v
            if (v > pk) pk = v
        }
        val avg = sum / (qMax - qMin + 1)
        return ((pk - avg) * 10.0).coerceIn(0.0, 28.0)
    }

    private fun estimateFrameIaif(frame: DoubleArray, sr: Double, f0: Double): Pair<Double, Double>? {
        if (f0 !in 70.0..380.0) return null
        val ds = SignalMath.resampleLinear(frame, sr, 16000.0)
        if (ds.size < 120) return null
        val win = SignalMath.hannWindow(ds.size)
        val w1 = DoubleArray(ds.size) { i -> ds[i] * win[i] }
        val hg1 = SignalMath.burgLpc(w1, 1)
        val y1 = firFilter(ds, hg1)
        val hvt = SignalMath.burgLpc(DoubleArray(y1.size) { i -> y1[i] * win[i] }, 16)
        val gDeriv = firFilter(ds, hvt)
        val gFlow = DoubleArray(gDeriv.size)
        var acc = 0.0
        for (i in gDeriv.indices) {
            acc = 0.98 * acc + gDeriv[i]
            gFlow[i] = acc
        }
        val minF = gFlow.minOrNull() ?: return null
        val maxF = gFlow.maxOrNull() ?: return null
        val fAc = maxF - minF
        val dPeak = gDeriv.maxOfOrNull { abs(it) } ?: return null
        if (fAc <= 1e-7 || dPeak <= 1e-7) return null
        val t0Samples = 16000.0 / f0
        val naq = fAc / (dPeak * t0Samples)
        val oq = gFlow.count { (it - minF) >= 0.50 * fAc }.toDouble() / gFlow.size
        return if (oq in 0.15..0.90 && naq in 0.02..0.45) oq to naq else null
    }

    private fun firFilter(x: DoubleArray, b: DoubleArray): DoubleArray = DoubleArray(x.size) { n ->
        var s = 0.0
        for (k in b.indices) if (n - k >= 0) s += b[k] * x[n - k]
        s
    }

    private fun computeBarkSharpness(freqs: DoubleArray, psd: DoubleArray, sr: Double): Double? {
        val edges = doubleArrayOf(
            20.0, 100.0, 200.0, 300.0, 400.0, 510.0, 630.0, 770.0, 920.0, 1080.0, 1270.0, 1480.0,
            1720.0, 2000.0, 2320.0, 2700.0, 3150.0, 3700.0, 4400.0, 5300.0, 6400.0, 7700.0, 9500.0, 12000.0, 15500.0
        )
        val loud = DoubleArray(24)
        val df = if (freqs.size > 1) freqs[1] - freqs[0] else 1.0
        for (b in 0 until 24) {
            val lo = edges[b]; val hi = min(edges[b + 1], sr * 0.48)
            if (lo >= hi) continue
            var e = 0.0
            for (k in freqs.indices) if (freqs[k] >= lo && freqs[k] < hi) e += psd[k] * df
            loud[b] = e.coerceAtLeast(0.0).pow(0.23)
        }
        val tot = loud.sum()
        if (tot <= 1e-12) return null
        var num = 0.0
        for (b in 0 until 24) {
            val z = b + 1.0
            val g = if (z <= 16.0) 1.0 else 0.066 * exp(0.171 * z)
            num += loud[b] * g * z
        }
        return (0.11 * num / tot).coerceIn(0.2, 5.0)
    }

    private fun collectMaskedSamples(y: DoubleArray, hop: Int, mask: BooleanArray): DoubleArray {
        val total = mask.count { it } * hop
        if (total <= 0) return DoubleArray(0)
        val out = DoubleArray(min(total, y.size))
        var pos = 0
        for (i in mask.indices) {
            if (!mask[i]) continue
            val s0 = i * hop
            val len = min(hop, min(y.size - s0, out.size - pos))
            if (len > 0) {
                y.copyInto(out, pos, s0, s0 + len)
                pos += len
            }
        }
        return out.copyOf(pos)
    }

    private fun computeFullness(
        sizeScore: Double?,
        weightScore: Double?,
        breathinessScore: Double?,
        hnrDb: Double?,
    ): FullnessBalance {
        if (sizeScore == null || weightScore == null) {
            return FullnessBalance("unknown", "数据不足", sizeScore, weightScore, null, "有效浊音过短，暂无法判断尺寸与重量平衡。")
        }
        val expected = 84.0 - 0.64 * sizeScore
        val gap = weightScore - expected
        if ((breathinessScore ?: 0.0) >= 70.0 && (hnrDb ?: 20.0) < 11.0) {
            return FullnessBalance(
                "breathy_weak", "漏气偏虚 (Breathy)", round1(sizeScore), round1(weightScore), round1(gap),
                "声带闭合偏松、气声成分偏高，建议在保持轻重量的同时微增声门轻触闭合度。"
            )
        }
        return when {
            gap > 18.0 -> FullnessBalance(
                "overfull_buzzy", "过满 / 嗡嗡感 (Overfull)", round1(sizeScore), round1(weightScore), round1(gap),
                "共鸣空间相对较小但声带重量偏重，容易产生挤压或嗡嗡感，优先减轻声带厚度与胸声推力。"
            )
            gap < -18.0 -> FullnessBalance(
                "underfull_hollow", "空洞 / 发虚 (Hollow)", round1(sizeScore), round1(weightScore), round1(gap),
                "共鸣空间偏大但声带重量偏轻，听感偏空洞，可根据目标缩小共鸣或适度增加声带闭合。"
            )
            sizeScore >= 60.0 -> FullnessBalance(
                "balanced_bright", "明亮平衡 (Bright)", round1(sizeScore), round1(weightScore), round1(gap),
                "小巧明亮的共鸣与轻盈的声带重量自然协调，接近典型女性平衡带。"
            )
            sizeScore <= 40.0 -> FullnessBalance(
                "balanced_dark", "浑厚平衡 (Dark)", round1(sizeScore), round1(weightScore), round1(gap),
                "宽阔浑厚的共鸣与扎实的声带重量自然协调，接近典型男性平衡带。"
            )
            else -> FullnessBalance(
                "balanced_neutral", "中性平衡 (Neutral)", round1(sizeScore), round1(weightScore), round1(gap),
                "声道尺寸与声带重量处于协调的中性平衡区，自然无挤压或空洞感。"
            )
        }
    }

    /** Synthesize realistic formant-filtered voice samples for built-in self-testing & unit tests. */
    fun synthesizeTestVoice(kind: String, sr: Int = 44100): FloatArray {
        val rng = Random(2026)
        data class Cfg(val f0: Double, val scale: Double, val rolloff: Double, val breath: Double)
        val cfg = when (kind) {
            "fem_balanced" -> Cfg(218.0, 1.22, 2.20, 0.015)
            "masc_balanced" -> Cfg(116.0, 0.98, 0.55, 0.008)
            "overfull_buzzy" -> Cfg(208.0, 1.20, 0.45, 0.006)
            else -> Cfg(135.0, 0.96, 2.45, 0.045)
        }
        val vowels = listOf(
            listOf(680.0 to 70.0, 1150.0 to 95.0, 2420.0 to 120.0, 3450.0 to 160.0),
            listOf(310.0 to 55.0, 2180.0 to 100.0, 2750.0 to 130.0, 3600.0 to 165.0),
            listOf(360.0 to 60.0, 820.0 to 85.0, 2350.0 to 120.0, 3400.0 to 160.0),
        )
        val segLen = (0.75 * sr).toInt()
        val gapLen = (0.18 * sr).toInt()
        val out = ArrayList<Float>((segLen + gapLen) * 6)
        val maxK = min(40, ((sr * 0.40) / cfg.f0).toInt())

        repeat(2) {
            for (vFormants in vowels) {
                var sig = DoubleArray(segLen)
                var phase = 0.0
                for (n in 0 until segLen) {
                    val f0t = cfg.f0 * 2.0.pow((1.5 * sin(2.0 * PI * 0.5 * n / sr)) / 12.0)
                    phase += 2.0 * PI * f0t / sr
                    var s = 0.0
                    for (k in 1..maxK) s += sin(k * phase) / k.toDouble().pow(cfg.rolloff)
                    sig[n] = s + cfg.breath * (rng.nextDouble() * 2.0 - 1.0)
                }
                for ((f, bw) in vFormants) {
                    sig = resonator(sig, f * cfg.scale, bw * cfg.scale, sr.toDouble())
                }
                val peak = sig.maxOf { abs(it) } + 1e-9
                val atk = (0.04 * sr).toInt()
                for (n in 0 until segLen) {
                    val env = min(1.0, min(n.toDouble() / atk, (segLen - 1 - n).toDouble() / atk))
                    out.add((sig[n] / peak * 0.65 * env).toFloat())
                }
                repeat(gapLen) { out.add(((rng.nextDouble() - 0.5) * 0.001).toFloat()) }
            }
        }
        return out.toFloatArray()
    }

    private fun resonator(x: DoubleArray, freqHz: Double, bwHz: Double, sr: Double): DoubleArray {
        val r = exp(-PI * bwHz / sr)
        val theta = 2.0 * PI * freqHz / sr
        val a1 = -2.0 * r * cos(theta)
        val a2 = r * r
        val b0 = 1.0 + a1 + a2
        val y = DoubleArray(x.size)
        for (i in x.indices) {
            val y1 = if (i >= 1) y[i - 1] else 0.0
            val y2 = if (i >= 2) y[i - 2] else 0.0
            y[i] = b0 * x[i] - a1 * y1 - a2 * y2
        }
        return y
    }
}
