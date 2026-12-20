package de.couchbrowser.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

/**
 * Zeichnet den virtuellen Zeiger, der mit dem Steuerkreuz der Fernbedienung bewegt wird.
 * Der Mittelpunkt der View ist der Klickpunkt.
 */
class CursorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val density = resources.displayMetrics.density

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(70, 0, 0, 0)
    }

    private val darkRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f * density
        color = Color.argb(235, 10, 14, 20)
    }

    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }

    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 179, 0)
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val unit = (width.coerceAtMost(height) / 2f) / 30f

        canvas.drawCircle(cx + unit, cy + 1.6f * unit, 14.5f * unit, shadowPaint)
        canvas.drawCircle(cx, cy, 13.5f * unit, darkRingPaint)
        canvas.drawCircle(cx, cy, 11.4f * unit, whitePaint)
        canvas.drawCircle(cx, cy, 5.6f * unit, accentPaint)
    }

    fun pulse() {
        animate().cancel()
        scaleX = 0.72f
        scaleY = 0.72f
        animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
    }
}
