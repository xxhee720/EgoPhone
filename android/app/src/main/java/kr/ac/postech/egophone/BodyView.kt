package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/**
 * Picture of the upper body with the places where the phone can be put.
 * The chosen place is the large teal dot; tapping another dot chooses it.
 *
 * Sites follow Protocol.flipSites:
 *   0 upper chest L, 1 upper chest R, 2 lower side L, 3 lower side R   (front)
 *   4 lower back L,  5 lower back R                                    (back, only with [showBack])
 *
 * [mirrored] = true draws the front as in a mirror (my left is on the left of the screen),
 * which is how a person checks themselves. False draws it as seen from the front
 * (the child's left is on the right of the screen), which is what a caregiver sees.
 * The back is always drawn as seen from behind: the person's left is on the left.
 * [showBack] adds the back view. Only a second person can reach the back, so it is
 * used in the caregiver (child) mode.
 */
class BodyView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    var selected = 0
        set(v) { field = v; invalidate() }
    var mirrored = true
        set(v) { field = v; invalidate() }
    var showBack = false
        set(v) { field = v; invalidate() }
    var leftLabel = ""
    var rightLabel = ""
    var frontLabel = ""
    var backLabel = ""
    var onSelect: ((Int) -> Unit)? = null

    val siteCount get() = if (showBack) 6 else 4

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

    // figure geometry, set by layoutFigures() and reused for touch
    private val cx = FloatArray(2)      // centre of the front figure and of the back figure
    private var top = 0f
    private var fh = 0f
    private var hw = 0f

    private fun layoutFigures() {
        top = 8f * d
        if (showBack) {
            // two figures side by side: as tall as fits, but narrow enough for half the width each
            hw = minOf((height - 44f * d) * 0.36f, (width / 4f - 8f * d) / 0.94f)
            fh = hw / 0.36f
            cx[0] = width * 0.25f; cx[1] = width * 0.75f
        } else {
            // as tall as fits, but leave room at both sides for the "Left" / "Right" labels
            hw = minOf((height - 16f * d) * 0.36f, (width / 2f - 26f * d) / 1.25f)
            fh = hw / 0.36f
            cx[0] = width / 2f; cx[1] = width / 2f
        }
    }

    private fun figureOf(i: Int) = if (i >= 4) 1 else 0
    private fun px(fig: Int, x: Float) = cx[fig] + x * hw
    private fun py(y: Float) = top + y * fh

    /** Place of site [i] in figure units: x in -1..1 (negative = left of the screen), y in 0..1. */
    private fun siteX(i: Int): Float {
        val bodyLeft = i % 2 == 0                     // even index = the person's left side
        if (i >= 4) return if (bodyLeft) -0.30f else 0.30f          // seen from behind
        val onScreenLeft = if (mirrored) bodyLeft else !bodyLeft
        val x = if (i < 2) 0.36f else 0.50f           // upper chest: mid-collarbone line; lower side: at the flank
        return if (onScreenLeft) -x else x
    }

    private fun siteY(i: Int) = if (i < 2) 0.44f else if (i < 4) 0.78f else 0.74f

    private fun drawFigure(canvas: Canvas, fig: Int, back: Boolean) {
        canvas.drawCircle(px(fig, 0f), py(0.11f), fh * 0.095f, skin)
        canvas.drawRect(px(fig, -0.13f), py(0.17f), px(fig, 0.13f), py(0.27f), skin)
        path.reset()
        path.moveTo(px(fig, -0.14f), py(0.24f))
        path.cubicTo(px(fig, -0.32f), py(0.27f), px(fig, -0.66f), py(0.26f), px(fig, -0.82f), py(0.34f))
        path.cubicTo(px(fig, -0.94f), py(0.42f), px(fig, -0.70f), py(0.52f), px(fig, -0.62f), py(0.60f))
        path.cubicTo(px(fig, -0.56f), py(0.75f), px(fig, -0.54f), py(0.88f), px(fig, -0.54f), py(1.0f))
        path.lineTo(px(fig, 0.54f), py(1.0f))
        path.cubicTo(px(fig, 0.54f), py(0.88f), px(fig, 0.56f), py(0.75f), px(fig, 0.62f), py(0.60f))
        path.cubicTo(px(fig, 0.70f), py(0.52f), px(fig, 0.94f), py(0.42f), px(fig, 0.82f), py(0.34f))
        path.cubicTo(px(fig, 0.66f), py(0.26f), px(fig, 0.32f), py(0.27f), px(fig, 0.14f), py(0.24f))
        path.close()
        canvas.drawPath(path, skin)
        if (back) {
            canvas.drawLine(px(fig, 0f), py(0.30f), px(fig, 0f), py(0.92f), line)          // spine
        } else {
            // collarbones and breastbone, so "upper chest" reads as "just below the collarbone"
            canvas.drawLine(px(fig, -0.10f), py(0.315f), px(fig, -0.60f), py(0.335f), line)
            canvas.drawLine(px(fig, 0.10f), py(0.315f), px(fig, 0.60f), py(0.335f), line)
            canvas.drawLine(px(fig, 0f), py(0.34f), px(fig, 0f), py(0.66f), line)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        layoutFigures()
        drawFigure(canvas, 0, false)
        val frontLeft = if (mirrored) leftLabel else rightLabel       // which side of the body is on the screen's left
        val frontRight = if (mirrored) rightLabel else leftLabel
        if (showBack) {
            drawFigure(canvas, 1, true)
            // little room between two figures: one letter per side, and a name under each figure
            text.textSize = 12f * sp
            canvas.drawText(frontLeft.take(1), px(0, -0.88f), py(0.22f), text)
            canvas.drawText(frontRight.take(1), px(0, 0.88f), py(0.22f), text)
            canvas.drawText(leftLabel.take(1), px(1, -0.88f), py(0.22f), text)
            canvas.drawText(rightLabel.take(1), px(1, 0.88f), py(0.22f), text)
            text.textSize = 13f * sp
            canvas.drawText(frontLabel, cx[0], top + fh + 20f * d, text)
            canvas.drawText(backLabel, cx[1], top + fh + 20f * d, text)
        } else {
            text.textSize = 13f * sp
            canvas.drawText(frontLeft, px(0, -1.25f), py(0.36f), text)
            canvas.drawText(frontRight, px(0, 1.25f), py(0.36f), text)
        }
        val k = if (showBack) 0.82f else 1f                             // slightly smaller dots on the smaller figures
        for (i in 0 until siteCount) {
            val x = px(figureOf(i), siteX(i)); val y = py(siteY(i))
            if (i == selected) {
                fill.color = 0x331E6F5C; canvas.drawCircle(x, y, 22f * d * k, fill)
                fill.color = teal; canvas.drawCircle(x, y, 12f * d * k, fill)
            } else {
                fill.color = 0xFFFFFFFF.toInt(); canvas.drawCircle(x, y, 9f * d * k, fill)
                canvas.drawCircle(x, y, 9f * d * k, ring)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        if (event.action == MotionEvent.ACTION_DOWN) return true
        if (event.action != MotionEvent.ACTION_UP) return super.onTouchEvent(event)
        layoutFigures()
        var best = -1
        var bestDist = (if (showBack) 40f else 56f) * d      // touch target around each dot
        for (i in 0 until siteCount) {
            val dx = event.x - px(figureOf(i), siteX(i)); val dy = event.y - py(siteY(i))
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
