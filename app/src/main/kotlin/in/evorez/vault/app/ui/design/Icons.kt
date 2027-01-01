package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import `in`.evorez.vault.app.ui.Ui

/** The NIMBUS icon set: one consistent 24-unit stroke grid, drawn in code. */
enum class Icon {
    HOME, VAULT, NOTE, SHIELD, GEAR,
    LOCK, UNLOCK, PLUS, SEARCH, STAR, STAR_FILLED,
    CHEVRON_RIGHT, CHEVRON_LEFT, DOTS, COPY, CHECK, CLOSE,
    KEY, GLOBE, USER, FILE, TERMINAL, QR, REFRESH, WARNING, CLOCK,
    SPARKLE, EYE, EYE_OFF, TRASH, EXPORT, BACKUP, AUTHENTICATOR, GENERATOR, WAND
}

/**
 * A vector icon painted directly with [Canvas] paths.
 *
 * Drawing the icons in code keeps the APK free of bitmap assets, guarantees a
 * single stroke weight at every density and lets the tint follow the NIMBUS
 * accent live.  Icons are laid out on a 24×24 grid and scaled to the view.
 */
class IconView(context: Context) : View(context) {

    var icon: Icon = Icon.HOME
        set(value) { field = value; invalidate() }

    var tint: Int = Ui.Colors.textPrimary
        set(value) { field = value; invalidate() }

    /** Stroke weight in dp; 1.8 reads as "medium" at 22dp. */
    var weightDp: Float = 1.8f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        if (size <= 0f) return
        val s = size / 24f
        val dx = (width - size) / 2f
        val dy = (height - size) / 2f
        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(s, s)

        paint.color = tint
        paint.strokeWidth = (weightDp * 24f / (size / context.resources.displayMetrics.density)).coerceIn(1.2f, 2.6f)
        fillPaint.color = tint
        path.reset()

        when (icon) {
            Icon.HOME -> {
                path.moveTo(3.5f, 11.5f); path.lineTo(12f, 4f); path.lineTo(20.5f, 11.5f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(5.8f, 10f); path.lineTo(5.8f, 19.5f); path.lineTo(18.2f, 19.5f); path.lineTo(18.2f, 10f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(10f, 19.5f); path.lineTo(10f, 14f); path.lineTo(14f, 14f); path.lineTo(14f, 19.5f)
                canvas.drawPath(path, paint)
            }
            Icon.VAULT -> {
                rect.set(3.2f, 4.5f, 20.8f, 19.5f); canvas.drawRoundRect(rect, 4.2f, 4.2f, paint)
                path.reset(); path.addCircle(12f, 12f, 3.1f, Path.Direction.CW); canvas.drawPath(path, paint)
                canvas.drawLine(12f, 9.2f, 12f, 12f, paint)
                canvas.drawLine(15.2f, 12f, 17.4f, 12f, paint)
            }
            Icon.NOTE -> {
                rect.set(5f, 3.2f, 19f, 20.8f); canvas.drawRoundRect(rect, 3.2f, 3.2f, paint)
                canvas.drawLine(8.4f, 8.6f, 15.6f, 8.6f, paint)
                canvas.drawLine(8.4f, 12.4f, 15.6f, 12.4f, paint)
                canvas.drawLine(8.4f, 16.2f, 12.8f, 16.2f, paint)
            }
            Icon.SHIELD -> {
                path.moveTo(12f, 3.2f); path.lineTo(19.6f, 6.2f); path.lineTo(19.6f, 12.4f)
                path.cubicTo(19.6f, 16.4f, 16.4f, 19.4f, 12f, 20.8f)
                path.cubicTo(7.6f, 19.4f, 4.4f, 16.4f, 4.4f, 12.4f)
                path.lineTo(4.4f, 6.2f); path.close(); canvas.drawPath(path, paint)
                path.reset(); path.moveTo(8.6f, 12.2f); path.lineTo(11.2f, 14.8f); path.lineTo(15.6f, 9.8f)
                canvas.drawPath(path, paint)
            }
            Icon.GEAR -> {
                path.addCircle(12f, 12f, 3.3f, Path.Direction.CW); canvas.drawPath(path, paint)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    val cx = 12f + (Math.cos(a) * 6.6f).toFloat()
                    val cy = 12f + (Math.sin(a) * 6.6f).toFloat()
                    val ix = 12f + (Math.cos(a) * 5.2f).toFloat()
                    val iy = 12f + (Math.sin(a) * 5.2f).toFloat()
                    canvas.drawLine(ix, iy, cx, cy, paint)
                }
            }
            Icon.LOCK -> {
                rect.set(4.6f, 10.6f, 19.4f, 20.4f); canvas.drawRoundRect(rect, 3.6f, 3.6f, paint)
                path.reset(); path.moveTo(8f, 10.6f); path.lineTo(8f, 8.2f)
                path.cubicTo(8f, 5.6f, 9.8f, 4f, 12f, 4f)
                path.cubicTo(14.2f, 4f, 16f, 5.6f, 16f, 8.2f)
                path.lineTo(16f, 10.6f); canvas.drawPath(path, paint)
                canvas.drawCircle(12f, 15.5f, 1.15f, fillPaint)
            }
            Icon.UNLOCK -> {
                rect.set(4.6f, 10.6f, 19.4f, 20.4f); canvas.drawRoundRect(rect, 3.6f, 3.6f, paint)
                path.reset(); path.moveTo(8f, 10.6f); path.lineTo(8f, 8.2f)
                path.cubicTo(8f, 5.6f, 9.8f, 4f, 12f, 4f)
                path.cubicTo(14.2f, 4f, 16f, 5.6f, 16f, 8.2f)
                canvas.drawPath(path, paint)
                canvas.drawCircle(12f, 15.5f, 1.15f, fillPaint)
            }
            Icon.PLUS -> {
                canvas.drawLine(12f, 5.2f, 12f, 18.8f, paint)
                canvas.drawLine(5.2f, 12f, 18.8f, 12f, paint)
            }
            Icon.SEARCH -> {
                canvas.drawCircle(10.6f, 10.6f, 5.8f, paint)
                canvas.drawLine(15f, 15f, 19.6f, 19.6f, paint)
            }
            Icon.STAR -> {
                star(path, 12f, 12.6f, 8.2f, 3.7f)
                canvas.drawPath(path, paint)
            }
            Icon.STAR_FILLED -> {
                star(path, 12f, 12.6f, 8.2f, 3.7f)
                canvas.drawPath(path, fillPaint)
            }
            Icon.CHEVRON_RIGHT -> {
                path.moveTo(9.4f, 5.4f); path.lineTo(16f, 12f); path.lineTo(9.4f, 18.6f)
                canvas.drawPath(path, paint)
            }
            Icon.CHEVRON_LEFT -> {
                path.moveTo(14.6f, 5.4f); path.lineTo(8f, 12f); path.lineTo(14.6f, 18.6f)
                canvas.drawPath(path, paint)
            }
            Icon.DOTS -> {
                canvas.drawCircle(6f, 12f, 1.5f, fillPaint)
                canvas.drawCircle(12f, 12f, 1.5f, fillPaint)
                canvas.drawCircle(18f, 12f, 1.5f, fillPaint)
            }
            Icon.COPY -> {
                rect.set(8.6f, 8.6f, 19.4f, 19.4f); canvas.drawRoundRect(rect, 3.2f, 3.2f, paint)
                path.reset(); path.moveTo(15.4f, 8.6f); path.lineTo(15.4f, 6.6f)
                path.cubicTo(15.4f, 5.3f, 14.4f, 4.4f, 13.2f, 4.4f)
                path.lineTo(7.2f, 4.4f); path.cubicTo(6f, 4.4f, 5f, 5.3f, 5f, 6.6f)
                path.lineTo(5f, 13.8f); path.cubicTo(5f, 15f, 6f, 16f, 7.2f, 16f)
                path.lineTo(8.6f, 16f); canvas.drawPath(path, paint)
            }
            Icon.CHECK -> {
                path.moveTo(5.4f, 12.4f); path.lineTo(10f, 17f); path.lineTo(18.8f, 7.4f)
                canvas.drawPath(path, paint)
            }
            Icon.CLOSE -> {
                canvas.drawLine(6f, 6f, 18f, 18f, paint)
                canvas.drawLine(18f, 6f, 6f, 18f, paint)
            }
            Icon.KEY -> {
                canvas.drawCircle(8.4f, 15.6f, 3.6f, paint)
                path.moveTo(10.9f, 13.1f); path.lineTo(19.6f, 4.4f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(15.4f, 5.4f); path.lineTo(18.6f, 8.6f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(17.2f, 6.8f); path.lineTo(19.6f, 9.2f)
                canvas.drawPath(path, paint)
            }
            Icon.GLOBE -> {
                canvas.drawCircle(12f, 12f, 8.2f, paint)
                path.reset(); path.addOval(RectF(7.4f, 4f, 16.6f, 20f), Path.Direction.CW)
                canvas.drawPath(path, paint)
                canvas.drawLine(3.8f, 12f, 20.2f, 12f, paint)
            }
            Icon.USER -> {
                canvas.drawCircle(12f, 8.6f, 3.8f, paint)
                path.reset(); path.moveTo(4.8f, 20f)
                path.cubicTo(5.6f, 15.9f, 8.4f, 14.2f, 12f, 14.2f)
                path.cubicTo(15.6f, 14.2f, 18.4f, 15.9f, 19.2f, 20f)
                canvas.drawPath(path, paint)
            }
            Icon.FILE -> {
                path.moveTo(6f, 3.4f); path.lineTo(14f, 3.4f); path.lineTo(18.8f, 8.4f)
                path.lineTo(18.8f, 20.6f); path.lineTo(6f, 20.6f); path.close()
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(14f, 3.4f); path.lineTo(14f, 8.4f); path.lineTo(18.8f, 8.4f)
                canvas.drawPath(path, paint)
            }
            Icon.TERMINAL -> {
                rect.set(3.6f, 5f, 20.4f, 19f); canvas.drawRoundRect(rect, 3.4f, 3.4f, paint)
                path.moveTo(7.4f, 9.6f); path.lineTo(10.6f, 12f); path.lineTo(7.4f, 14.4f)
                canvas.drawPath(path, paint)
                canvas.drawLine(12.4f, 15.4f, 16.4f, 15.4f, paint)
            }
            Icon.QR -> {
                rect.set(4f, 4f, 10f, 10f); canvas.drawRoundRect(rect, 1.8f, 1.8f, paint)
                rect.set(14f, 4f, 20f, 10f); canvas.drawRoundRect(rect, 1.8f, 1.8f, paint)
                rect.set(4f, 14f, 10f, 20f); canvas.drawRoundRect(rect, 1.8f, 1.8f, paint)
                canvas.drawCircle(7.4f, 7.4f, 1f, fillPaint)
                canvas.drawCircle(16.4f, 7.4f, 1f, fillPaint)
                canvas.drawCircle(7.4f, 16.4f, 1f, fillPaint)
                canvas.drawLine(14.4f, 14.4f, 20f, 14.4f, paint)
                canvas.drawLine(20f, 14.4f, 20f, 20f, paint)
                canvas.drawLine(20f, 20f, 15.4f, 20f, paint)
                canvas.drawLine(15f, 16.8f, 17.4f, 16.8f, paint)
            }
            Icon.REFRESH -> {
                path.addArc(RectF(4.6f, 4.6f, 19.4f, 19.4f), -40f, 290f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(17.6f, 3.4f); path.lineTo(18.2f, 8.4f); path.lineTo(13.4f, 7.4f)
                canvas.drawPath(path, paint)
            }
            Icon.WARNING -> {
                path.moveTo(12f, 4f); path.lineTo(20.6f, 19.4f); path.lineTo(3.4f, 19.4f); path.close()
                canvas.drawPath(path, paint)
                canvas.drawLine(12f, 9.6f, 12f, 14.4f, paint)
                canvas.drawCircle(12f, 16.8f, 0.9f, fillPaint)
            }
            Icon.CLOCK -> {
                canvas.drawCircle(12f, 12f, 8.2f, paint)
                path.moveTo(12f, 7.2f); path.lineTo(12f, 12.2f); path.lineTo(15.6f, 14.4f)
                canvas.drawPath(path, paint)
            }
            Icon.SPARKLE -> {
                path.moveTo(12f, 3.6f); path.lineTo(13.8f, 9.6f); path.lineTo(20f, 12f)
                path.lineTo(13.8f, 14.4f); path.lineTo(12f, 20.4f); path.lineTo(10.2f, 14.4f)
                path.lineTo(4f, 12f); path.lineTo(10.2f, 9.6f); path.close()
                canvas.drawPath(path, fillPaint)
                canvas.drawCircle(18.6f, 5.4f, 1.1f, fillPaint)
            }
            Icon.EYE -> {
                path.moveTo(2.6f, 12f)
                path.cubicTo(5.6f, 7.2f, 8.6f, 5.4f, 12f, 5.4f)
                path.cubicTo(15.4f, 5.4f, 18.4f, 7.2f, 21.4f, 12f)
                path.cubicTo(18.4f, 16.8f, 15.4f, 18.6f, 12f, 18.6f)
                path.cubicTo(8.6f, 18.6f, 5.6f, 16.8f, 2.6f, 12f); path.close()
                canvas.drawPath(path, paint)
                canvas.drawCircle(12f, 12f, 2.6f, paint)
            }
            Icon.EYE_OFF -> {
                path.moveTo(2.6f, 12f)
                path.cubicTo(5.6f, 7.2f, 8.6f, 5.4f, 12f, 5.4f)
                path.cubicTo(15.4f, 5.4f, 18.4f, 7.2f, 21.4f, 12f)
                path.cubicTo(18.4f, 16.8f, 15.4f, 18.6f, 12f, 18.6f)
                path.cubicTo(8.6f, 18.6f, 5.6f, 16.8f, 2.6f, 12f); path.close()
                canvas.drawPath(path, paint)
                canvas.drawLine(4.2f, 4.2f, 19.8f, 19.8f, paint)
            }
            Icon.TRASH -> {
                canvas.drawLine(4.4f, 7f, 19.6f, 7f, paint)
                path.moveTo(6.2f, 7f); path.lineTo(7.2f, 19.6f); path.lineTo(16.8f, 19.6f); path.lineTo(17.8f, 7f)
                canvas.drawPath(path, paint)
                path.moveTo(9.2f, 7f); path.lineTo(9.2f, 4.6f); path.lineTo(14.8f, 4.6f); path.lineTo(14.8f, 7f)
                canvas.drawPath(path, paint)
            }
            Icon.EXPORT -> {
                path.moveTo(12f, 3.6f); path.lineTo(12f, 14.4f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(7.6f, 8.4f); path.lineTo(12f, 4f); path.lineTo(16.4f, 8.4f)
                canvas.drawPath(path, paint)
                path.reset(); path.moveTo(5f, 14.6f); path.lineTo(5f, 19.4f); path.lineTo(19f, 19.4f); path.lineTo(19f, 14.6f)
                canvas.drawPath(path, paint)
            }
            Icon.BACKUP -> {
                path.moveTo(5.4f, 12f); path.cubicTo(5.4f, 8.4f, 8.2f, 5.6f, 12f, 5.6f)
                path.cubicTo(15.8f, 5.6f, 18.6f, 8.4f, 18.6f, 12f)
                path.lineTo(18.6f, 17.6f); path.lineTo(5.4f, 17.6f); path.close()
                canvas.drawPath(path, paint)
                canvas.drawLine(12f, 12.2f, 12f, 17.2f, paint)
            }
            Icon.AUTHENTICATOR -> {
                rect.set(4.6f, 2.8f, 19.4f, 21.2f); canvas.drawRoundRect(rect, 3.8f, 3.8f, paint)
                canvas.drawCircle(12f, 12f, 4.4f, paint)
                canvas.drawLine(12f, 12f, 12f, 8.4f, paint)
            }
            Icon.GENERATOR -> {
                canvas.drawLine(7f, 4.6f, 5.6f, 8.2f, paint)
                canvas.drawLine(12f, 4.6f, 10.6f, 8.2f, paint)
                canvas.drawLine(17f, 4.6f, 15.6f, 8.2f, paint)
                rect.set(5.6f, 8.2f, 18.4f, 19.6f); canvas.drawRoundRect(rect, 2.4f, 2.4f, paint)
                canvas.drawCircle(12f, 13.9f, 1.5f, fillPaint)
            }
            Icon.WAND -> {
                canvas.drawLine(4.4f, 19.6f, 15f, 9f, paint)
                canvas.drawLine(13f, 7f, 17f, 11f, paint)
                canvas.drawCircle(18.4f, 5.6f, 1.1f, fillPaint)
                canvas.drawCircle(20.2f, 10f, 0.9f, fillPaint)
                canvas.drawCircle(15f, 4.2f, 0.9f, fillPaint)
            }
        }
        canvas.restore()
    }

    private fun star(p: Path, cx: Float, cy: Float, outer: Float, inner: Float) {
        p.reset()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.toRadians(-90.0 + i * 36.0)
            val x = cx + (Math.cos(a) * r).toFloat()
            val y = cy + (Math.sin(a) * r).toFloat()
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        p.close()
    }

    /** A filled circle dot used in status rows. */
    class Dot(context: Context) : View(context) {
        var color: Int = Ui.Colors.accent
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            paint.color = color
            canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, paint)
        }
    }

    companion object {
        const val WHITE = Color.WHITE
    }
}
