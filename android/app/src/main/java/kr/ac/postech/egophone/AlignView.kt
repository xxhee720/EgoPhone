package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Target and dot, like a bubble level. The centre means: the phone now points exactly
 * the opposite way to the first recording, so only its direction was flipped.
 * [ex], [ey] are the pointing error in units of [fullScaleDeg]; [tolerance] is the radius
 * of the inner ring in the same units.
 */
class AlignView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var tolerance = 0.4f
    private var ex = 0f
    private var ey = 0f
    private var aligned = false
    private var active = false

    private val d = resources.displayMetrics.density
    private val teal = 0xFF1E6F5C.toInt()
    private val coral = 0xFFFC5230.toInt()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; color = 0xFFCBD3DA.toInt() }
    private val target = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; color = teal }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    /** [active] = false hides the dot (no reference yet, or the phone is not turned over at all). */
    fun set(ex: Float, ey: Float, aligned: Boolean, active: Boolean) {
        this.ex = ex; this.ey = ey; this.aligned = aligned; this.active = active
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) / 2f - 14f * d
        canvas.drawCircle(cx, cy, r, ring)
        canvas.drawLine(cx - r, cy, cx + r, cy, ring)
        canvas.drawLine(cx, cy - r, cx, cy + r, ring)
        if (aligned) { fill.color = 0x331E6F5C; canvas.drawCircle(cx, cy, r * tolerance, fill) }
        canvas.drawCircle(cx, cy, r * tolerance, target)
        if (!active) return
        // keep the dot inside the outer ring
        var x = ex; var y = ey
        val m = Math.hypot(x.toDouble(), y.toDouble()).toFloat()
        if (m > 1f) { x /= m; y /= m }
        fill.color = if (aligned) teal else coral
        canvas.drawCircle(cx + x * r, cy - y * r, 11f * d, fill)
    }
}
