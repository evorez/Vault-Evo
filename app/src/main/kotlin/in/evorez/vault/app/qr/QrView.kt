package `in`.evorez.vault.app.qr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import `in`.evorez.vault.core.qr.QrCode

/**
 * Draws a QR matrix as a crisp, integer-scaled bitmap.
 *
 * The grid is rendered at the largest integer module size that fits the view
 * with a four-module quiet zone, which keeps every module square and avoids
 * the blur a fractional scale would introduce.
 */
class QrView(context: Context) : View(context) {

    private var matrix: QrCode.Matrix? = null
    private var dark = Color.BLACK
    private var light = Color.WHITE

    private val paint = Paint().apply { isAntiAlias = false }

    fun setMatrix(m: QrCode.Matrix?, darkColor: Int = Color.BLACK, lightColor: Int = Color.WHITE) {
        matrix = m
        dark = darkColor
        light = lightColor
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val size = if (h > 0 && w > 0) minOf(w, h) else maxOf(w, h)
        setMeasuredDimension(size, size)
    }

    override fun onDraw(canvas: Canvas) {
        val m = matrix
        val w = width
        val h = height
        paint.color = light
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        if (m == null) return
        val totalModules = m.size + QUIET * 2
        val module = maxOf(1, minOf(w, h) / totalModules)
        val drawn = module * totalModules
        val offsetX = (w - drawn) / 2 + QUIET * module
        val offsetY = (h - drawn) / 2 + QUIET * module
        paint.color = dark
        for (y in 0 until m.size) {
            for (x in 0 until m.size) {
                if (!m[x, y]) continue
                val left = (offsetX + x * module).toFloat()
                val top = (offsetY + y * module).toFloat()
                canvas.drawRect(left, top, left + module, top + module, paint)
            }
        }
    }

    companion object {
        const val QUIET = 4
    }
}
