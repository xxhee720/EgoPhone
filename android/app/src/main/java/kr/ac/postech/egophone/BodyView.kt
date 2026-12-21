package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Picture of the upper body with the four places where the phone can be put.
 * The chosen place is the large teal dot; tapping another dot chooses it.
 *
 * [mirrored] = true draws the body as in a mirror (my left is on the left of the screen),
 * which is how a person checks themselves. False draws it as seen from the front
 * (the child's left is on the right of the screen), which is what a caregiver sees.
 */
class BodyView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    /** Index into Protocol.flipSites: 0 upper chest L, 1 upper chest R, 2 lower side L, 3 lower side R. */
    var selected = 0
        set(v) { field = v; invalidate() }
    var mirrored = true
        set(v) { field = v; invalidate() }
    var leftLabel = ""
    var rightLabel = ""
    var onSelect: ((Int) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val teal = 0xFF1E6F5C.toInt()
    private val skin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDCEBE6.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB4CFC6.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = teal; style = Paint.Style.STROKE; strokeWidth = 2.5f * d }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6B7785.toInt(); textAlign = Paint.Align.CENTER }
    private val path = Path()

    // figure geometry, set in onDraw and reused for touch
    private var cx = 0f
    private var top = 0f
    private var fh = 0f
    private var hw = 0f

    private fun px(x: Float) = cx + x * hw
    private fun py(y: Float) = top + y * fh

    /** Place of site [i] in figure units: x in -1..1 (negative = left of the screen), y in 0..1. */
    private fun siteX(i: Int): Float {
        val bodyLeft = i % 2 == 0                     // even index = the person's left side
        val onScreenLeft = if (mirrored) bodyLeft else !bodyLeft
        val x = if (i < 2) 0.36f else 0.50f           // upper chest: mid-collarbone line; lower side: at the flank
        return if (onScreenLeft) -x else x
    }

    private fun siteY(i: Int) = if (i < 2) 0.44f else 0.78f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fh = height - 16f * d
        top = 8f * d
        hw = fh * 0.36f
        cx = width / 2f

        // head and neck
        canvas.drawCircle(px(0f), py(0.11f), fh * 0.095f, skin)
        canvas.drawRect(px(-0.13f), py(0.17f), px(0.13f), py(0.27f), skin)
        // torso: shoulders, sides, cut off at the waist
        path.reset()
        path.moveTo(px(-0.14f), py(0.24f))
        path.cubicTo(px(-0.32f), py(0.27f), px(-0.66f), py(0.26f), px(-0.82f), py(0.34f))
        path.cubicTo(px(-0.94f), py(0.42f), px(-0.70f), py(0.52f), px(-0.62f), py(0.60f))
        path.cubicTo(px(-0.56f), py(0.75f), px(-0.54f), py(0.88f), px(-0.54f), py(1.0f))
        path.lineTo(px(0.54f), py(1.0f))
        path.cubicTo(px(0.54f), py(0.88f), px(0.56f), py(0.75f), px(0.62f), py(0.60f))
        path.cubicTo(px(0.70f), py(0.52f), px(0.94f), py(0.42f), px(0.82f), py(0.34f))
        path.cubicTo(px(0.66f), py(0.26f), px(0.32f), py(0.27f), px(0.14f), py(0.24f))
        path.close()
        canvas.drawPath(path, skin)
        // collarbones and breastbone, so "upper chest" reads as "just below the collarbone"
        canvas.drawLine(px(-0.10f), py(0.315f), px(-0.60f), py(0.335f), line)
        canvas.drawLine(px(0.10f), py(0.315f), px(0.60f), py(0.335f), line)
        canvas.drawLine(px(0f), py(0.34f), px(0f), py(0.66f), line)

        // which side is which
        text.textSize = 13f * sp
        val leftOnScreen = if (mirrored) leftLabel else rightLabel
        val rightOnScreen = if (mirrored) rightLabel else leftLabel
        canvas.drawText(leftOnScreen, px(-1.25f), py(0.36f), text)
        canvas.drawText(rightOnScreen, px(1.25f), py(0.36f), text)

        // the four places
        for (i in 0..3) {
            val x = px(siteX(i)); val y = py(siteY(i))
            if (i == selected) {
                fill.color = 0x331E6F5C; canvas.drawCircle(x, y, 22f * d, fill)
                fill.color = teal; canvas.drawCircle(x, y, 12f * d, fill)
            } else {
                fill.color = 0xFFFFFFFF.toInt(); canvas.drawCircle(x, y, 9f * d, fill)
                canvas.drawCircle(x, y, 9f * d, ring)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        if (event.action == MotionEvent.ACTION_DOWN) return true
        if (event.action != MotionEvent.ACTION_UP) return super.onTouchEvent(event)
        var best = -1
        var bestDist = 56f * d                        // generous touch target around each dot
        for (i in 0..3) {
            val dx = event.x - px(siteX(i)); val dy = event.y - py(siteY(i))
            val dist = Math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (dist < bestDist) { bestDist = dist; best = i }
        }
        if (best >= 0 && best != selected) {
            selected = best
            onSelect?.invoke(best)
        }
        performClick()
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
