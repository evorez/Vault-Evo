package `in`.evorez.vault.app.ui.design

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.alpha
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The signature NIMBUS control: a floating glass navigation bar whose selected
 * tab is a liquid accent lens.
 *
 * Behaviour:
 *  - tap a tab: the lens springs to that slot and the tab switches;
 *  - drag anywhere on the bar: the lens sticks to the finger (it is a
 *    "liquid" lens, so it stretches slightly toward the drag direction and
 *    rubber-bands past the first/last tab);
 *  - release: the lens picks the nearest slot, biased by the release velocity
 *    (a flick carries across two slots), springs into place and, if the slot
 *    changed, switches the tab.
 *
 * The label TextViews are used verbatim ("Home", "Vault", …) and each tab
 * column is clickable, so the existing device suite's label lookup keeps
 * finding them.
 */
class NimbusNav(
    context: Context,
    private val labels: List<String>,
    private val icons: List<Icon>,
    initial: Int,
    private val onTabSelected: (Int) -> Unit
) : FrameLayout(context) {

    private var selected = initial.coerceIn(0, labels.size - 1)
    private var position = selected.toFloat()          // slot units, 0..n-1
    private var velocityUnits = 0f                     // slots per second
    private var stretch = 0f                           // -1..1 directional stretch
    private var dragging = false
    private var downX = 0f
    private var downPosition = 0f
    private var animator: ValueAnimator? = null
    private val velocityTracker = VelocityTracker.obtain()

    private val lens = LensView(context)
    private val tabRow = LinearLayout(context)
    private val tabLabels = ArrayList<TextView>()
    private val tabIcons = ArrayList<IconView>()

    private val padPx: Int get() = Ui.dp(context, 7f)
    private val slotWidth: Float get() = (width - padPx * 2) / labels.size.toFloat()

    init {
        background = Material.glass(context, 26f, strong = true, elevated = true)
        clipToOutline = false
        clipToPadding = false
        setPadding(padPx, padPx, padPx, padPx)
        isClickable = true
        addView(lens, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        tabRow.orientation = LinearLayout.HORIZONTAL
        tabRow.weightSum = labels.size.toFloat()
        for (i in labels.indices) {
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                isClickable = true
                isFocusable = true
                PressFeedback.attach(this, 0.94f)
                setOnClickListener { select(i, true, true) }
            }
            val glyph = IconView(context).apply {
                icon = icons.getOrElse(i) { Icon.HOME }
                tint = Ui.Colors.textTertiary
                weightDp = 2f
            }
            col.addView(glyph, LinearLayout.LayoutParams(Ui.dp(context, 22f), Ui.dp(context, 22f)))
            val label = TextView(context).apply {
                text = labels[i]
                textSize = 10.5f
                gravity = Gravity.CENTER
                includeFontPadding = false
                letterSpacing = 0.02f
                typeface = Ui.typeface(600)
                setTextColor(Ui.Colors.textTertiary)
                setPadding(0, Ui.dp(context, 3f), 0, 0)
            }
            col.addView(label)
            tabIcons += glyph
            tabLabels += label
            tabRow.addView(col)
        }
        addView(tabRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyLabelTints()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        applyLabelTints()
        invalidate()
    }

    /** Switches the selected tab; [userInitiated] also notifies the host. */
    fun select(index: Int, animate: Boolean = true, userInitiated: Boolean = false) {
        val target = index.coerceIn(0, labels.size - 1)
        selected = target
        if (userInitiated) {
            Motion.tick(this)
            onTabSelected(target)
        }
        if (animate && !Motion.reduceMotion) {
            animator?.cancel()
            animator = Motion.spring(
                from = position, to = target.toFloat(),
                velocity = velocityUnits * slotSlotScale(),
                config = Motion.Spring.STANDARD,
                onUpdate = { position = it; invalidate(); applyLabelTints() }
            )
        } else {
            position = target.toFloat()
            invalidate()
            applyLabelTints()
        }
    }

    /** Re-sync without notifying (used after an external state change). */
    fun syncTo(index: Int) {
        if (selected == index && abs(position - index) < 0.01f) return
        selected = index.coerceIn(0, labels.size - 1)
        position = selected.toFloat()
        invalidate()
        applyLabelTints()
    }

    private fun slotSlotScale(): Float = slotWidth

    private fun applyLabelTints() {
        for (i in tabLabels.indices) {
            // Proximity to the lens drives both colour and lift, so a label
            // "hands over" its accent as the lens passes beneath it.
            val proximity = (1f - abs(position - i)).coerceIn(0f, 1f)
            val color = if (proximity > 0.55f) Ui.Colors.textOnAccent else Ui.Colors.textTertiary
            tabLabels[i].setTextColor(color)
            tabLabels[i].alpha = 0.72f + 0.28f * proximity
            tabIcons[i].tint = color
            tabIcons[i].alpha = 0.72f + 0.28f * proximity
        }
    }

    /**
     * Drag handling lives in [onInterceptTouchEvent] so a plain tap still goes
     * to the tab column underneath (which selects that tab), while any drag
     * past a few dp takes over the gesture and moves the lens.
     */
    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (labels.size <= 1) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                downX = ev.x
                downPosition = position
                velocityUnits = 0f
                velocityTracker.clear()
                velocityTracker.addMovement(ev)
                dragging = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                velocityTracker.addMovement(ev)
                if (!dragging && abs(ev.x - downX) > Ui.dp(context, 6f).toFloat()) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                return dragging
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return dragging
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (labels.size <= 1) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                velocityTracker.addMovement(event)
                val dx = event.x - downX
                val target = downPosition + dx / slotWidth.coerceAtLeast(1f)
                position = rubberBand(target)
                stretch = (dx / slotWidth.coerceAtLeast(1f)).coerceIn(-1f, 1f)
                velocityTracker.computeCurrentVelocity(1000)
                velocityUnits = velocityTracker.xVelocity / slotWidth.coerceAtLeast(1f)
                invalidate()
                applyLabelTints()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) return false
                dragging = false
                // Velocity bias: a quick flick carries past the midpoint, while
                // a slow drag snaps to the nearest slot (with a small dead zone
                // so releasing near an end always resolves to that end).
                val projected = if (abs(velocityUnits) > 0.35f) position + velocityUnits * 0.16f else position
                val target = projected.roundToInt().coerceIn(0, labels.size - 1)
                val changed = target != selected
                selected = target
                if (changed) Motion.tick(this, strong = true)
                animator?.cancel()
                animator = Motion.spring(
                    from = position, to = target.toFloat(),
                    velocity = velocityUnits * slotWidth,
                    config = Motion.Spring.STANDARD,
                    onUpdate = {
                        position = it
                        stretch = 0f
                        invalidate()
                        applyLabelTints()
                    },
                    onEnd = {
                        position = target.toFloat()
                        stretch = 0f
                        velocityUnits = 0f
                        invalidate()
                        applyLabelTints()
                        if (changed) onTabSelected(target)
                    }
                )
                if (animator == null) {
                    position = target.toFloat()
                    stretch = 0f
                    invalidate(); applyLabelTints()
                    if (changed) onTabSelected(target)
                }
                return true
            }
        }
        return false
    }

    /** Soft limit past the ends: a drag eases out rather than stopping hard. */
    private fun rubberBand(x: Float): Float {
        val max = (labels.size - 1).toFloat()
        return when {
            x < 0f -> -softAbs(-x)
            x > max -> max + softAbs(x - max)
            else -> x
        }
    }

    private fun softAbs(over: Float): Float = (1f - 1f / (over * 0.55f + 1f)) * 0.6f

    private inner class LensView(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val sw = slotWidth
            if (sw <= 0f) return
            val inset = Ui.dp(context, 5f).toFloat()
            // Directional stretch: a drag pulls the lens toward the motion.
            val extra = stretch * sw * 0.10f
            val left = padPx + sw * position + inset - maxOf(0f, extra)
            val right = padPx + sw * position + sw - inset + maxOf(0f, -extra)
            val top = inset
            val bottom = height - inset
            rect.set(left, top, maxOf(left + sw * 0.5f, right), bottom)
            val r = rect.height() / 2f
            // iOS-like selected pill: a flat accent capsule with a soft outer
            // shadow.  The previous version painted a clipped white half-band
            // and a dark bottom band over the lens, which made it look like a
            // glossy marble and produced the hard seam across the selected tab.
            if (OpticalTiers.current == OpticalTier.FULL) {
                val spread = Ui.dp(context, 6f).toFloat()
                val rings = 7
                val w = spread / rings
                highlight.style = Paint.Style.STROKE
                highlight.strokeWidth = w
                highlight.color = Ui.alpha(Ui.Colors.shadow, 0.075f)
                for (i in rings downTo 1) {
                    val e = w * (i - 0.5f)
                    canvas.drawRoundRect(
                        rect.left - e, rect.top - e + Ui.dp(context, 1.5f),
                        rect.right + e, rect.bottom + e + Ui.dp(context, 1.5f),
                        r + e, r + e, highlight
                    )
                }
                highlight.style = Paint.Style.FILL
            }
            paint.color = Ui.Colors.accent
            canvas.drawRoundRect(rect, r, r, paint)
            // Hairline edge keeps the capsule crisp on a light background.
            highlight.style = Paint.Style.STROKE
            highlight.strokeWidth = maxOf(1f, context.resources.displayMetrics.density * 0.75f)
            highlight.color = Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.26f else 0.14f)
            canvas.drawRoundRect(rect, r, r, highlight)
            highlight.style = Paint.Style.FILL
        }
    }
}
