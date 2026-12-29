package app.voinalyzer.cmp.dsp

import kotlin.math.*

/**
 * Pure Kotlin Multiplatform signal-processing primitives:
 * Radix-2 FFT, Burg LPC + Durand-Kerner complex root finder (for F1-F4 & B1-B4),
 * Welch PSD, Gaussian 1D smoothing, and 2D ConvexHull area.
 */
object SignalMath {

    fun nextPow2(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    fun hannWindow(n: Int): DoubleArray = DoubleArray(n) { i ->
        if (n <= 1) 1.0 else 0.5 * (1.0 - cos(2.0 * PI * i / (n - 1)))
    }

    /** In-place iterative radix-2 Cooley-Tukey FFT. */
    fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        val sign = if (inverse) 1.0 else -1.0
        while (len <= n) {
            val ang = sign * 2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }

    /** Compute one-sided magnitude spectrum (length nfft/2 + 1). */
    fun rfftMagnitude(frame: DoubleArray, nfft: Int): DoubleArray {
        val re = DoubleArray(nfft)
        val im = DoubleArray(nfft)
        val copyLen = min(frame.size, nfft)
        for (i in 0 until copyLen) re[i] = frame[i]
        fft(re, im, inverse = false)
        val bins = nfft / 2 + 1
        return DoubleArray(bins) { k -> hypot(re[k], im[k]) }
    }

    /** Welch power spectral density estimate (freqs, psd). */
    fun welchPsd(signal: DoubleArray, sr: Double, segLen: Int = 1024): Pair<DoubleArray, DoubleArray> {
        val nSeg = min(nextPow2(min(segLen, max(256, signal.size))), 2048)
        val hop = nSeg / 2
        val win = hannWindow(nSeg)
        val winPow = win.sumOf { it * it }
        val bins = nSeg / 2 + 1
        val psd = DoubleArray(bins)
        var count = 0

        var pos = 0
        while (pos + nSeg <= signal.size) {
            val frame = DoubleArray(nSeg) { i -> signal[pos + i] * win[i] }
            val mag = rfftMagnitude(frame, nSeg)
            for (k in 0 until bins) {
                psd[k] += (mag[k] * mag[k]) / (sr * winPow + 1e-18)
            }
            count++
            pos += hop
        }
        if (count == 0) {
            val frame = DoubleArray(nSeg) { i -> if (i < signal.size) signal[i] * win[i] else 0.0 }
            val mag = rfftMagnitude(frame, nSeg)
            for (k in 0 until bins) psd[k] = (mag[k] * mag[k]) / (sr * winPow + 1e-18)
            count = 1
        }
        for (k in 0 until bins) {
            psd[k] /= count
            if (k in 1 until bins - 1) psd[k] *= 2.0
        }
        val freqs = DoubleArray(bins) { k -> k * sr / nSeg }
        return freqs to psd
    }

    /** Burg LPC method returning [1.0, a1, ..., aOrder] (same core algorithm as Praat Formant Burg). */
    fun burgLpc(x: DoubleArray, order: Int): DoubleArray {
        val n = x.size
        if (n <= order + 2) return doubleArrayOf(1.0)
        val ef = x.copyOf()
        val eb = x.copyOf()
        var a = DoubleArray(order + 1)
        a[0] = 1.0

        for (m in 1..order) {
            var num = 0.0
            var den = 0.0
            for (i in m until n) {
                num += ef[i] * eb[i - 1]
                den += ef[i] * ef[i] + eb[i - 1] * eb[i - 1]
            }
            if (den <= 1e-14) break
            val km = (-2.0 * num / den).coerceIn(-0.9995, 0.9995)

            val aPrev = a.copyOf()
            a[m] = km
            for (k in 1 until m) {
                a[k] = aPrev[k] + km * aPrev[m - k]
            }

            // Update forward/backward prediction errors in reverse to avoid overwriting eb[i-1]
            for (i in n - 1 downTo m) {
                val fOld = ef[i]
                val bOld = eb[i - 1]
                ef[i] = fOld + km * bOld
                eb[i] = bOld + km * fOld
            }
        }
        return a
    }

    data class FormantPeak(val freqHz: Double, val bandwidthHz: Double)

    /**
     * Find LPC polynomial roots via Durand-Kerner complex iteration and convert to (freqHz, bandwidthHz).
     * Mirrors Praat's `To Formant (burg)` extraction.
     */
    fun extractFormantsFromLpc(a: DoubleArray, sr: Double): List<FormantPeak> {
        val deg = a.size - 1
        if (deg < 2) return emptyList()

        // Polynomial P(z) = z^deg + a[1]*z^(deg-1) + ... + a[deg]
        val rRe = DoubleArray(deg)
        val rIm = DoubleArray(deg)
        for (k in 0 until deg) {
            val angle = 2.0 * PI * k / deg + 0.13
            val rad = 0.72 + 0.15 * (k % 2)
            rRe[k] = rad * cos(angle)
            rIm[k] = rad * sin(angle)
        }

        for (iter in 0 until 45) {
            var maxDelta = 0.0
            for (i in 0 until deg) {
                val zr = rRe[i]
                val zi = rIm[i]
                // Horner evaluation of P(z)
                var pr = 1.0
                var pi = 0.0
                for (k in 1..deg) {
                    val nr = pr * zr - pi * zi + a[k]
                    val ni = pr * zi + pi * zr
                    pr = nr
                    pi = ni
                }
                // Denominator prod_{j != i} (z_i - z_j)
                var dr = 1.0
                var di = 0.0
                for (j in 0 until deg) {
                    if (j == i) continue
                    val diffR = zr - rRe[j]
                    val diffI = zi - rIm[j]
                    val nr = dr * diffR - di * diffI
                    val ni = dr * diffI + di * diffR
                    dr = nr
                    di = ni
                }
                val dMag2 = dr * dr + di * di + 1e-18
                val stepR = (pr * dr + pi * di) / dMag2
                val stepI = (pi * dr - pr * di) / dMag2
                rRe[i] -= stepR
                rIm[i] -= stepI
                maxDelta = max(maxDelta, hypot(stepR, stepI))
            }
            if (maxDelta < 1e-7) break
        }

        val peaks = mutableListOf<FormantPeak>()
        for (i in 0 until deg) {
            if (rIm[i] > 1e-5) { // Upper half-plane conjugate root
                val mag = hypot(rRe[i], rIm[i])
                if (mag <= 0.15 || mag >= 1.02) continue
                val safeMag = min(mag, 0.9995)
                val freq = atan2(rIm[i], rRe[i]) * (sr / (2.0 * PI))
                val bw = -ln(safeMag) * (sr / PI)
                if (freq in 140.0..(sr * 0.48) && bw in 15.0..1200.0) {
                    peaks.add(FormantPeak(freq, bw))
                }
            }
        }
        return peaks.sortedBy { it.freqHz }
    }

    /** Simple linear resampling (fast and clean for 48k/44.1k -> 10k-12k formant analysis). */
    fun resampleLinear(x: DoubleArray, fromSr: Double, toSr: Double): DoubleArray {
        if (abs(fromSr - toSr) < 1.0 || x.isEmpty()) return x.copyOf()
        val ratio = fromSr / toSr
        val outLen = max(1, (x.size / ratio).toInt())
        return DoubleArray(outLen) { i ->
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, x.size - 1)
            val next = min(idx + 1, x.size - 1)
            val frac = pos - idx
            x[idx] * (1.0 - frac) + x[next] * frac
        }
    }

    /** Pre-emphasis filter y[n] = x[n] - alpha * x[n-1]. */
    fun preEmphasis(x: DoubleArray, sr: Double, fromHz: Double = 50.0): DoubleArray {
        val alpha = exp(-2.0 * PI * fromHz / sr)
        val out = DoubleArray(x.size)
        if (x.isEmpty()) return out
        out[0] = x[0]
        for (i in 1 until x.size) out[i] = x[i] - alpha * x[i - 1]
        return out
    }

    fun median(values: List<Double>): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) * 0.5
    }

    fun percentile(values: List<Double>, p: Double): Double? {
        if (values.isEmpty()) return null
        val s = values.sorted()
        val idx = ((p / 100.0) * (s.size - 1)).coerceIn(0.0, (s.size - 1).toDouble())
        val lo = idx.toInt()
        val hi = min(lo + 1, s.size - 1)
        val frac = idx - lo
        return s[lo] * (1.0 - frac) + s[hi] * frac
    }

    fun stdDev(values: List<Double>): Double? {
        if (values.size < 2) return null
        val mean = values.average()
        val v = values.sumOf { (it - mean) * (it - mean) } / values.size
        return sqrt(v)
    }

    fun linearSlope(xs: List<Double>, ys: List<Double>): Double? {
        if (xs.size < 2 || xs.size != ys.size) return null
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            val dx = xs[i] - mx
            num += dx * (ys[i] - my)
            den += dx * dx
        }
        return if (den > 1e-12) num / den else null
    }

    fun gaussianSmooth1D(data: DoubleArray, sigma: Double): DoubleArray {
        val radius = max(1, (sigma * 3.0).toInt())
        val kernel = DoubleArray(radius * 2 + 1)
        var sum = 0.0
        for (k in -radius..radius) {
            val v = exp(-0.5 * (k / sigma) * (k / sigma))
            kernel[k + radius] = v
            sum += v
        }
        for (i in kernel.indices) kernel[i] /= sum
        return DoubleArray(data.size) { i ->
            var acc = 0.0
            for (k in -radius..radius) {
                val idx = (i + k).coerceIn(0, data.size - 1)
                acc += data[idx] * kernel[k + radius]
            }
            acc
        }
    }

    /** 2D Convex Hull polygon area via Andrew's Monotone Chain (for Vowel Space Area). */
    fun convexHullArea(points: List<Pair<Double, Double>>): Double? {
        if (points.size < 3) return null
        val pts = points.sortedWith(compareBy({ it.first }, { it.second }))
        fun cross(o: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>): Double =
            (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)

        val lower = mutableListOf<Pair<Double, Double>>()
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0.0) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = mutableListOf<Pair<Double, Double>>()
        for (p in pts.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0.0) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        val hull = lower + upper
        if (hull.size < 3) return null
        var area2 = 0.0
        for (i in hull.indices) {
            val j = (i + 1) % hull.size
            area2 += hull[i].first * hull[j].second - hull[j].first * hull[i].second
        }
        return abs(area2) * 0.5
    }
}
