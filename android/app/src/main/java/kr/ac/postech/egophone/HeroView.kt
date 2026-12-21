package kr.ac.postech.egophone

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * Picture for the first screen: a person saying "ee" with the phone on the chest.
 * It shows the idea of the app in one look: the voice (arcs at the mouth), the lungs it
 * passes through, and the phone with one mic on the skin (teal) and one in the air (coral).
 * Drawn with shapes, so it stays sharp at any size.
 */
class HeroView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val rect = RectF()

    private var cx = 0f
    private var top = 0f
    private var fh = 0f
    private var hw = 0f
    private fun px(x: Float) = cx + x * hw
    private fun py(y: Float) = top + y * fh

    /** One lung; [s] = -1 for the left of the picture, +1 for the right. */
    private fun lung(canvas: Canvas, s: Float) {
        path.reset()
        path.moveTo(px(s * 0.07f), py(0.44f))
        path.cubicTo(px(s * 0.20f), py(0.38f), px(s * 0.44f), py(0.50f), px(s * 0.47f), py(0.72f))
        path.cubicTo(px(s * 0.48f), py(0.86f), px(s * 0.44f), py(0.93f), px(s * 0.36f), py(0.93f))
        path.cubicTo(px(s * 0.24f), py(0.93f), px(s * 0.10f), py(0.88f), px(s * 0.08f), py(0.80f))
        path.cubicTo(px(s * 0.07f), py(0.70f), px(s * 0.06f), py(0.55f), px(s * 0.07f), py(0.44f))
        path.close()
        canvas.drawPath(path, fill)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        fh = minOf(height - 8f * d, width * 0.95f)     // do not outgrow a narrow screen
        top = (height - fh) / 2f + 4f * d
        hw = fh * 0.36f
        cx = width / 2f

        // soft background circles
        fill.color = 0xFFE6EEE9.toInt(); canvas.drawCircle(cx, py(0.56f), fh * 0.60f, fill)
        fill.color = 0xFFD9E8E1.toInt(); canvas.drawCircle(cx, py(0.56f), fh * 0.47f, fill)

        // head, neck and upper body
        fill.color = 0xFF8FD9C6.toInt()
        canvas.drawCircle(px(0f), py(0.11f), fh * 0.095f, fill)
        canvas.drawRect(px(-0.13f), py(0.17f), px(0.13f), py(0.27f), fill)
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
        canvas.drawPath(path, fill)

        // windpipe and lungs
        fill.color = 0xFF1E6F5C.toInt()
        rect.set(px(-0.035f), py(0.29f), px(0.035f), py(0.47f))
        canvas.drawRoundRect(rect, 4f * d, 4f * d, fill)
        lung(canvas, -1f); lung(canvas, 1f)

        // the voice: three arcs beside the mouth
        stroke.color = 0xFF1E6F5C.toInt(); stroke.strokeWidth = 3f * d
        for (r in floatArrayOf(0.16f, 0.26f, 0.36f)) {
            rect.set(px(-0.20f) - r * hw, py(0.135f) - r * hw, px(-0.20f) + r * hw, py(0.135f) + r * hw)
            canvas.drawArc(rect, 145f, 70f, false, stroke)
        }

        // the phone, bottom edge on the upper chest, top edge in the air
        val len = 0.78f * hw; val wid = 0.34f * hw
        canvas.save()
        canvas.translate(px(0.30f), py(0.47f))
        canvas.rotate(38f)
        fill.color = 0xFF1F2933.toInt()
        rect.set(-wid / 2, -len, wid / 2, 0f)
        canvas.drawRoundRect(rect, 7f * d, 7f * d, fill)
        fill.color = 0xFF34424E.toInt()
        rect.set(-wid / 2 + 3f * d, -len + 8f * d, wid / 2 - 3f * d, -8f * d)
        canvas.drawRoundRect(rect, 4f * d, 4f * d, fill)
        fill.color = 0x551E6F5C; canvas.drawCircle(0f, 0f, 11f * d, fill)
        fill.color = 0xFF6CD6BD.toInt(); canvas.drawCircle(0f, 0f, 5.5f * d, fill)       // mic on the skin
        fill.color = 0x55FC5230; canvas.drawCircle(0f, -len, 11f * d, fill)
        fill.color = 0xFFFC5230.toInt(); canvas.drawCircle(0f, -len, 5.5f * d, fill)     // mic in the air
        canvas.restore()
    }
}
