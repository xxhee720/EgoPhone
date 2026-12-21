package kr.ac.postech.egophone

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** One finished flip check, as kept in the history. */
class Entry(
    val id: String,
    val wallMs: Long,
    val profile: String,      // "self" or "child"
    val site: String,         // e.g. "upper_chest_L"
    val condition: String,    // "usual", "unwell", or a test condition (IN, EX, NL, LD)
    val index: Double,
    val indexNaive: Double,
    val mismatch: Double,
    val source: String        // "app" or "import"
) {
    /** Only checks on usual days build the baseline. */
    val usual get() = condition == "usual"
}

/**
 * Personal baseline, the same rule as analysis/egophone/baseline.py:
 * a new value x is "different" when |x - mean| > 1.96 * sd * sqrt(1 + 1/n),
 * the 95 % range in which one more usual check is expected to fall.
 */
object Baseline {
    const val MIN_CHECKS = 3
    const val Z95 = 1.96
    /** Never trust a spread below the noise of a single check (from repeat recordings). */
    const val SD_FLOOR_DB = 0.2

    enum class State { BUILDING, USUAL, DIFFERENT }

    class Verdict(val state: State, val n: Int, val mean: Double, val sd: Double, val limit: Double,
                  val delta: Double, val mismatchUnusual: Boolean)

    private fun mean(v: List<Double>) = v.sum() / v.size
    private fun sd(v: List<Double>): Double {
        val m = mean(v)
        return sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
    }

    /** The checks that form the baseline for [x]: same person, same site, usual days, not x itself. */
    fun reference(history: List<Entry>, x: Entry): List<Entry> =
        history.filter { it.usual && it.profile == x.profile && it.site == x.site && it.id != x.id }

    fun judge(history: List<Entry>, x: Entry): Verdict {
        val ref = reference(history, x)
        val n = ref.size
        if (n < MIN_CHECKS) return Verdict(State.BUILDING, n, Double.NaN, Double.NaN, Double.NaN, Double.NaN, false)
        val m = mean(ref.map { it.index })
        val s = max(sd(ref.map { it.index }), SD_FLOOR_DB)
        val limit = Z95 * s * sqrt(1.0 + 1.0 / n)
        val delta = x.index - m
        // The mic mismatch should stay the same; if it jumps, the placement or the phone changed.
        val km = mean(ref.map { it.mismatch })
        val ks = max(sd(ref.map { it.mismatch }), SD_FLOOR_DB)
        val kOdd = abs(x.mismatch - km) > Z95 * ks * sqrt(1.0 + 1.0 / n)
        return Verdict(if (abs(delta) > limit) State.DIFFERENT else State.USUAL, n, m, s, limit, delta, kOdd)
    }
}

/** Reads the condition of a recording from the Participant code used in the v0.2 study. */
object Labels {
    class Label(val kind: String, val flipped: Boolean, val condition: String, val study: String, val rep: Int)

    private val repeat = Regex("[sS](\\d+)[-_]?([NFnf])(\\d*)")
    private val induced = Regex("(IN|EX|NL|LD)[-_]?(\\d*)", RegexOption.IGNORE_CASE)

    fun parse(participant: String): Label? {
        val p = participant.trim()
        repeat.matchEntire(p)?.let { m ->
            return Label("repeat", m.groupValues[2].uppercase() == "F", "usual", m.groupValues[1],
                m.groupValues[3].toIntOrNull() ?: 1)
        }
        induced.matchEntire(p)?.let { m ->
            return Label("induced", false, m.groupValues[1].uppercase(), "", m.groupValues[2].toIntOrNull() ?: 1)
        }
        return null
    }
}
