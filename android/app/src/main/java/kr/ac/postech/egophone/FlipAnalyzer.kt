package kr.ac.postech.egophone

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** What one recording says: how much weaker each band is at the skin mic than at the air mic. */
class ClipResult(
    val gains: DoubleArray,      // dB per band, skin mic / air mic
    val coherence: DoubleArray,  // 0..1 per band: do the two mics hear the same voice?
    val voicedSec: Double,
    val clippedFraction: Double,
    val airLevelDb: Double       // loudness of the voice at the air mic (dBFS)
)

/** One flip check = a normal and a flipped recording combined. All values in dB. */
class FlipResult(
    val bodyPath: DoubleArray,   // Hb per band = (normal + flipped) / 2
    val mismatch: DoubleArray,   // k per band  = (normal - flipped) / 2
    val index: Double,           // egophony index from the body path (mic mismatch removed)
    val indexNaive: Double,      // same index from the normal recording alone
    val indexMismatch: Double    // the part of the naive index that was only mic mismatch
)

/** Reads the 16-bit PCM .wav files the app writes. Returns one float array per channel. */
object WavReader {
    class Wav(val sampleRate: Int, val channels: Array<FloatArray>)

    fun read(file: File): Wav {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(12); raf.readFully(head)
            var sr = 48000; var ch = 2
            val le = ByteArray(8)
            while (raf.filePointer + 8 <= raf.length()) {      // walk the chunks: "fmt " then "data"
                raf.readFully(le)
                val id = String(le, 0, 4, Charsets.US_ASCII)
                var size = ByteBuffer.wrap(le, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                if (id == "fmt ") {
                    val f = ByteArray(size.toInt()); raf.readFully(f)
                    val b = ByteBuffer.wrap(f).order(ByteOrder.LITTLE_ENDIAN)
                    b.short; ch = b.short.toInt(); sr = b.int
                } else if (id == "data") {
                    size = minOf(size, raf.length() - raf.filePointer)
                    val raw = ByteArray(size.toInt()); raf.readFully(raw)
                    val sb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                    val frames = sb.remaining() / ch
                    val out = Array(ch) { FloatArray(frames) }
                    for (i in 0 until frames) for (c in 0 until ch) out[c][i] = sb.get(i * ch + c) / 32768f
                    return Wav(sr, out)
                } else {
                    raf.seek(raf.filePointer + size + (size and 1L))
                }
            }
        }
        throw IllegalArgumentException("no audio data in ${file.name}")
    }
}

object FlipAnalyzer {
    const val TRIM_START_S = 1.0   // skip the start beep
    const val TRIM_END_S = 0.2

    /**
     * Band gains for one recording.
     * [bottomCh] is the channel of the phone's bottom mic (found once with Mic check).
     * In the normal orientation the bottom mic is on the skin; after the flip the top mic is.
     */
    fun analyseClip(ch: Array<FloatArray>, sr: Int, bottomCh: Int, flipped: Boolean,
                    trimStartS: Double = TRIM_START_S): ClipResult? {
        if (ch.size < 2) return null
        val n = ch[0].size
        var start = (trimStartS * sr).toInt()
        if (start >= n / 2) start = 0
        val end = n - (TRIM_END_S * sr).toInt()
        if (end - start < sr) return null
        val skinCh = if (flipped) 1 - bottomCh else bottomCh
        val skin = ch[skinCh].copyOfRange(start, end)
        val air = ch[1 - skinCh].copyOfRange(start, end)

        var clipped = 0
        for (c in 0..1) for (i in start until n) if (abs(ch[c][i]) > 0.98f) clipped++
        val mask = Dsp.activeMask(air, sr)
        var voiced = 0; var sumSq = 0.0
        for (i in mask.indices) if (mask[i]) { voiced++; sumSq += air[i] * air[i] }
        if (voiced < sr) return null                          // less than 1 s of voice
        val sp = Dsp.welch(air, skin, mask) ?: return null

        val gains = DoubleArray(Dsp.BANDS.size); val coh = DoubleArray(Dsp.BANDS.size)
        val binHz = sr.toDouble() / Dsp.NFFT
        for ((bi, band) in Dsp.BANDS.withIndex()) {
            var pSkin = 0.0; var pAir = 0.0; var cw = 0.0
            for (k in sp.pxx.indices) {
                val f = k * binHz
                if (f < band[0] || f >= band[1]) continue
                pAir += sp.pxx[k]; pSkin += sp.pyy[k]
                val c = (sp.pxyRe[k] * sp.pxyRe[k] + sp.pxyIm[k] * sp.pxyIm[k]) / ((sp.pxx[k] + 1e-20) * (sp.pyy[k] + 1e-20))
                cw += c * sp.pxx[k]                           // coherence weighted by voice energy
            }
            gains[bi] = 10.0 * log10(pSkin / (pAir + 1e-30) + 1e-30)
            coh[bi] = cw / (pAir + 1e-30)
        }
        return ClipResult(gains, coh, voiced.toDouble() / sr, clipped.toDouble() / (2.0 * (n - start)),
            20.0 * log10(sqrt(sumSq / voiced) + 1e-9))
    }

    fun analyseFile(wav: File, bottomCh: Int, flipped: Boolean): ClipResult? {
        val w = WavReader.read(wav)
        return analyseClip(w.channels, w.sampleRate, bottomCh, flipped)
    }

    /**
     * Egophony index: gain of the higher voice band minus gain of the lower band(s).
     * Adults: 400-800 Hz minus the mean of 100-200 and 200-400 Hz.
     * Children speak higher (first harmonic often above 200 Hz), so the 100-200 Hz band
     * holds no voice and is left out. The child setting has not been tested on children.
     */
    fun index(g: DoubleArray, child: Boolean): Double =
        if (child) g[2] - g[1] else g[2] - (g[0] + g[1]) / 2.0

    /** Normal gives Hb + k, flipped gives Hb - k: the mean is the body path, half the difference is k. */
    fun combine(normal: ClipResult, flipped: ClipResult, child: Boolean): FlipResult {
        val hb = DoubleArray(Dsp.BANDS.size) { (normal.gains[it] + flipped.gains[it]) / 2.0 }
        val k = DoubleArray(Dsp.BANDS.size) { (normal.gains[it] - flipped.gains[it]) / 2.0 }
        return FlipResult(hb, k, index(hb, child), index(normal.gains, child), index(k, child))
    }

    /** Reasons to repeat a recording; empty when it is usable. */
    enum class Issue { TOO_SHORT, TOO_QUIET, CLIPPED, MICS_DISAGREE }

    fun issues(c: ClipResult?, child: Boolean): List<Issue> {
        if (c == null) return listOf(Issue.TOO_SHORT)
        val out = ArrayList<Issue>()
        if (c.voicedSec < (if (child) 2.0 else 3.0)) out.add(Issue.TOO_SHORT)
        if (c.airLevelDb < -50.0) out.add(Issue.TOO_QUIET)
        if (c.clippedFraction > 0.001) out.add(Issue.CLIPPED)
        // the bands the index uses should be the same sound at both mics
        if (minOf(c.coherence[1], c.coherence[2]) < 0.3) out.add(Issue.MICS_DISAGREE)
        return out
    }
}
