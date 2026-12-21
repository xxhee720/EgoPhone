package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Small chart of the checks at one site: the shaded band is the usual range
 * (baseline mean ± limit), each dot is one check, the latest one is drawn larger.
 */
class TrendView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private var entries: List<Entry> = emptyList()
    private var mean = Double.NaN
    private var limit = Double.NaN
    private var highlightId: String? = null
    var emptyText: String = ""

    private val d = resources.displayMetrics.density
    private val teal = 0xFF1E6F5C.toInt()
    private val coral = 0xFFFC5230.toInt()
    private val muted = 0xFF6B7785.toInt()
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x2E6CD6BD }
    private val meanLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = teal; strokeWidth = 1.5f * d; style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(6f * d, 5f * d), 0f)
    }
    private val link = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCBD3DA.toInt(); strokeWidth = 1.5f * d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = muted; textSize = 12f * resources.displayMetrics.scaledDensity }

    /** [mean] and [limit] may be NaN while the baseline is still being built. */
    fun show(entries: List<Entry>, mean: Double, limit: Double, highlightId: String?) {
        this.entries = entries.takeLast(14)
        this.mean = mean; this.limit = limit; this.highlightId = highlightId
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        if (entries.isEmpty()) {
            label.textAlign = Paint.Align.CENTER
            canvas.drawText(emptyText, w / 2, h / 2, label)
            return
        }
        val left = 44f * d; val right = w - 12f * d; val top = 12f * d; val bottom = h - 24f * d
        var lo = entries.minOf { it.index }; var hi = entries.maxOf { it.index }
        if (!mean.isNaN() && !limit.isNaN()) { lo = minOf(lo, mean - limit); hi = maxOf(hi, mean + limit) }
        val pad = maxOf(0.5, (hi - lo) * 0.15)
        lo -= pad; hi += pad
        fun y(v: Double) = (bottom - (v - lo) / (hi - lo) * (bottom - top)).toFloat()
        fun x(i: Int) = if (entries.size == 1) (left + right) / 2 else left + (right - left) * i / (entries.size - 1)

        if (!mean.isNaN() && !limit.isNaN()) {
            canvas.drawRect(left, y(mean + limit), right, y(mean - limit), band)
            canvas.drawLine(left, y(mean), right, y(mean), meanLine)
        }
        label.textAlign = Paint.Align.RIGHT
        canvas.drawText(String.format(Locale.US, "%+.1f", hi), left - 8f * d, top + 4f * d, label)
        canvas.drawText(String.format(Locale.US, "%+.1f", lo), left - 8f * d, bottom + 4f * d, label)
        canvas.drawText("dB", left - 8f * d, (top + bottom) / 2 + 4f * d, label)

        for (i in 1 until entries.size) canvas.drawLine(x(i - 1), y(entries[i - 1].index), x(i), y(entries[i].index), link)
        for ((i, e) in entries.withIndex()) {
            val outside = !mean.isNaN() && !limit.isNaN() && Math.abs(e.index - mean) > limit
            dot.color = if (outside) coral else if (e.usual) teal else muted
            val big = e.id == highlightId
            val r = (if (big) 8f else 5f) * d
            if (big) canvas.drawCircle(x(i), y(e.index), r + 3f * d, ring)
            canvas.drawCircle(x(i), y(e.index), r, dot)
        }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.getDefault())
        label.textAlign = Paint.Align.LEFT
        canvas.drawText(fmt.format(Date(entries.first().wallMs)), left, h - 6f * d, label)
        if (entries.size > 1) {
            label.textAlign = Paint.Align.RIGHT
            canvas.drawText(fmt.format(Date(entries.last().wallMs)), right, h - 6f * d, label)
        }
    }
}
