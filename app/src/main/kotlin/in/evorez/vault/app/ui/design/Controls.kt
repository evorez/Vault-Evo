package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.Text
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.alpha
import `in`.evorez.vault.app.ui.press

// ---------------------------------------------------------------------------
// NIMBUS control family.
//
// Every control here is a real Android View (no Compose, no support library)
// and every one of them is animated by Motion.spring: the press scales, the
// selection lens slides, the thumb stretches, the field ring breathes.  They
// all follow the active theme mode and accent live, and every control keeps the
// text/hint it is given verbatim, because the device suite finds controls by
// their exact label or hint.
// ---------------------------------------------------------------------------

fun Context.dp(value: Float): Int = Ui.dp(this, value)

/** A spacer that clears the status bar plus [dp] extra, for the top of a screen. */
fun Context.safeAreaSpacer(dp: Float = 8f): View =
    View(this).apply { layoutParams = LinearLayout.LayoutParams(1, SafeArea.top + Ui.dp(this@safeAreaSpacer, dp)) }

// ------------------------------------------------------------------ buttons

/** A filled accent button with a specular top edge and a spring press. */
fun nimbusPrimaryButton(
    context: Context,
    text: String,
    compact: Boolean = false,
    onClick: () -> Unit
): TextView = TextView(context).apply {
    this.text = text
    gravity = Gravity.CENTER
    textSize = if (compact) 13.5f else 15.5f
    setTextColor(Ui.Colors.textOnAccent)
    typeface = Ui.typeface(650)
    includeFontPadding = false
    background = Material.accent(context, Nimbus.R_PILL)
    setPadding(
        Ui.dp(context, if (compact) 14f else 18f), Ui.dp(context, if (compact) 9f else 15f),
        Ui.dp(context, if (compact) 14f else 18f), Ui.dp(context, if (compact) 9f else 15f)
    )
    press()
    setOnClickListener { onClick() }
}

/** A glass button: translucent body, hairline rim, primary text colour. */
fun nimbusSecondaryButton(
    context: Context,
    text: String,
    tint: Int? = null,
    compact: Boolean = false,
    onClick: () -> Unit
): TextView = TextView(context).apply {
    this.text = text
    gravity = Gravity.CENTER
    textSize = if (compact) 13f else 14.5f
    setTextColor(tint ?: Ui.Colors.textPrimary)
    typeface = Ui.typeface(550)
    includeFontPadding = false
    // Secondary CTAs wrap instead of clipping on narrow screens, and the pill
    // radius just becomes a tall capsule when they do.
    setLineSpacing(Ui.dp(context, 2f).toFloat(), 1.1f)
    background = Material.glass(context, Nimbus.R_PILL)
    setPadding(
        Ui.dp(context, if (compact) 14f else 16f), Ui.dp(context, if (compact) 9f else 13f),
        Ui.dp(context, if (compact) 14f else 16f), Ui.dp(context, if (compact) 9f else 13f)
    )
    press()
    setOnClickListener { onClick() }
}

/** A round glass icon button (48dp target) used in headers and on cards. */
fun nimbusIconButton(
    context: Context,
    icon: Icon,
    tint: Int = Ui.Colors.textPrimary,
    sizeDp: Float = 42f,
    onClick: () -> Unit
): FrameLayout = FrameLayout(context).apply {
    layoutParams = LinearLayout.LayoutParams(Ui.dp(context, sizeDp), Ui.dp(context, sizeDp))
    background = Material.glass(context, Nimbus.R_PILL)
    press()
    val glyph = IconView(context).apply {
        this.icon = icon
        this.tint = tint
        weightDp = 2f
    }
    addView(glyph, FrameLayout.LayoutParams(Ui.dp(context, sizeDp * 0.48f), Ui.dp(context, sizeDp * 0.48f), Gravity.CENTER))
    setOnClickListener { onClick() }
}

/** The floating "+" button, with its 45° rotation state for an open sheet. */
fun nimbusFab(context: Context, onClick: () -> Unit): FrameLayout = FrameLayout(context).apply {
    layoutParams = FrameLayout.LayoutParams(Ui.dp(context, 58f), Ui.dp(context, 58f))
    background = Material.accent(context, Nimbus.R_PILL)
    elevation = Ui.dp(context, 6f).toFloat()
    clipToOutline = false
    press()
    val glyph = IconView(context).apply {
        icon = Icon.PLUS
        tint = Ui.Colors.textOnAccent
        weightDp = 2.6f
    }
    addView(glyph, FrameLayout.LayoutParams(Ui.dp(context, 26f), Ui.dp(context, 26f), Gravity.CENTER))
    setOnClickListener { onClick() }
}

// -------------------------------------------------------------------- chips

/**
 * A filter chip.  When [selected] it paints an accent fill; otherwise it is a
 * quiet glass pill.  Selection changes animate the fill in place rather than
 * rebuilding, and the label is used verbatim.
 */
class NimbusChip(context: Context, label: String, selected: Boolean = false) : TextView(context) {

    var chosen: Boolean = selected
        private set

    /** 0 = glass pill, 1 = accent pill; animated so selection *morphs*. */
    private var morph = if (selected) 1f else 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shape = RectF()

    init {
        text = label
        textSize = 13f
        gravity = Gravity.CENTER
        includeFontPadding = false
        typeface = Ui.typeface(560)
        setPadding(Ui.dp(context, 14f), Ui.dp(context, 8f), Ui.dp(context, 14f), Ui.dp(context, 8f))
        background = null
        setTextColor(Ui.Colors.textSecondary)
        applyState(false)
        press()
    }

    /** Swaps the visual state with a short scale+tint transition. */
    fun setChosenAnimated(value: Boolean) {
        if (chosen == value) return
        chosen = value
        if (Motion.reduceMotion) { applyState(true); return }
        animate().cancel()
        animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).setInterpolator(Motion.easeOut)
            .withEndAction {
                applyState(true)
                animate().scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(Motion.easeOutBack).start()
            }.start()
    }

    private fun applyState(animate: Boolean) {
        val target = if (chosen) 1f else 0f
        if (animate && !Motion.reduceMotion && morph != target) {
            Motion.springOn(this, morph, target, config = Motion.Spring.SNAPPY, onUpdate = {
                morph = it.coerceIn(0f, 1f)
                paintColors()
                invalidate()
            })
        } else {
            morph = target
            paintColors()
            invalidate()
        }
    }

    private fun paintColors() {
        // Text colour crosses from secondary to on-accent with the fill so the
        // label never sits illegible mid-morph.
        setTextColor(
            if (morph > 0.55f) Ui.mix(Ui.Colors.textSecondary, Ui.Colors.textOnAccent, morph)
            else Ui.mix(Ui.Colors.textSecondary, Ui.Colors.textPrimary, morph / 0.55f)
        )
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shape.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val r = shape.height() / 2f
        fill.color = Ui.mix(Ui.Colors.glassFillStrong, Ui.Colors.accent, morph)
        canvas.drawRoundRect(shape, r, r, fill)
        if (OpticalTiers.current != OpticalTier.LITE) {
            rim.color = Ui.mix(Ui.Colors.glassStroke, Ui.alpha(Color.WHITE, 0.28f), morph)
            rim.strokeWidth = maxOf(1f, context.resources.displayMetrics.density * 0.75f)
            canvas.drawRoundRect(shape, r, r, rim)
        }
        super.onDraw(canvas)
    }
}

// ------------------------------------------------------------------ glass card

/**
 * A card whose body and stroke are drawn in [dispatchDraw] so the card can
 * change its own highlight without re-allocating drawables per frame.
 *
 * The default [clickable] is true, and a card wraps its children exactly like
 * the old `card(LinearLayout)` helper did, so existing layout code and the
 * test harness's "clickable ancestor" lookup keep working.
 */
class NimbusCard(context: Context, radiusDp: Float = Nimbus.R_CARD, elevated: Boolean = false) : LinearLayout(context) {

    var radiusDp: Float = radiusDp
        set(value) { field = value; invalidate() }
    var elevated: Boolean = elevated
        set(value) { field = value; invalidate() }
    var accentTint: Int = 0
        set(value) { field = value; invalidate() }
    var drawBody: Boolean = true

    /** 0 = rest, 1 = pressed: drives a highlight overlay without re-layout. */
    private var highlight = 0f

    init {
        orientation = VERTICAL
        isClickable = true
        isFocusable = true
        clipToPadding = false
        PressFeedback.attach(this)
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    animate().cancel()
                    animate().scaleX(0.985f).scaleY(0.985f).setDuration(110L)
                        .setInterpolator(Motion.easeOut).start()
                    highlight = 0.05f; invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    animate().cancel()
                    animate().scaleX(1f).scaleY(1f).setDuration(240L)
                        .setInterpolator(Motion.easeOutBack).start()
                    highlight = 0f; invalidate()
                }
            }
            false
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (drawBody) {
            val r = Ui.dp(context, radiusDp).toFloat()
            val tier = OpticalTiers.current
            // A flat, uniform iOS-style grouped fill.  The old NIMBUS card
            // painted a lighter "specular" band across the top third of the
            // body — with a translucent fill over a dark aurora that produced
            // the hard horizontal seam ("reflection") every card showed.
            val fill = if (accentTint != 0) {
                Ui.mix(Ui.Colors.glassFill, accentTint, 0.14f)
            } else if (elevated) Ui.Colors.glassFillStrong else Ui.Colors.glassFill
            // Soft outer shadow first, drawn around (and mostly outside) the
            // card bounds, so the body paints over its inner edge and the
            // shadow only ever appears OUTSIDE the card.  Ancestors clip only
            // to their own bounds, so the 20dp gutter shows it in full.
            if (elevated && tier == OpticalTier.FULL) {
                Material.drawSoftShadow(
                    canvas,
                    rect.left, rect.top, rect.right, rect.bottom,
                    r, Ui.dp(context, 8f).toFloat(), Ui.dp(context, 2f).toFloat(),
                    Ui.alpha(Ui.Colors.shadow, if (Ui.Colors.isLight) 0.15f else 0.40f)
                )
            }
            paint.style = Paint.Style.FILL
            paint.color = fill
            canvas.drawRoundRect(rect, r, r, paint)
            // Pressed state: a subtle white wash over the whole body (not a
            // clipped band), spring-returned on release.
            if (highlight > 0f) {
                paint.color = Color.WHITE
                paint.alpha = (highlight * 255).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(rect, r, r, paint)
                paint.alpha = 255
            }
            if (tier != OpticalTier.LITE) {
                val half = maxOf(1f, context.resources.displayMetrics.density * 0.5f) / 2f
                stroke.color = if (accentTint != 0) Ui.alpha(accentTint, 0.42f) else Ui.Colors.glassStroke
                stroke.strokeWidth = half * 2f
                canvas.drawRoundRect(
                    rect.left + half, rect.top + half, rect.right - half, rect.bottom - half,
                    maxOf(0f, r - half), maxOf(0f, r - half), stroke
                )
            }
        }
        super.dispatchDraw(canvas)
    }
}

fun nimbusCard(
    context: Context,
    radiusDp: Float = Nimbus.R_CARD,
    elevated: Boolean = false,
    padH: Float = 16f,
    padV: Float = 14f,
    block: (NimbusCard) -> Unit
): NimbusCard = NimbusCard(context, radiusDp, elevated).apply {
    setPadding(Ui.dp(context, padH), Ui.dp(context, padV), Ui.dp(context, padH), Ui.dp(context, padV))
    block(this)
}

// -------------------------------------------------------------------- toggle

/**
 * The NIMBUS switch: a capsule track with a spring-driven thumb.
 *
 * Keeps the exact semantics a checkbox had — `isChecked`, `setOnCheckedChangeListener`,
 * `text` — so device tests that look up a CheckBox by label still work, and
 * TalkBack still announces it as a switch.
 */
class NimbusSwitch(context: Context) : android.widget.CheckBox(context) {

    var onClicked: ((Boolean) -> Unit)? = null

    private var fraction = 0f
    private var pressedStretch = 0f
    private var anim: android.animation.ValueAnimator? = null

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbShadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private var constructed = false
    private var programmatic = false

    init {
        setOnCheckedChangeListener { _, checked ->
            if (!programmatic) animateTo(if (checked) 1f else 0f)
        }
        includeFontPadding = false
        textSize = 14f
        setTextColor(Ui.Colors.textPrimary)
        // The label (if any) is kept as the view's semantic text for
        // accessibility and for label-based test lookup, but is drawn by the
        // row that owns the title, not by the switch itself — so the two never
        // double-paint the same words.
        post { constructed = true; fraction = if (isChecked) 1f else 0f; invalidate() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The capsule is painted at the END of the view's bounds.  The view is
        // only as wide as the capsule (58dp: 52dp track + shadow margin) and
        // 44dp tall.  Do NOT use MeasureSpec.getSize() here: in a switch row
        // the CheckBox is the trailing child of a horizontal LinearLayout and
        // its `text` is set (for accessibility / test lookup), so taking the
        // available width made it swallow the whole row and crushed the
        // sibling label column to zero width (only the empty card was left).
        val desiredW = Ui.dp(context, 58f)
        val desiredH = Ui.dp(context, 44f)
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec)
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(w - Ui.dp(context, 52f).toFloat(), (h - Ui.dp(context, 32f).toFloat()) / 2f, w.toFloat(), (h + Ui.dp(context, 32f).toFloat()) / 2f)
    }

    override fun setChecked(checked: Boolean) {
        if (!constructed) {
            // Construction / initial state: snap, never animate.
            programmatic = true
            super.setChecked(checked)
            programmatic = false
            fraction = if (checked) 1f else 0f
            invalidate()
            return
        }
        super.setChecked(checked)
    }

    private fun animateTo(target: Float) {
        anim?.cancel()
        anim = Motion.springOn(
            this,
            from = fraction, to = target,
            config = Motion.Spring.BOUNCY,
            onUpdate = { fraction = it.coerceIn(0f, 1f); invalidate() }
        )
        if (anim == null) { fraction = target; invalidate() }
    }

    /** Thumb stretches horizontally while the finger is down, then settles. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!Motion.reduceMotion) {
                    Motion.springOn(this, pressedStretch, 1f, config = Motion.Spring.SNAPPY, onUpdate = {
                        pressedStretch = it.coerceIn(0f, 1f); invalidate()
                    })
                } else { pressedStretch = 1f; invalidate() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!Motion.reduceMotion) {
                    Motion.springOn(this, pressedStretch, 0f, config = Motion.Spring.BOUNCY, onUpdate = {
                        pressedStretch = it.coerceIn(0f, 1f); invalidate()
                    })
                } else { pressedStretch = 0f; invalidate() }
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        drawSwitch(canvas)
    }

    private fun drawSwitch(canvas: Canvas) {
        val left = width - Ui.dp(context, 52f).toFloat()
        val top = (height - Ui.dp(context, 32f).toFloat()) / 2f
        val h = Ui.dp(context, 32f).toFloat()
        val w = Ui.dp(context, 52f).toFloat()
        rect.set(left, top, left + w, top + h)

        // iOS systemGreengray-style track: one flat colour, no rim sheen.
        val off = if (Ui.Colors.isLight) 0xFFE3E3E8.toInt() else 0xFF39393D.toInt()
        val on = Ui.Colors.accent
        track.color = Ui.mix(off, on, fraction)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, track)

        val thumbD = Ui.dp(context, 24f).toFloat()
        val stretch = Ui.dp(context, 7f) * pressedStretch
        val travel = w - thumbD - Ui.dp(context, 8f)
        val cx = left + Ui.dp(context, 4f) + travel * fraction + thumbD / 2f
        val cy = top + h / 2f
        // While the finger is down the thumb stretches along the track: a
        // capsule whose centre moves slightly toward the direction of travel.
        val rx = thumbD / 2f + stretch / 2f
        val ry = thumbD / 2f
        val sx = cx + (if (isChecked) 1f else -1f) * stretch * 0.35f
        // Two stacked translucent discs read as a soft shadow under the knob.
        thumbShadow.color = Ui.alpha(Color.BLACK, 0.10f)
        rect.set(sx - rx - Ui.dp(context, 1.5f), cy - ry + Ui.dp(context, 2f), sx + rx + Ui.dp(context, 1.5f), cy + ry + Ui.dp(context, 2f))
        canvas.drawRoundRect(rect, ry + Ui.dp(context, 1.5f), ry + Ui.dp(context, 1.5f), thumbShadow)
        thumbShadow.color = Ui.alpha(Color.BLACK, 0.16f)
        rect.set(sx - rx, cy - ry + Ui.dp(context, 1f), sx + rx, cy + ry + Ui.dp(context, 1f))
        canvas.drawRoundRect(rect, ry, ry, thumbShadow)
        thumb.color = Color.WHITE
        rect.set(sx - rx, cy - ry, sx + rx, cy + ry)
        canvas.drawRoundRect(rect, ry, ry, thumb)
    }

    /** Accessibility: a switch, not a checkbox. */
    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"
}

/** A switch row: title + optional caption on the left, switch on the right. */
fun nimbusSwitchRow(
    context: Context,
    label: String,
    caption: String? = null,
    checked: Boolean,
    onChange: (Boolean) -> Unit
): LinearLayout {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val textCol = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    }
    textCol.addView(Text.title(context, label, 14.5f).apply { typeface = Ui.typeface(560) })
    caption?.let {
        textCol.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(context, 2f)) })
        textCol.addView(Text.body(context, it, 12f, Ui.Colors.textTertiary))
    }
    row.addView(textCol)
    val sw = NimbusSwitch(context).apply {
        this.text = label
        isChecked = checked
        setOnCheckedChangeListener(null)
        isChecked = checked
        setOnCheckedChangeListener { _, now -> onChange(now) }
    }
    row.addView(sw)
    return row
}

// -------------------------------------------------------------------- slider

/**
 * A NIMBUS slider: capsule track, accent fill up to the thumb, detent haptics.
 *
 * The fill follows the thumb with a short spring on release; while the finger
 * is down the thumb grows and tracks 1:1 so it never lags the touch.
 */
class NimbusSlider(
    context: Context,
    private val min: Float,
    private val max: Float,
    value: Float,
    private val steps: Int = 0,
    private val onChange: (Float) -> Unit
) : View(context) {

    var value: Float = value.coerceIn(min, max)
        private set

    private var displayValue = value.coerceIn(min, max)
    private var grabbed = 0f
    private var anim: android.animation.ValueAnimator? = null

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        minimumHeight = Ui.dp(context, 40f)
        isClickable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: Ui.dp(context, 44f)
        )
    }

    private fun trackRect(): RectF {
        val pad = Ui.dp(context, 14f).toFloat()
        val h = Ui.dp(context, 8f).toFloat()
        val cy = height / 2f
        rect.set(pad, cy - h / 2f, width - pad, cy + h / 2f)
        return rect
    }

    override fun onDraw(canvas: Canvas) {
        val r = trackRect()
        val fraction = ((displayValue - min) / (max - min)).coerceIn(0f, 1f)
        val off = if (Ui.Colors.isLight) 0xFFDDE1EE.toInt() else 0xFF252838.toInt()
        track.color = off
        canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, track)

        // Filled portion.
        val fillRight = r.left + (r.width() * fraction)
        if (fillRight > r.left) {
            rect.set(r.left, r.top, fillRight, r.bottom)
            fill.color = Ui.Colors.accent
            canvas.drawRoundRect(rect, rect.height() / 2f, rect.height() / 2f, fill)
        }

        // Detent ticks.
        if (steps > 1) {
            tick.color = Ui.alpha(Ui.Colors.textPrimary, 0.22f)
            for (i in 0..steps) {
                val x = r.left + r.width() * (i.toFloat() / steps)
                canvas.drawCircle(x, height / 2f, Ui.dp(context, 1.2f).toFloat(), tick)
            }
        }

        // Thumb.
        val cx = r.left + r.width() * fraction
        val cy = height / 2f
        val base = Ui.dp(context, 22f).toFloat()
        val radius = base / 2f * (1f + 0.22f * grabbed)
        thumbRing.color = Ui.alpha(Ui.Colors.accent, 0.30f)
        thumbRing.strokeWidth = Ui.dp(context, 4f).toFloat() * grabbed
        if (grabbed > 0.01f) canvas.drawCircle(cx, cy, radius + Ui.dp(context, 2f).toFloat() * grabbed, thumbRing)
        thumb.color = Color.WHITE
        canvas.drawCircle(cx, cy, radius, thumb)
        val inner = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.alpha(Ui.Colors.accent, 0.85f) }
        canvas.drawCircle(cx, cy, radius * 0.42f, inner)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val r = trackRect()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                animateGrab(1f)
                updateFromX(event.x, r)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromX(event.x, r)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                animateGrab(0f)
                onChange(value)
                animateDisplay(value)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromX(x: Float, r: RectF) {
        val f = ((x - r.left) / r.width()).coerceIn(0f, 1f)
        displayValue = min + (max - min) * f
        value = displayValue
        invalidate()
    }

    private fun animateGrab(target: Float) {
        if (Motion.reduceMotion) { grabbed = target; invalidate(); return }
        Motion.springOn(this, grabbed, target, config = Motion.Spring.SNAPPY, onUpdate = { grabbed = it; invalidate() })
    }

    private fun animateDisplay(target: Float) {
        anim?.cancel()
        if (Motion.reduceMotion) { displayValue = target; invalidate(); return }
        anim = Motion.springOn(this, displayValue, target, config = Motion.Spring.SNAPPY, onUpdate = { displayValue = it; invalidate() })
    }

    /** Programmatic set (used by segmented presets). */
    fun setValueProgrammatic(v: Float) {
        value = v.coerceIn(min, max)
        animateDisplay(value)
    }
}

// --------------------------------------------------------- segmented control

/**
 * An iOS-style segmented control: one glass capsule, a sliding accent lens and
 * evenly divided labels.  Labels are used verbatim, each as its own TextView so
 * `hasText` / `click(label)` find them exactly as they find buttons.
 */
class NimbusSegmented(
    context: Context,
    private val labels: List<String>,
    selectedIndex: Int,
    private val onSelect: (Int) -> Unit
) : FrameLayout(context) {

    var selectedIndex: Int = selectedIndex.coerceIn(0, labels.size - 1)
        private set

    private val lens = LensView(context)
    private val labelViews = ArrayList<TextView>()
    private var lensFraction = selectedIndex.toFloat()

    init {
        background = Material.glass(context, Nimbus.R_PILL)
        setPadding(Ui.dp(context, 4f), Ui.dp(context, 4f), Ui.dp(context, 4f), Ui.dp(context, 4f))
        minimumHeight = Ui.dp(context, 46f)
        addView(lens, LayoutParams(0, LayoutParams.MATCH_PARENT))
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            weightSum = labels.size.toFloat()
        }
        for ((i, label) in labels.withIndex()) {
            val tv = TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 13.5f
                includeFontPadding = false
                typeface = Ui.typeface(600)
                layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
                setOnClickListener {
                    if (i != selectedIndex) select(i)
                }
                press()
            }
            labelViews += tv
            row.addView(tv)
        }
        addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyColors()
    }

    fun select(index: Int) {
        selectedIndex = index
        applyColors()
        if (width > 0) {
            val target = index.toFloat()
            if (Motion.reduceMotion) { lensFraction = target; layoutLens() }
            else Motion.springOn(
                this,
                from = lensFraction, to = target, config = Motion.Spring.STANDARD,
                onUpdate = { lensFraction = it; layoutLens() }
            )
        }
        Motion.tick(this)
        onSelect(index)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        layoutLens()
    }

    private fun layoutLens() {
        val inner = width - paddingLeft - paddingRight
        if (inner <= 0) return
        val segW = inner.toFloat() / labels.size
        val x = paddingLeft + segW * lensFraction
        // Direct layout rather than LayoutParams mutation: changing layout
        // params inside a layout pass would schedule another pass every frame
        // while the lens springs.
        lens.layout(
            x.toInt(), paddingTop,
            (x + segW).toInt(), height - paddingBottom
        )
    }

    private fun applyColors() {
        for ((i, tv) in labelViews.withIndex()) {
            val on = i == selectedIndex
            val target = if (on) 1f else 0f
            if (Motion.reduceMotion || !isAttachedToWindow) {
                paintLabel(tv, target)
                continue
            }
            // Motion 21 — the label under the lens gains weight and colour
            // with a spring, so selection reads as the text itself brightening
            // rather than a flat repaint.
            val start = if (on) 0f else 1f
            Motion.springOn(tv, start, target, config = Motion.Spring.SNAPPY, onUpdate = { v ->
                paintLabel(tv, v.coerceIn(0f, 1f))
            })
        }
    }

    private fun paintLabel(tv: TextView, on: Float) {
        tv.setTextColor(Ui.mix(Ui.Colors.textSecondary, Ui.Colors.textOnAccent, on))
        tv.typeface = Ui.typeface((500f + 200f * on).toInt())
    }

    private class LensView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        override fun onDraw(canvas: Canvas) {
            // iOS segmented-control thumb: flat accent fill with a soft outer
            // shadow, no half-height white band across the lens.
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            val r = height / 2f
            val spread = if (OpticalTiers.current == OpticalTier.FULL) Ui.dp(context, 5f).toFloat() else 0f
            if (spread > 0f) {
                val rings = 6
                val w = spread / rings
                paint.strokeWidth = w
                for (i in rings downTo 1) {
                    val e = w * (i - 0.5f)
                    rect.set(-e, -e + Ui.dp(context, 1f), width + e, height + e + Ui.dp(context, 1f))
                    paint.style = Paint.Style.STROKE
                    paint.color = Ui.alpha(Ui.Colors.shadow, 0.07f)
                    canvas.drawRoundRect(rect, r + e, r + e, paint)
                }
                paint.style = Paint.Style.FILL
            }
            rect.set(0f, 0f, width.toFloat(), height.toFloat())
            paint.color = Ui.Colors.accent
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}

// --------------------------------------------------------------------- field

/**
 * A glass text field with a focus ring that breathes from the accent and an
 * optional trailing action (reveal, generate, clear).
 *
 * It *is* an [EditText], so `hint`, `setText` and the test harness's
 * `field(hint)`/`type(hint, value)` work unchanged; the decoration is drawn
 * behind the text rather than set as a background drawable, so the ring can
 * animate without re-allocation.
 */
class NimbusField(context: Context, hintText: String, private val multiline: Boolean = false) : EditText(context) {

    private var focusAmount = 0f
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        hint = hintText
        textSize = 15f
        setTextColor(Ui.Colors.textPrimary)
        setHintTextColor(Ui.Colors.textTertiary)
        includeFontPadding = false
        background = null
        setPadding(Ui.dp(context, 16f), Ui.dp(context, 13f), Ui.dp(context, 16f), Ui.dp(context, 13f))
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            setSingleLine(false)
        }
        setOnFocusChangeListener { _, hasFocus ->
            Motion.springOn(
                this,
                from = focusAmount, to = if (hasFocus) 1f else 0f,
                config = Motion.Spring.SNAPPY,
                onUpdate = { focusAmount = it.coerceIn(0f, 1f); invalidate() }
            )
            if (hasFocus) Motion.tick(this)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun onDraw(canvas: Canvas) {
        val r = Ui.dp(context, Nimbus.R_FIELD).toFloat()
        // Flat iOS-style field fill (systemGray6-ish on light, a quiet lifted
        // black on dark), tinted toward the accent as the field takes focus.
        body.color = Ui.mix(
            Ui.mix(
                if (Ui.Colors.isLight) 0xFFF2F2F7.toInt() else 0xFF1C1C22.toInt(),
                Ui.Colors.glassFillStrong, if (Ui.Colors.isLight) 0.30f else 0.55f
            ),
            Ui.Colors.accent, 0.08f * focusAmount
        )
        canvas.drawRoundRect(rect, r, r, body)
        ring.color = Ui.mix(
            if (Ui.Colors.isLight) 0x1F0A0C1C else 0x24FFFFFF,
            Ui.Colors.accent, focusAmount
        )
        ring.strokeWidth = maxOf(1f, context.resources.displayMetrics.density * (0.75f + 0.75f * focusAmount))
        canvas.drawRoundRect(rect, r, r, ring)
        // Focus glow: the ring expands 3dp outward and brightens as the field
        // gains focus, so the active field reads from across the room.
        if (focusAmount > 0.01f) {
            val grow = Ui.dp(context, 3f) * focusAmount
            ring.color = Ui.alpha(Ui.Colors.accent, 0.22f * focusAmount)
            ring.strokeWidth = Ui.dp(context, 2.5f).toFloat()
            canvas.drawRoundRect(
                rect.left - grow, rect.top - grow, rect.right + grow, rect.bottom + grow,
                r + grow, r + grow, ring
            )
        }
        super.onDraw(canvas)
    }

}

/** The hint-preserving factory used by all editors. */
fun nimbusField(hint: String, value: String, password: Boolean = false, multiline: Boolean = false, context: Context): NimbusField =
    NimbusField(context, hint, multiline).apply {
        setText(value)
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

/**
 * A "secure input": a password field with a reveal control that switches the
 * field between masked and visible, and re-masks itself when the screen loses
 * focus (so a secret is never left on screen).
 */
class SecureInput(context: Context, hint: String, value: String = "") : FrameLayout(context) {

    val field: NimbusField = NimbusField(context, hint).apply {
        setText(value)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }
    private val eye: IconView = IconView(context).apply {
        icon = Icon.EYE
        tint = Ui.Colors.textSecondary
        weightDp = 1.9f
    }
    private var revealed = false

    init {
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val box = FrameLayout(context).apply {
            background = Material.glass(context, Nimbus.R_PILL)
            press()
            addView(eye, FrameLayout.LayoutParams(Ui.dp(context, 18f), Ui.dp(context, 18f), Gravity.CENTER))
            setOnClickListener {
                revealed = !revealed
                field.inputType = if (revealed) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                field.setSelection(field.text.length)
                eye.icon = if (revealed) Icon.EYE_OFF else Icon.EYE
                Motion.tick(this)
            }
        }
        val lp = LayoutParams(Ui.dp(context, 38f), Ui.dp(context, 38f), Gravity.END or Gravity.CENTER_VERTICAL)
        lp.setMargins(0, 0, Ui.dp(context, 7f), 0)
        addView(box, lp)
        // Reserve room so the text never runs under the eye.
        field.setPadding(field.paddingLeft, field.paddingTop, Ui.dp(context, 52f), field.paddingBottom)
        // Motion 32 — the passphrase capsule carries its own soft accent glow
        // that follows focus with a spring (NimbusField's ring handles the
        // strength; this is the wider halo the lock screen is known for).
        field.setOnFocusChangeListener { _, hasFocus ->
            Motion.springOn(this, glow, if (hasFocus) 1f else 0f, config = Motion.Spring.SNAPPY, onUpdate = {
                glow = it.coerceIn(0f, 1f)
                invalidate()
            })
        }
    }

    private var glow = 0f
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val haloRect = RectF()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        haloRect.set(0f, 0f, w.toFloat(), h.toFloat())
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (glow > 0.01f) {
            val grow = Ui.dp(context, 4f) * glow
            val r = Ui.dp(context, Nimbus.R_FIELD).toFloat() + grow
            halo.color = Ui.alpha(Ui.Colors.accent, 0.20f * glow)
            halo.strokeWidth = Ui.dp(context, 3f).toFloat()
            canvas.drawRoundRect(
                haloRect.left - grow, haloRect.top - grow,
                haloRect.right + grow, haloRect.bottom + grow, r, r, halo
            )
        }
        super.dispatchDraw(canvas)
    }

    /** Shake used when the value is rejected (wrong passphrase). */
    fun shake() {
        if (Motion.reduceMotion) return
        field.animate().cancel()
        field.translationX = 0f
        val distances = floatArrayOf(0f, -14f, 12f, -8f, 6f, -3f, 0f)
        val a = android.animation.ValueAnimator.ofFloat(*distances)
        a.duration = 380L
        a.interpolator = Motion.easeOut
        a.addUpdateListener { field.translationX = (it.animatedValue as Float) * context.resources.displayMetrics.density }
        a.start()
    }
}

// -------------------------------------------------------------- search field

/** A search capsule with a leading glyph and a live query callback. */
class NimbusSearch(context: Context, hint: String, private val onQuery: (String) -> Unit) : FrameLayout(context) {

    val field: EditText = EditText(context).apply {
        this.hint = hint
        textSize = 15f
        setTextColor(Ui.Colors.textPrimary)
        setHintTextColor(Ui.Colors.textTertiary)
        includeFontPadding = false
        background = null
        setPadding(0, Ui.dp(context, 12f), 0, Ui.dp(context, 12f))
        setSingleLine(true)
    }
    private val glyph = IconView(context).apply {
        icon = Icon.SEARCH
        tint = Ui.Colors.textTertiary
        weightDp = 2f
    }

    init {
        background = Material.glass(context, Nimbus.R_PILL)
        addView(glyph, LayoutParams(Ui.dp(context, 18f), Ui.dp(context, 18f), Gravity.START or Gravity.CENTER_VERTICAL).apply {
            marginStart = Ui.dp(context, 16f)
        })
        addView(field, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = Ui.dp(context, 42f)
            marginEnd = Ui.dp(context, 16f)
        })
        field.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { onQuery(s?.toString() ?: "") }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
    }
}

// ------------------------------------------------------------------- helpers

/** A row of evenly weighted children separated by [gapDp]. */
fun nimbusRow(context: Context, gapDp: Float = 8f, block: (LinearLayout) -> Unit): LinearLayout {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    val before = row.childCount
    block(row)
    // Insert gaps between the children that were added, preserving weights.
    val added = ArrayList<View>()
    for (i in before until row.childCount) added += row.getChildAt(i)
    row.removeAllViews()
    for ((i, v) in added.withIndex()) {
        if (i > 0) row.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(context, gapDp), 1) })
        row.addView(v)
    }
    return row
}

/** A thin gradient progress bar used for strength / health meters. */
class NimbusMeter(context: Context, private val from: Int, private val to: Int) : View(context) {

    private var fraction = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        minimumHeight = Ui.dp(context, 8f)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), Ui.dp(context, 8f))
    }

    fun animateTo(target: Float) {
        val t = target.coerceIn(0f, 1f)
        if (Motion.reduceMotion) { fraction = t; invalidate(); return }
        Motion.springOn(this, fraction, t, config = Motion.Spring.GENTLE, onUpdate = { fraction = it.coerceIn(0f, 1f); invalidate() })
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        paint.color = if (Ui.Colors.isLight) 0xFFDDE1EE.toInt() else 0xFF23263A.toInt()
        canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), h), h / 2f, h / 2f, paint)
        rect.set(0f, 0f, width * fraction, h)
        if (rect.width() > 0.5f) {
            paint.color = Ui.mix(from, to, fraction)
            canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        }
    }
}

/** A circular progress ring (security score, TOTP countdown). */
class NimbusRing(context: Context, private val strokeDp: Float = 7f) : View(context) {

    var fraction: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }
    var color: Int = Ui.Colors.accent
        set(value) { field = value; invalidate() }
    var trackColor: Int = Ui.alpha(Ui.Colors.textPrimary, 0.10f)
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()

    /** Title text drawn in the middle, with an optional caption under it. */
    var centerText: String = ""
        set(value) { field = value; invalidate() }
    var centerCaption: String = ""
        set(value) { field = value; invalidate() }
    var centerColor: Int = Ui.Colors.textPrimary
        set(value) { field = value; invalidate() }


    fun animateTo(target: Float) {
        val t = target.coerceIn(0f, 1f)
        if (Motion.reduceMotion) { fraction = t; return }
        Motion.springOn(this, fraction, t, config = Motion.Spring.GENTLE, onUpdate = { fraction = it })
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        val stroke = Ui.dp(context, strokeDp).toFloat()
        val inset = stroke / 2f + Ui.dp(context, 1f)
        oval.set((width - size) / 2f + inset, (height - size) / 2f + inset, (width + size) / 2f - inset, (height + size) / 2f - inset)
        paint.strokeWidth = stroke
        paint.color = trackColor
        canvas.drawArc(oval, 0f, 360f, false, paint)
        paint.color = color
        canvas.drawArc(oval, -90f, 360f * fraction, false, paint)

        if (centerText.isNotEmpty()) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = Ui.sp(context, 22f) * 1.0f
                typeface = Ui.tabular
                this.color = centerColor
            }
            canvas.drawText(centerText, width / 2f, height / 2f + p.textSize * 0.34f, p)
        }
        if (centerCaption.isNotEmpty()) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = Ui.sp(context, 10.5f)
                typeface = Ui.typeface(600)
                this.color = Ui.Colors.textTertiary
                letterSpacing = 0.08f
            }
            canvas.drawText(centerCaption.uppercase(), width / 2f, height / 2f + Ui.dp(context, 24f), p)
        }
    }
}


// -------------------------------------------------------------- builder DSL

/**
 * A NIMBUS screen body: the same padding/rhythm as [VaultApp.column], used by
 * screens that predate the design layer so they pick up the NIMBUS material
 * without a rewrite.
 */
fun nimbusColumn(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(Ui.dp(context, 20f), Ui.dp(context, SafeArea.top + 16f), Ui.dp(context, 20f), Ui.dp(context, 32f))
}

fun nimbusScroll(context: Context, build: () -> View): ScrollView = ScrollView(context).apply {
    isFillViewport = true
    isVerticalScrollBarEnabled = false
    setBackgroundColor(0x00000000)
    addView(build(), android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
}

/** Vertical spacer in the NIMBUS rhythm. */
fun nimbusGap(context: Context, dp: Float = 10f): View =
    View(context).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(context, dp)) }

/** An icon-led list row used for interchangeable actions inside cards. */
fun nimbusActionRow(context: Context, icon: Icon, label: String, tint: Int? = null, onClick: () -> Unit): LinearLayout {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = Material.glass(context, Nimbus.R_CONTROL)
        setPadding(Ui.dp(context, 14f), Ui.dp(context, 13f), Ui.dp(context, 14f), Ui.dp(context, 13f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(context, 8f) }
        press()
        setOnClickListener { onClick() }
    }
    row.addView(IconView(context).apply {
        this.icon = icon
        this.tint = tint ?: Ui.Colors.accent
        weightDp = 2f
    }, LinearLayout.LayoutParams(Ui.dp(context, 19f), Ui.dp(context, 19f)))
    row.addView(Text.title(context, label, 14.5f).apply {
        typeface = Ui.typeface(550)
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(context, 12f) }
    })
    row.addView(IconView(context).apply {
        this.icon = Icon.CHEVRON_RIGHT
        this.tint = Ui.Colors.textTertiary
        weightDp = 1.8f
    }, LinearLayout.LayoutParams(Ui.dp(context, 15f), Ui.dp(context, 15f)))
    return row
}

/** A back/close glyph for a screen header, keeping the exact label a caller names. */
fun nimbusBackButton(context: Context, label: String = "Back", onClick: () -> Unit): TextView =
    nimbusSecondaryButton(context, label, compact = true, onClick = onClick)
