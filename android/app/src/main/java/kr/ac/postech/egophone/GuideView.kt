package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Picture of how to hold the phone: the chest at the bottom of the view and the phone
 * standing on it, with the bottom edge (normal) or the top edge (flipped) touching.
 * The mic on the skin is drawn in teal, the mic in the air in coral.
 */
class GuideView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var flipped = false
        set(v) { field = v; invalidate() }
    /** Draw the "turn it over" arrow next to the phone. */
    var showTurn = false
        set(v) { field = v; invalidate() }
    var chestLabel = ""
    var skinLabel = ""
    var airLabel = ""
    var bottomLabel = ""
    var topLabel = ""

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val teal = 0xFF1E6F5C.toInt()
    private val coral = 0xFFFC5230.toInt()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2

        // chest
        val chestTop = h - 46f * d
        fill.color = 0xFFDCEBE6.toInt()
        rect.set(8f * d, chestTop, w - 8f * d, h + 30f * d)
        canvas.drawRoundRect(rect, 28f * d, 28f * d, fill)
        text.color = teal; text.textSize = 14f * sp; text.textAlign = Paint.Align.LEFT; text.isFakeBoldText = true
        canvas.drawText(chestLabel, 24f * d, chestTop + 28f * d, text)

        // phone body, standing on the chest
        val ph = chestTop - 14f * d
        val pw = ph * 0.48f
        val top = chestTop - ph
        canvas.save()
        if (flipped) canvas.rotate(180f, cx, top + ph / 2)      // upside down: the top edge is on the chest
        fill.color = 0xFF1F2933.toInt()
        rect.set(cx - pw / 2, top, cx + pw / 2, chestTop)
        canvas.drawRoundRect(rect, 16f * d, 16f * d, fill)
        fill.color = 0xFF34424E.toInt()
        rect.set(cx - pw / 2 + 5f * d, top + 16f * d, cx + pw / 2 - 5f * d, chestTop - 16f * d)
        canvas.drawRoundRect(rect, 8f * d, 8f * d, fill)
        fill.color = 0xFF8A97A3.toInt()
        rect.set(cx - 12f * d, top + 6f * d, cx + 12f * d, top + 10f * d)      // earpiece at the top end
        canvas.drawRoundRect(rect, 2f * d, 2f * d, fill)
        rect.set(cx - 7f * d, chestTop - 9f * d, cx + 7f * d, chestTop - 5f * d) // charging port at the bottom end
        canvas.drawRoundRect(rect, 2f * d, 2f * d, fill)
        canvas.restore()

        // which end touches the chest
        text.color = 0xFFFFFFFF.toInt(); text.textSize = 13f * sp; text.textAlign = Paint.Align.CENTER
        canvas.drawText(if (flipped) topLabel else bottomLabel, cx, chestTop - 26f * d, text)
        text.color = 0xFF9AA7B2.toInt(); text.isFakeBoldText = false
        canvas.drawText(if (flipped) bottomLabel else topLabel, cx, top + 36f * d, text)

        // microphones
        val skinY = chestTop - 2f * d; val airY = top + 2f * d
        fill.color = 0x331E6F5C; canvas.drawCircle(cx, skinY, 15f * d, fill)
        fill.color = teal; canvas.drawCircle(cx, skinY, 7f * d, fill)
        fill.color = 0x33FC5230; canvas.drawCircle(cx, airY, 15f * d, fill)
        fill.color = coral; canvas.drawCircle(cx, airY, 7f * d, fill)
        text.textAlign = Paint.Align.LEFT; text.textSize = 13f * sp
        text.color = teal; canvas.drawText(skinLabel, cx + pw / 2 + 12f * d, skinY - 8f * d, text)
        text.color = coral; canvas.drawText(airLabel, cx + pw / 2 + 12f * d, airY + 14f * d, text)

        // "turn it over" arrow on the left of the phone
        if (showTurn) {
            stroke.color = teal
            val r = ph * 0.30f
            val ax = cx - pw / 2 - 22f * d - r; val ay = top + ph / 2
            rect.set(ax - r, ay - r, ax + r, ay + r)
            canvas.drawArc(rect, 70f, 220f, false, stroke)
            val tipX = ax + r * Math.cos(Math.toRadians(290.0)).toFloat()
            val tipY = ay + r * Math.sin(Math.toRadians(290.0)).toFloat()
            val p = Path()
            p.moveTo(tipX - 11f * d, tipY - 5f * d); p.lineTo(tipX, tipY); p.lineTo(tipX - 4f * d, tipY + 11f * d)
            canvas.drawPath(p, stroke)
        }
    }
}
