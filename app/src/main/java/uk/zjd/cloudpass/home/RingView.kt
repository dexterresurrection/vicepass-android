package uk.zjd.cloudpass.home

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/**
 * Кольцо обратного отсчёта кода 2FA с секундами внутри. Рисуется само (invalidate) и не шлёт событий доступности
 * каждую секунду, как ProgressBar и TextView: экран со многими кодами не «дёргает» TalkBack и снимается uiautomator.
 */
class RingView(context: Context) : View(context) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val box = RectF()
    private var fraction = 1f
    private var text = ""

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun set(left: Int, period: Int, color: Int, trackColor: Int, textColor: Int, symbol: String? = null) {
        val f = if (period <= 0) 1f else left.toFloat() / period
        val t = symbol ?: left.toString()
        if (f == fraction && t == text && arc.color == color) return
        fraction = f; text = t
        arc.color = color; track.color = trackColor; label.color = textColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height).toFloat()
        val stroke = s * 0.11f
        track.strokeWidth = stroke; arc.strokeWidth = stroke
        val r = (s - stroke) / 2f
        val cx = width / 2f
        val cy = height / 2f
        box.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(box, 0f, 360f, false, track)
        canvas.drawArc(box, -90f, 360f * fraction, false, arc)
        label.textSize = s * 0.32f
        canvas.drawText(text, cx, cy - (label.descent() + label.ascent()) / 2f, label)
    }
}
