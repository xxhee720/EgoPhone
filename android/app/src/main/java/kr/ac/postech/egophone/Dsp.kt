package kr.ac.postech.egophone

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Signal processing used by the on-device analysis. No Android classes, so the same code
 * runs in a plain JVM test and is checked there against the Python pipeline
 * (analysis/egophone/flip.py). Keep the two in step when either changes.
 */
object Dsp {
    /** Frequency bands (Hz) of the transfer gains, same as features.BANDS in Python. */
    val BANDS = arrayOf(intArrayOf(100, 200), intArrayOf(200, 400), intArrayOf(400, 800),
        intArrayOf(800, 1600), intArrayOf(1600, 3200))
    val BAND_LABELS = BANDS.map { "${it[0]}-${it[1]}" }
    const val NFFT = 4096   // 48 kHz / 4096 = 11.7 Hz per bin: separates the voice harmonics

    /** In-place radix-2 FFT. The array length must be a power of two. */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {              // bit-reversal reordering
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {                  // butterflies, doubling the block length each pass
            val ang = -2.0 * PI / len
            val wRe = cos(ang); val wIm = sin(ang)
            var i = 0
            while (i < n) {
                var cRe = 1.0; var cIm = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k; val b = a + len / 2
                    val tRe = re[b] * cRe - im[b] * cIm
                    val tIm = re[b] * cIm + im[b] * cRe
                    re[b] = re[a] - tRe; im[b] = im[a] - tIm
                    re[a] += tRe; im[a] += tIm
                    val nRe = cRe * wRe - cIm * wIm
                    cIm = cRe * wIm + cIm * wRe; cRe = nRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Averaged power spectra of x and y and their cross spectrum (bins 0 .. nfft/2). */
    class Spectra(val pxx: DoubleArray, val pyy: DoubleArray, val pxyRe: DoubleArray, val pxyIm: DoubleArray)

    /**
     * Welch estimate over the stretches where [mask] is true: Hann window, 50 % overlap,
     * mean removed per frame. Each unbroken stretch is averaged on its own and weighted by
     * its length, as the Python code does. Returns null if no stretch is long enough.
     */
    fun welch(x: FloatArray, y: FloatArray, mask: BooleanArray, nfft: Int = NFFT): Spectra? {
        val nb = nfft / 2 + 1
        val win = DoubleArray(nfft) { 0.5 - 0.5 * cos(2.0 * PI * it / nfft) }
        val pxx = DoubleArray(nb); val pyy = DoubleArray(nb); val cRe = DoubleArray(nb); val cIm = DoubleArray(nb)
        val rxx = DoubleArray(nb); val ryy = DoubleArray(nb); val rRe = DoubleArray(nb); val rIm = DoubleArray(nb)
        val xr = DoubleArray(nfft); val xi = DoubleArray(nfft); val yr = DoubleArray(nfft); val yi = DoubleArray(nfft)
        val n = minOf(x.size, y.size, mask.size)
        var total = 0.0
        var a = 0
        while (a < n) {
            if (!mask[a]) { a++; continue }
            var b = a
            while (b < n && mask[b]) b++
            if (b - a >= nfft) {
                rxx.fill(0.0); ryy.fill(0.0); rRe.fill(0.0); rIm.fill(0.0)
                var frames = 0
                var s = a
                while (s + nfft <= b) {
                    var mx = 0.0; var my = 0.0
                    for (i in 0 until nfft) { mx += x[s + i]; my += y[s + i] }
                    mx /= nfft; my /= nfft
                    for (i in 0 until nfft) {
                        xr[i] = (x[s + i] - mx) * win[i]; xi[i] = 0.0
                        yr[i] = (y[s + i] - my) * win[i]; yi[i] = 0.0
                    }
                    fft(xr, xi); fft(yr, yi)
                    for (k in 0 until nb) {
                        rxx[k] += xr[k] * xr[k] + xi[k] * xi[k]
                        ryy[k] += yr[k] * yr[k] + yi[k] * yi[k]
                        rRe[k] += xr[k] * yr[k] + xi[k] * yi[k]      // conj(X) * Y
                        rIm[k] += xr[k] * yi[k] - xi[k] * yr[k]
                    }
                    frames++
                    s += nfft / 2
                }
                val w = (b - a).toDouble() / frames
                for (k in 0 until nb) { pxx[k] += rxx[k] * w; pyy[k] += ryy[k] * w; cRe[k] += rRe[k] * w; cIm[k] += rIm[k] * w }
                total += (b - a)
            }
            a = b
        }
        if (total == 0.0) return null
        for (k in 0 until nb) { pxx[k] /= total; pyy[k] /= total; cRe[k] /= total; cIm[k] /= total }
        return Spectra(pxx, pyy, cRe, cIm)
    }

    /** One second-order filter section (high-pass or low-pass, Butterworth Q), run forward once. */
    fun biquad(x: DoubleArray, highpass: Boolean, fc: Double, sr: Int): DoubleArray {
        val w = 2.0 * PI * fc / sr
        val alpha = sin(w) / (2.0 * 0.7071)
        val c = cos(w)
        val a0 = 1.0 + alpha
        val b0: Double; val b1: Double
        if (highpass) { b0 = (1 + c) / 2 / a0; b1 = -(1 + c) / a0 } else { b0 = (1 - c) / 2 / a0; b1 = (1 - c) / a0 }
        val b2 = b0
        val a1 = -2.0 * c / a0; val a2 = (1.0 - alpha) / a0
        val y = DoubleArray(x.size)
        var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
        for (i in x.indices) {
            val v = b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1; x1 = x[i]; y2 = y1; y1 = v
            y[i] = v
        }
        return y
    }

    /** Percentile with linear interpolation (same rule as numpy.percentile). */
    fun percentile(v: DoubleArray, p: Double): Double {
        val s = v.sortedArray()
        val pos = (s.size - 1) * p / 100.0
        val lo = floor(pos).toInt()
        val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    /**
     * Samples where the voice is present, found on the air mic. The signal is limited to
     * 80-1000 Hz, cut into 30 ms frames every 10 ms, and a frame counts as voiced when it is
     * within [dropDb] of the loud frames (90th percentile). This works for one long "ee",
     * which has no silent gaps to estimate a noise floor from.
     */
    fun activeMask(ref: FloatArray, sr: Int, dropDb: Double = 20.0): BooleanArray {
        val d = DoubleArray(ref.size) { ref[it].toDouble() }
        val y = biquad(biquad(d, true, 80.0, sr), false, 1000.0, sr)
        val win = (0.03 * sr).toInt(); val hop = (0.01 * sr).toInt()
        val mask = BooleanArray(ref.size)
        if (y.size < win) return mask
        val nFrames = 1 + (y.size - win) / hop
        val db = DoubleArray(nFrames)
        for (k in 0 until nFrames) {
            var s = 0.0
            val o = k * hop
            for (i in 0 until win) s += y[o + i] * y[o + i]
            db[k] = 20.0 * log10(sqrt(s / win + 1e-20))
        }
        val thr = percentile(db, 90.0) - dropDb
        val half = (0.005 * sr).toInt()
        for (k in 0 until nFrames) {
            if (db[k] > thr) {
                val c = k * hop + win / 2
                for (i in maxOf(0, c - half) until minOf(ref.size, c + half)) mask[i] = true
            }
        }
        return mask
    }
}
