package `in`.evorez.vault.app.ui.design

import `in`.evorez.vault.app.ui.Ui
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * NIMBUS motion architecture.
 *
 * One place decides how everything moves:
 *
 *  - [Spring] is a damped harmonic oscillator solved analytically, so a drag
 *    release can carry its real velocity into the snap instead of restarting
 *    from zero.  Nothing here needs a physics library.
 *  - [curves] are the iOS-style ease curves for opacity/colour transitions that
 *    do not need overshoot.
 *  - [reduceMotion] collapses every duration to zero and jumps to the end
 *    state, honouring the system's "remove animations" / scale=0 settings.
 *  - The whole layer is driven by ValueAnimator on the frame clock: no
 *    per-frame allocations in onUpdate, no postDelayed loops.
 */
object Motion {

    /** True when the system asks for reduced animation (or the user does). */
    @Volatile
    var reduceMotion: Boolean = false

    /** Duration multipliers a screen can dial down for dense lists. */
    const val FAST = 0.72f
    const val BASE = 1.0f
    const val SLOW = 1.35f

    /** iOS-like ease curves. */
    val easeOut: TimeInterpolator =
        if (Build.VERSION.SDK_INT >= 21) PathInterpolator(0.22f, 1f, 0.36f, 1f) else Decelerate()
    val easeInOut: TimeInterpolator =
        if (Build.VERSION.SDK_INT >= 21) PathInterpolator(0.4f, 0f, 0.2f, 1f) else Decelerate()
    val easeOutBack: TimeInterpolator =
        if (Build.VERSION.SDK_INT >= 21) PathInterpolator(0.34f, 1.36f, 0.64f, 1f) else Decelerate()

    private class Decelerate : TimeInterpolator {
        override fun getInterpolation(t: Float): Float = 1f - (1f - t) * (1f - t)
    }

    /** Reads the system animation scale into [reduceMotion]. */
    fun syncReduceMotion(context: android.content.Context) {
        val scale = runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        reduceMotion = scale == 0f || preferenceReduce
    }

    /** The user's own in-app "reduce motion" preference (Settings tab). */
    @Volatile
    var preferenceReduce: Boolean = false

    // ------------------------------------------------------------ springs

    enum class Spring(val damping: Float, val stiffness: Float, val durationMs: Long) {
        /** Snappy UI control. */
        SNAPPY(0.82f, 620f, 240L),
        /** Default for selection, sheets, lens. */
        STANDARD(0.78f, 380f, 320L),
        /** Slow settling for large surfaces. */
        GENTLE(0.86f, 220f, 420L),
        /** Playful overshoot for toggles and stars. */
        BOUNCY(0.62f, 520f, 340L)
    }

    /**
     * Drives [onUpdate] from [from] to [to] with a damped spring.  [velocity]
     * is in value-units per second (for a tab lens that is px/s; for a 0..1
     * toggle it is fraction/s) and is folded into the analytic solution so a
     * flick keeps its momentum.
     */
    /**
     * Motion 50 — frame budget guard.
     *
     * Every spring registers here while it runs.  A screen may run at most two
     * springs per view and, in aggregate, [MAX_LIVE_SPRINGS] springs process-wide;
     * the rest settle instantly.  This is what keeps a 40-row list from
     * starting 40 simultaneous animators, and it turns a pathological cascade
     * into a hard bound instead of dropped frames.
     */
    const val MAX_LIVE_SPRINGS = 10
    const val MAX_SPRINGS_PER_VIEW = 2
    private var liveSprings = 0

    /** Number of springs currently animating (exposed for verification). */
    val liveCount: Int get() = liveSprings

    fun spring(
        from: Float,
        to: Float,
        velocity: Float = 0f,
        config: Spring = Spring.STANDARD,
        durationScale: Float = BASE,
        onUpdate: (Float) -> Unit,
        onEnd: (() -> Unit)? = null
    ): ValueAnimator? {
        if (reduceMotion || from == to && velocity == 0f || liveSprings >= MAX_LIVE_SPRINGS) {
            onUpdate(to)
            onEnd?.invoke()
            return null
        }
        val delta = to - from
        val duration = (config.durationMs * durationScale).toLong().coerceIn(60L, 700L)
        // The spring is computed here from the frame clock instead of by a
        // ValueAnimator: the analytic damped oscillator only needs `t`, so
        // driving it from a Choreographer callback avoids scheduling a
        // MessageQueue message per spring per frame (which is what made the
        // instrumented run starve its own UI thread and the idle sync stall).
        val interpolator = SpringInterpolator(
            damping = config.damping,
            stiffness = config.stiffness,
            initialVelocity = if (delta == 0f) 0f else velocity / delta * (config.durationMs / 1000f)
        )
        val choreographer = android.view.Choreographer.getInstance()
        val driver = SpringDriver(
            choreographer = choreographer,
            startFrame = System.nanoTime(),
            durationNanos = duration * 1_000_000L,
            interpolator = interpolator,
            onUpdate = onUpdate,
            from = from,
            delta = delta,
            onEnd = onEnd,
            onRelease = { liveSprings = (liveSprings - 1).coerceAtLeast(0) }
        )
        liveSprings += 1
        driver.start()
        // Keep the ValueAnimator return type for callers that hold/cancel it:
        // its cancel() routes to the driver, so `anim?.cancel()` in the
        // controls still works.
        return SpringHandle(driver)
    }

    /** Cancels nothing by itself: it exposes the SpringDriver as a ValueAnimator. */
    private class SpringHandle(private val driver: SpringDriver) : ValueAnimator() {
        override fun cancel() {
            driver.cancel()
            super.cancel()
        }
    }

    private class SpringDriver(
        private val choreographer: android.view.Choreographer,
        private val startFrame: Long,
        private val durationNanos: Long,
        private val interpolator: SpringInterpolator,
        private val onUpdate: (Float) -> Unit,
        private val from: Float,
        private val delta: Float,
        private val onEnd: (() -> Unit)?,
        private val onRelease: () -> Unit
    ) : android.view.Choreographer.FrameCallback {
        private var started = false
        private var ended = false
        private var cancelled = false

        private fun release() {
            if (!ended) {
                ended = true
                onRelease()
            }
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (cancelled || ended) return
            val elapsed = frameTimeNanos - startFrame
            val t = (elapsed.toFloat() / durationNanos.toFloat()).coerceIn(0f, 1f)
            val p = interpolator.getInterpolation(t)
            onUpdate(from + delta * p)
            if (t >= 1f) {
                release()
                if (!cancelled) onEnd?.invoke()
            } else {
                choreographer.postFrameCallback(this)
            }
        }

        fun start() {
            choreographer.postFrameCallback(this)
        }

        fun cancel() {
            if (cancelled) return
            cancelled = true
            choreographer.removeFrameCallback(this)
            release()
        }
    }

    /**
     * View-aware variant used by controls: the same spring, but it also
     * honours the per-view budget (two springs on one view) so a view can never
     * stack animators on itself.
     */
    fun springOn(
        view: View,
        from: Float,
        to: Float,
        velocity: Float = 0f,
        config: Spring = Spring.STANDARD,
        durationScale: Float = BASE,
        onUpdate: (Float) -> Unit,
        onEnd: (() -> Unit)? = null
    ): ValueAnimator? {
        val key = KEY_SPRINGS_ON_VIEW
        val active = (view.getTag(key) as? Int) ?: 0
        if (active >= MAX_SPRINGS_PER_VIEW) {
            onUpdate(to)
            onEnd?.invoke()
            return null
        }
        view.setTag(key, active + 1)
        var released = false
        fun release() {
            if (!released) {
                released = true
                val now = (view.getTag(key) as? Int) ?: 1
                view.setTag(key, (now - 1).coerceAtLeast(0))
            }
        }
        return spring(from, to, velocity, config, durationScale, onUpdate = onUpdate, onEnd = {
            release()
            onEnd?.invoke()
        }) ?: run { release(); null }
    }

    private const val KEY_SPRINGS_ON_VIEW = 0x7f0f0003

    /** Fade helper that honours reduce-motion. */
    fun fade(view: View, to: Float, durationMs: Long = 220L, onEnd: (() -> Unit)? = null) {
        if (reduceMotion) {
            view.alpha = to
            onEnd?.invoke()
            return
        }
        view.animate().cancel()
        view.animate().alpha(to).setDuration(durationMs).setInterpolator(easeOut)
            .withEndAction { onEnd?.invoke() }.start()
    }

    /** A stepped, finite spring easing: the analytic damped oscillator. */
    class SpringInterpolator(
        private val damping: Float,
        private val stiffness: Float,
        private val initialVelocity: Float = 0f
    ) : TimeInterpolator {

        override fun getInterpolation(t: Float): Float {
            // Normalised to a unit mass; ω = sqrt(k), ζ = c / (2*sqrt(k)).
            val omega = sqrt(stiffness.toDouble())
            val zeta = damping.toDouble().coerceIn(0.05, 1.6)
            val omegaD = omega * sqrt((1.0 - zeta * zeta).coerceAtLeast(0.0001))
            // Time in "spring seconds" scaled so one animation is ~ω^0.5 * duration.
            val seconds = t * (omega / 2.4)
            val decay = exp(-zeta * omega * seconds)
            val x = decay * (cos(omegaD * seconds) + ((initialVelocity + zeta * omega) / omegaD) * sin(omegaD * seconds))
            // x goes 1 -> ~0; progress is 1 - x, clamped so a wild fling cannot
            // teleport the content.
            return (1.0 - x).toFloat().coerceIn(-0.35f, 1.6f)
        }
    }

    /** Light haptic tick for selection changes; harmless when unsupported. */
    fun tick(view: View, strong: Boolean = false) {
        val code = when {
            strong && Build.VERSION.SDK_INT >= 30 -> HapticFeedbackConstants.CONFIRM
            strong -> HapticFeedbackConstants.LONG_PRESS
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }
        runCatching { view.performHapticFeedback(code) }
    }
}

/**
 * Spring press feedback for any interactive view.
 *
 * It replaces the old alpha-only press: a light touch scales the control down
 * by 3% and dims it slightly, the release springs back and carries the finger's
 * velocity.  The touch listener always returns false, so the view's own click
 * handling (and the test harness's `performClick`) is untouched.
 */
object PressFeedback {

    private const val KEY_SCALE_PRESSED = 1234561
    // Two-argument View.setTag(int, Object) requires an application-specific
    // id (>= 0x02000000); plain small constants throw at runtime.
    private const val KEY_PRESS_TINT = 0x7f0f0001
    private const val KEY_PRESS_TINT_COLOR = 0x7f0f0002

    /** Marks a control so its press state paints a translucent accent wash over the glass. */
    fun tintOnPress(view: View, tint: Int = 0) {
        view.setTag(KEY_PRESS_TINT, true)
        if (tint != 0) view.setTag(KEY_PRESS_TINT_COLOR, tint)
    }

    fun attach(view: View, pressedScale: Float = 0.97f) {
        view.tag = KEY_SCALE_PRESSED to pressedScale
        // Velocity tracker: a quick tap releases with a snappier spring, a
        // slow press releases with the standard one.  The release spring is
        // therefore driven by how the control was actually touched.
        val tracker = android.view.VelocityTracker.obtain()
        view.setOnTouchListener { v, e ->
            runCatching { tracker.addMovement(e) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    if (!Motion.reduceMotion) {
                        v.animate().scaleX(pressedScale).scaleY(pressedScale)
                            .setDuration(90L).setInterpolator(Motion.easeOut).start()
                        v.alpha = 0.86f
                    } else v.alpha = 0.86f
                    // Press highlight tint on glass controls: a translucent
                    // accent wash drawn above the control's own glass, removed
                    // on release.  Opt-in via PressFeedback.tintOnPress().
                    if (v.getTag(KEY_PRESS_TINT) == true) {
                        v.foreground = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Ui.alpha(v.getTag(KEY_PRESS_TINT_COLOR) as? Int ?: Ui.Colors.accent, 0.16f))
                            cornerRadius = Ui.dp(v.context, 999f).toFloat()
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    var speed = 0f
                    runCatching {
                        tracker.computeCurrentVelocity(1000)
                        val vx = tracker.xVelocity
                        val vy = tracker.yVelocity
                        speed = kotlin.math.sqrt(vx * vx + vy * vy)
                    }
                    runCatching { tracker.clear() }
                    v.animate().cancel()
                    val duration = when {
                        Motion.reduceMotion -> 0L
                        speed > 2400f -> 140L   // fast flick: snap back
                        speed > 600f -> 180L
                        else -> 240L             // settled press: gentle overshoot
                    }
                    v.animate().scaleX(1f).scaleY(1f)
                        .setDuration(duration)
                        .setInterpolator(Motion.easeOutBack).start()
                    v.alpha = 1f
                    if (v.getTag(KEY_PRESS_TINT) == true) {
                        v.postDelayed({ v.foreground = null }, 120L)
                    }
                }
            }
            false
        }
        view.isClickable = true
        view.isFocusable = true
    }

    /** Programmatic pulse used when a tap is triggered from code (tests, copy). */
    fun pulse(view: View, scale: Float = 0.94f) {
        if (Motion.reduceMotion) return
        view.animate().cancel()
        view.animate().scaleX(scale).scaleY(scale).setDuration(80L).setInterpolator(Motion.easeOut)
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(220L)
                    .setInterpolator(Motion.easeOutBack).start()
            }.start()
    }
}
