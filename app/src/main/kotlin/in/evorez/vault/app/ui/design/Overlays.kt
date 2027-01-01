package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.Text
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.alpha
import `in`.evorez.vault.app.ui.press

/**
 * NIMBUS overlay layer: the presentation context that sits above a screen's
 * content (but below the system bars' insets) and hosts sheets, dialogs,
 * context menus and transient pills.
 *
 * A screen root is a [NimbusHost]: a FrameLayout whose first child is the
 * screen content and whose second child is always this layer.  Overlays are
 * added/removed here, so a screen's own view tree is never touched by a
 * presentation and a lock/render tears everything down with the host.
 */
class NimbusOverlay(context: Context) : FrameLayout(context) {

    private val scrim = View(context).apply {
        background = ColorDrawable(Ui.Colors.scrim)
        alpha = 0f
        visibility = GONE
        isClickable = true
    }
    private var current: View? = null
    private var dismissOnScrim = true

    init {
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scrim.setOnClickListener { if (dismissOnScrim) dismiss() }
    }

    val hasOverlay: Boolean get() = current != null

    /** Set by the host so the shell can rotate the FAB while a sheet is open. */
    var sheetOpenNotification: ((Boolean) -> Unit)? = null

    private fun fadeScrim(on: Boolean) {
        scrim.visibility = View.VISIBLE
        if (Motion.reduceMotion) {
            scrim.alpha = if (on) 1f else 0f
            if (!on) scrim.visibility = GONE
            return
        }
        scrim.animate().cancel()
        scrim.animate().alpha(if (on) 1f else 0f).setDuration(if (on) 260L else 180L)
            .setInterpolator(Motion.easeOut)
            .withEndAction { if (!on) scrim.visibility = GONE }
            .start()
    }

    /**
     * Presents [view] as a bottom sheet; [view] slides up and can be dragged
     * down.  If the content is taller than the sheet's maximum height it
     * becomes scrollable instead of being clipped.
     */
    fun presentSheet(
        view: View,
        maxHeightFraction: Float = 0.86f,
        scrimDismiss: Boolean = true,
        origin: View? = null
    ) {
        dismissImmediate()
        dismissOnScrim = scrimDismiss
        val body: View = if (view.parent != null) view else view
        val sheetWrap = SheetWrap(context).apply {
            val scroller = ScrollView(context).apply {
                isFillViewport = false
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
            addView(scroller, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val lp = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        addView(sheetWrap, lp)
        current = sheetWrap
        fadeScrim(true)
        sheetOpenNotification?.invoke(true)
        sheetWrap.maxSheetHeight = (resources.displayMetrics.heightPixels * maxHeightFraction).toInt()
        sheetWrap.post {
            if (Motion.reduceMotion) { sheetWrap.translationY = 0f; sheetWrap.scaleX = 1f; return@post }
            // The sheet grows out of the FAB (or the screen's bottom corner):
            // it starts small and near the anchor, then expands to full width.
            sheetWrap.translationY = sheetWrap.height.toFloat()
            if (origin != null) {
                sheetWrap.pivotX = origin.left + origin.width / 2f
                sheetWrap.pivotY = origin.top + origin.height / 2f
                sheetWrap.scaleX = 0.42f
                sheetWrap.scaleY = 0.42f
            }
            Motion.spring(0f, 1f, config = Motion.Spring.STANDARD, onUpdate = { raw ->
                val p = raw.coerceIn(0f, 1.0f)
                sheetWrap.translationY = sheetWrap.height * (1f - p)
                if (origin != null) {
                    val s = 0.42f + (1f - 0.35f) * p
                    sheetWrap.scaleX = s
                    sheetWrap.scaleY = s
                }
            })
        }
    }

    /** Presents [view] as a centred dialog that springs up from 0.94. */
    fun presentDialog(view: View, scrimDismiss: Boolean = true, widthFraction: Float = 0.88f) {
        dismissImmediate()
        dismissOnScrim = scrimDismiss
        val wrap = FrameLayout(context).apply {
            addView(view)
        }
        val lp = LayoutParams(
            (resources.displayMetrics.widthPixels * widthFraction).toInt(),
            LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        addView(wrap, lp)
        current = wrap
        fadeScrim(true)
        if (Motion.reduceMotion) return
        wrap.scaleX = 0.94f; wrap.scaleY = 0.94f; wrap.alpha = 0f
        Motion.spring(0f, 1f, config = Motion.Spring.BOUNCY, onUpdate = { p ->
            wrap.scaleX = 0.94f + 0.06f * p
            wrap.scaleY = 0.94f + 0.06f * p
            wrap.alpha = p.coerceIn(0f, 1f)
        })
    }

    /** Presents [view] anchored near the bottom-start, as a context menu. */
    fun presentMenu(view: View, anchor: View? = null) {
        dismissImmediate()
        dismissOnScrim = true
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        addView(view, lp)
        current = view
        fadeScrim(true)
        if (Motion.reduceMotion) return
        // The menu scales out of its anchor: the pivot is placed where the
        // anchor sits inside the overlay, so the card appears to grow from the
        // control that summoned it.  Without an anchor it scales from centre.
        view.post {
            anchor?.let { a ->
                val loc = IntArray(2)
                val aloc = IntArray(2)
                getLocationInWindow(loc)
                a.getLocationInWindow(aloc)
                val cx = aloc[0] - loc[0] + a.width / 2f - view.left
                val cy = aloc[1] - loc[1] + a.height / 2f - view.top
                view.pivotX = cx.coerceIn(0f, view.width.toFloat())
                view.pivotY = cy.coerceIn(0f, view.height.toFloat())
            }
        }
        view.scaleX = 0.86f; view.scaleY = 0.86f; view.alpha = 0f
        Motion.spring(0f, 1f, config = Motion.Spring.BOUNCY, onUpdate = { p ->
            view.scaleX = 0.86f + 0.14f * p
            view.scaleY = 0.86f + 0.14f * p
            view.alpha = p.coerceIn(0f, 1f)
        })
    }

    /**
     * Motion 28 + 29 — a copy-confirmation pill that slides up from the bottom,
     * shows a live countdown of the clipboard guard, then fades out.  Built
     * here (not by the caller) so every screen gets the same pill.
     */
    fun presentCountdownPill(message: String, seconds: Int) {
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material.sheet(context, Nimbus.R_PILL)
            elevation = Ui.dp(context, 8f).toFloat()
            setPadding(Ui.dp(context, 18f), Ui.dp(context, 12f), Ui.dp(context, 18f), Ui.dp(context, 12f))
        }
        pill.addView(TextView(context).apply {
            text = message
            textSize = 14f
            setTextColor(Ui.Colors.textPrimary)
            typeface = Ui.typeface(600)
            includeFontPadding = false
        })
        val count = TextView(context).apply {
            text = " ${seconds}s"
            textSize = 14f
            setTextColor(Ui.Colors.accent)
            typeface = Ui.typeface(600)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = Ui.dp(context, 6f) }
        }
        pill.addView(count)
        presentPill(pill)
        // Animate the countdown text in lock-step with the guard.
        val total = seconds.coerceAtLeast(1)
        for (i in 1..total) {
            pill.postDelayed({
                if (pill.parent == null) return@postDelayed
                count.text = " ${(total - i).coerceAtLeast(0)}s"
            }, i * 1000L)
        }
    }

    /**
     * Motion 43 + 44 — theme switch and accent change crossfade instead of
     * hard-cutting: the backdrop's last two colours are captured and a light
     * wash of the *old* accent fades out over the whole overlay while the new
     * palette settles in, so the change reads as a ripple outward from the
     * control rather than a flash.
     */
    fun rippleFromChange(previousAccent: Int) {
        if (Motion.reduceMotion) return
        val wash = View(context).apply {
            background = ColorDrawable(Ui.alpha(previousAccent, 0.20f))
            isClickable = false
        }
        addView(wash, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wash.alpha = 1f
        wash.animate().alpha(0f).setDuration(320L).setInterpolator(Motion.easeOut)
            .withEndAction { if (wash.parent === this@NimbusOverlay) removeView(wash) }.start()
    }

    /** A transient pill (copy confirmation, toast replacement) at the bottom. */
    fun presentPill(view: View) {
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = Ui.dp(context, 108f)
        addView(view, lp)
        if (Motion.reduceMotion) {
            postDelayed({ if (view.parent === this) removeView(view) }, 1800L)
            return
        }
        view.translationY = Ui.dp(context, 24f).toFloat()
        view.alpha = 0f
        Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { p ->
            view.translationY = Ui.dp(context, 24f) * (1f - p)
            view.alpha = p.coerceIn(0f, 1f)
        })
        postDelayed({
            if (view.parent !== this) return@postDelayed
            view.animate().alpha(0f).translationY(Ui.dp(context, 16f).toFloat())
                .setDuration(180L).setInterpolator(Motion.easeOut)
                .withEndAction { if (view.parent === this) removeView(view) }.start()
        }, 1700L)
    }

    /** Dismisses whatever is presented, playing the reverse motion. */
    fun dismiss(onDone: (() -> Unit)? = null) {
        val view = current
        if (view == null) { onDone?.invoke(); return }
        current = null
        sheetOpenNotification?.invoke(false)
        if (Motion.reduceMotion || view !is SheetWrap) {
            removeView(view)
            fadeScrim(false)
            onDone?.invoke()
            return
        }
        view.animate().translationY(view.height.toFloat()).setDuration(180L)
            .setInterpolator(Motion.easeOut)
            .withEndAction {
                removeView(view)
                fadeScrim(false)
                onDone?.invoke()
            }.start()
    }

    /** Removes every overlay instantly (used when the host screen is replaced). */
    fun dismissImmediate() {
        current?.let { if (it.parent === this) removeView(it) }
        if (current != null) sheetOpenNotification?.invoke(false)
        current = null
        scrim.animate().cancel()
        scrim.alpha = 0f
        scrim.visibility = View.GONE
    }

    private inner class SheetWrap(c: Context) : FrameLayout(c) {
        var maxSheetHeight = Int.MAX_VALUE
        private val dragHandle = View(c).apply {
            background = NimbusShapeDrawable(Ui.alpha(Ui.Colors.textPrimary, 0.28f), 2f)
            layoutParams = LayoutParams(Ui.dp(c, 38f), Ui.dp(c, 5f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = Ui.dp(c, 9f)
            }
        }
        private var downY = 0f
        private var dragging = false

        init {
            background = Material.sheet(c, Nimbus.R_SHEET)
            clipToOutline = false
            // The drag handle sits above the sheet content.
            addView(dragHandle)
            setPadding(0, Ui.dp(c, 6f), 0, 0)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val h = MeasureSpec.makeMeasureSpec(maxSheetHeight, MeasureSpec.AT_MOST)
            super.onMeasure(widthMeasureSpec, h)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            // Let the scroll view inside handle drags on content; only the
            // handle area at the very top drags the sheet itself.
            return super.dispatchTouchEvent(ev)
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                downY = event.y
                dragging = event.y < Ui.dp(context, 44f)
                return false
            }
            return dragging
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.y
                    dragging = event.y < Ui.dp(context, 44f)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        translationY = maxOf(0f, event.y - downY)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        if (translationY > height * 0.28f) {
                            (parent as? NimbusOverlay)?.dismiss()
                        } else {
                            Motion.spring(translationY, 0f, config = Motion.Spring.SNAPPY, onUpdate = { translationY = it })
                        }
                    }
                    dragging = false
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}

/** A rounded-rect drawable that paints in one colour at a given dp radius. */
class NimbusShapeDrawable(private val color: Int, private val radiusDp: Float) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    override fun draw(canvas: Canvas) {
        rect.set(bounds)
        paint.color = color
        canvas.drawRoundRect(rect, radiusDp * 3f, radiusDp * 3f, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

/** The NIMBUS overlay layer of the screen currently hosted by [app]. */
fun overlayOf(app: `in`.evorez.vault.app.ui.VaultApp): NimbusOverlay? = app.overlayLayer()

/**
 * The NIMBUS host: the aurora backdrop, the screen content and the overlay
 * layer stacked in one subtree.
 *
 * `content` is what [VaultApp.render] clears and rebuilds; the backdrop and
 * the overlay layer belong to the host and survive a screen change, so the
 * aurora never flickers and an open sheet is dismissed cleanly by the next
 * render rather than being orphaned.
 */
class NimbusHost(context: Context) : FrameLayout(context) {

    val backdrop = AuroraView(context)
    val content = FrameLayout(context)
    val overlay = NimbusOverlay(context)

    init {
        setBackgroundColor(Ui.Colors.background)
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Motion 42 — feed every touch on the content layer to the backdrop so
        // the glass specular highlight follows the finger.  Observational only:
        // the listener always returns false and never consumes a touch.
        content.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE ->
                    backdrop.onTouchAt(e.rawX, e.rawY)
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    backdrop.onTouchEnded()
            }
            false
        }
        // While a sheet is open the shell's FAB rotates 45 degrees; closing it
        // rotates back.  Kept here so every sheet gets the behaviour.
        overlay.sheetOpenNotification = { open ->
            runCatching { `in`.evorez.vault.app.ui.rotateFab(open) }
        }
    }

    /** Pops one overlay; returns false when there was nothing to pop. */
    fun handleBack(): Boolean {
        if (!overlay.hasOverlay) return false
        overlay.dismiss()
        return true
    }
}

/** The standard bottom-sheet body: a title, optional subtitle and content. */
fun nimbusSheetBody(context: Context, title: String, subtitle: String? = null, block: (LinearLayout) -> Unit): LinearLayout =
    LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(context, 20f), Ui.dp(context, 30f), Ui.dp(context, 20f), Ui.dp(context, 24f))
        addView(Text.title(context, title, 22f))
        subtitle?.let {
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(context, 4f)) })
            addView(Text.body(context, it, 13f, Ui.Colors.textTertiary))
        }
        addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(context, 14f)) })
        block(this)
    }

/** A scrollable sheet body when the content can exceed the sheet height. */
fun nimbusScrollableSheet(context: Context, build: () -> View): ScrollView =
    ScrollView(context).apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        addView(build())
    }

/**
 * A compact menu card for [VaultApp.showContextMenu] and other anchored
 * presentations: a title label above a stack of rows.
 */
fun nimbusCardScreen(context: Context, title: String, block: (LinearLayout) -> Unit): LinearLayout =
    nimbusMenuSurface(context) { col ->
        if (title.isNotEmpty()) {
            col.addView(Text.label(context, title).also {
                (it.layoutParams as? LinearLayout.LayoutParams)?.setMargins(Ui.dp(context, 16f), Ui.dp(context, 12f), Ui.dp(context, 16f), Ui.dp(context, 6f))
            })
        }
        block(col)
        col.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(context, 6f)) })
    }

private fun nimbusMenuSurface(context: Context, block: (LinearLayout) -> Unit): LinearLayout {
    val col = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = Material.sheet(context, Nimbus.R_PANEL)
        minimumWidth = Ui.dp(context, 240f)
        setPadding(Ui.dp(context, 4f), Ui.dp(context, 2f), Ui.dp(context, 4f), Ui.dp(context, 2f))
        clipToOutline = false
    }
    block(col)
    return col
}
