package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.alpha
import kotlin.math.cos
import kotlin.math.sin

/**
 * The NIMBUS canvas: a quiet vertical wash with three slow aurora glows.
 *
 * The glow centres drift on a 24-second loop, so the backdrop breathes instead
 * of sitting still.  The drift is a Choreographer callback that only runs while
 * the view is attached and only invalidates the backdrop itself; the tiers >
 * [OpticalTier.LITE] render all three glows, BALANCED two, and LITE paints a
 * static wash with no invalidations at all.
 */
class AuroraView(context: Context) : View(context) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var phase = 0f
    private var running = false

    // Ambient drift: one full Lissajous loop per ~24 s at 60 fps
    // (1 / (0.0042 * 60 * 1.0) ≈ 3.97 s per revolution of the phase; the three
    // glows are out of phase, so the visible field reads as a slow ~24 s drift).
    private val tick = object : Runnable {
        override fun run() {
            if (!running || !ambientDrift) return
            phase += 0.0042f
            if (phase > 1f) phase -= 1f
            invalidate()
            postOnAnimation(this)
        }
    }

    // ---- 42: the glass specular highlight tracks the last touch point.
    // A soft highlight follows the finger (or the last tap) across the field,
    // springing to each new position, and fades out a moment after release.
    private var touchX = -1f
    private var touchY = -1f
    private var touchAmount = 0f
    private var touchTarget = 0f

    /** Called by the host's content layer on every touch so the specular follows it. */
    fun onTouchAt(x: Float, y: Float) {
        if (OpticalTiers.current == OpticalTier.LITE || Motion.reduceMotion) return
        touchX = x
        touchY = y
        if (touchTarget < 1f) {
            Motion.springOn(this, touchAmount, 1f, config = Motion.Spring.SNAPPY, onUpdate = {
                touchAmount = it.coerceIn(0f, 1f); invalidate()
            })
            touchTarget = 1f
        } else invalidate()
    }

    fun onTouchEnded() {
        if (touchTarget == 0f) return
        touchTarget = 0f
        postDelayed({
            if (touchTarget == 0f) {
                Motion.springOn(this, touchAmount, 0f, config = Motion.Spring.GENTLE, durationScale = 1.4f, onUpdate = {
                    touchAmount = it.coerceIn(0f, 1f); invalidate()
                })
            }
        }, 900L)
    }

    private fun shaderFor(w: Float, h: Float) {
        @Suppress("UNUSED_VARIABLE") val unused = h
        val tier = OpticalTiers.current
        if (tier == OpticalTier.FULL || tier == OpticalTier.BALANCED) {
            val inset = if (Ui.Colors.isAmoled) 0f else 0.12f
            // Deterministic drift: three out-of-phase Lissajous loops.
            val cx1 = w * (0.18f + 0.14f * cos(phase * TWO_PI).toFloat())
            val cy1 = h * (0.10f + 0.06f * sin(phase * TWO_PI + 0.6f).toFloat())
            val r1 = w * 0.92f
            val glowA = RadialGradient(
                cx1, cy1, r1,
                intArrayOf(Ui.Colors.auroraA, Ui.alpha(Ui.Colors.auroraA, 0.28f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
            )
            paint.shader = glowA
            paint.alpha = 255
        } else {
            paint.shader = null
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        // Base wash.
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(Ui.Colors.backgroundTop, Ui.Colors.background, Ui.Colors.backgroundBottom),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        val tier = OpticalTiers.current
        val animated = isAttachedToWindow && tier != OpticalTier.LITE && !Motion.reduceMotion
        if (tier == OpticalTier.LITE) {
            // Static, cheap accent wash in one corner.
            paint.shader = RadialGradient(
                w * 0.15f, h * 0.08f, w * 0.9f,
                intArrayOf(Ui.alpha(Ui.Colors.accent, 0.14f), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
            return
        }
        shaderFor(w, h)

        // Glow 1: accent, top-left.
        val cx1 = w * (0.14f + 0.16f * cos(phase * TWO_PI).toFloat())
        val cy1 = h * (0.06f + 0.07f * sin(phase * TWO_PI + 0.6f).toFloat())
        paint.shader = RadialGradient(
            cx1, cy1, w * 0.95f,
            intArrayOf(Ui.Colors.auroraA, Ui.alpha(Ui.Colors.auroraA, 0.16f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // Glow 2: teal, right-middle.
        val cx2 = w * (0.92f + 0.08f * sin(phase * TWO_PI + 1.4f).toFloat())
        val cy2 = h * (0.34f + 0.10f * cos(phase * TWO_PI + 2.1f).toFloat())
        paint.shader = RadialGradient(
            cx2, cy2, w * 0.80f,
            intArrayOf(Ui.Colors.auroraB, Ui.alpha(Ui.Colors.auroraB, 0.12f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)

        // Glow 3: rose, bottom-left (FULL only).
        if (tier == OpticalTier.FULL) {
            val cx3 = w * (0.10f + 0.10f * cos(phase * TWO_PI + 3.4f).toFloat())
            val cy3 = h * (0.82f + 0.08f * sin(phase * TWO_PI + 4.2f).toFloat())
            paint.shader = RadialGradient(
                cx3, cy3, w * 0.72f,
                intArrayOf(Ui.Colors.auroraC, Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        // Specular highlight tracking the last touch.
        if (touchAmount > 0.01f && touchX >= 0f) {
            paint.shader = RadialGradient(
                touchX, touchY, w * 0.42f,
                intArrayOf(Ui.alpha(Ui.Colors.specular, 0.30f * touchAmount), Color.TRANSPARENT),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        if (!animated) return
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        running = true
        if (ambientDrift && OpticalTiers.current != OpticalTier.LITE && !Motion.reduceMotion) {
            postOnAnimation(tick)
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    /** Pauses the drift when the Activity is stopped. */
    fun setDrifting(on: Boolean) {
        if (on == running && on) return
        running = on && ambientDrift && OpticalTiers.current != OpticalTier.LITE && !Motion.reduceMotion
        removeCallbacks(tick)
        if (running) postOnAnimation(tick) else invalidate()
    }

    companion object {
        private const val TWO_PI = (2.0 * Math.PI).toFloat()

        /**
         * Ambient drift loop.  It is deliberately endless (a slow 24 s breathing
         * backdrop), which means the main looper never becomes idle while a
         * screen with the backdrop is attached.  The on-device capture suite
         * turns it off: `Instrumentation.startActivitySync` waits for an idle
         * looper and a permanently repainting view can time the launch out
         * ("the main thread has not gone idle … constantly repainting").  One-
         * shot motion (springs, press feedback, the nav lens) is unaffected.
         */
        @Volatile
        var ambientDrift: Boolean = true
    }
}
