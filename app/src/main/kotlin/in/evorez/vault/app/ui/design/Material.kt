package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.Ui

/**
 * NIMBUS optical materials.
 *
 * The look is an iOS-style grouped surface, not a chrome "glass slab":
 *
 *  - a **flat, uniform fill** (no diagonal gradient, no white band across the
 *    top of the card — that band was the visible "reflection" seam);
 *  - a **hairline border** (≈0.5–1dp at ~10 % white / 7 % black);
 *  - a **soft outer drop shadow** painted *outside* the surface bounds with a
 *    stack of concentric strokes so it falls off gradually.  It never bleeds
 *    into the card body (which is translucent, so any in-bounds "shadow" layer
 *    showed through as a dark slab).
 *
 * Three optical tiers still degrade the cost:
 *
 *  - [OpticalTier.FULL]      flat fill + hairline + soft outer shadow.
 *  - [OpticalTier.BALANCED]  flat fill + hairline, no shadow.
 *  - [OpticalTier.LITE]      flat fill (opaque-ish), no border, no shadow.
 */
object Material {

    /**
     * A grouped surface: flat fill, hairline border and (FULL tier) a soft
     * outer shadow.  [strong] is the brighter fill used by the floating
     * navigation bar and sheets; [elevated] adds the deeper shadow and is only
     * honoured on the FULL tier.
     */
    fun glass(
        context: Context,
        radiusDp: Float = Nimbus.R_CARD,
        strong: Boolean = false,
        elevated: Boolean = false,
        fillOverride: Int? = null,
        strokeOverride: Int? = null
    ): Drawable {
        val fill = fillOverride ?: if (strong) Ui.Colors.glassFillStrong else Ui.Colors.glassFill
        val stroke = strokeOverride ?: if (strong) Ui.Colors.glassStrokeStrong else Ui.Colors.glassStroke
        val tier = OpticalTiers.current
        val r = Ui.dp(context, radiusDp).toFloat()
        if (tier == OpticalTier.LITE) {
            return SurfaceDrawable(
                radius = r,
                fill = fill,
                strokeWidth = 0f,
                stroke = 0,
                shadowSpread = 0f,
                shadowOffsetY = 0f,
                shadowColor = 0
            )
        }
        val shadowSpread = if (tier == OpticalTier.FULL && elevated) Ui.dp(context, 9f).toFloat() else 0f
        val shadowOffset = if (shadowSpread > 0f) Ui.dp(context, 3f).toFloat() else 0f
        val shadowAlpha = if (Ui.Colors.isLight) 0.16f else 0.42f
        return SurfaceDrawable(
            radius = r,
            fill = fill,
            strokeWidth = hairline(context),
            stroke = stroke,
            shadowSpread = shadowSpread,
            shadowOffsetY = shadowOffset,
            shadowColor = Ui.alpha(Ui.Colors.shadow, shadowAlpha)
        )
    }

    /**
     * Accent-tinted surface: active tab lens, primary buttons, FAB, chips.
     * A flat iOS-style fill with a hairline edge — no specular half-band.
     */
    fun accent(
        context: Context,
        radiusDp: Float = Nimbus.R_PILL,
        strength: Float = 1f,
        glow: Boolean = false
    ): Drawable {
        val r = Ui.dp(context, radiusDp).toFloat()
        val base = Ui.Colors.accent
        val tier = OpticalTiers.current
        val fill = if (tier == OpticalTier.LITE) Ui.mix(base, Ui.Colors.surface, 0.12f) else base
        val stroke = Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.30f else 0.16f)
        val spread = if (glow && tier == OpticalTier.FULL) Ui.dp(context, 8f).toFloat() else 0f
        val shadowColor = if (spread > 0f) {
            Ui.alpha(if (Ui.Colors.isLight) 0xFF0A0C1C.toInt() else Color.BLACK, if (Ui.Colors.isLight) 0.20f else 0.40f)
        } else 0
        return SurfaceDrawable(
            radius = r,
            fill = fill,
            strokeWidth = if (tier == OpticalTier.LITE) 0f else hairline(context),
            stroke = if (tier == OpticalTier.LITE) 0 else stroke,
            shadowSpread = spread,
            shadowOffsetY = if (spread > 0f) Ui.dp(context, 3f).toFloat() else 0f,
            shadowColor = shadowColor
        )
    }

    /** Opaque sheet / popover surface with the largest radius, a hairline and a soft shadow. */
    fun sheet(context: Context, radiusDp: Float = Nimbus.R_SHEET): Drawable {
        val fill = Ui.Colors.surfaceElevated
        val r = Ui.dp(context, radiusDp).toFloat()
        val tier = OpticalTiers.current
        val shadowSpread = if (tier == OpticalTier.FULL) Ui.dp(context, 14f).toFloat() else 0f
        return SurfaceDrawable(
            radius = r,
            fill = fill,
            strokeWidth = if (tier == OpticalTier.LITE) 0f else hairline(context),
            stroke = if (tier == OpticalTier.LITE) 0 else Ui.Colors.glassStrokeStrong,
            shadowSpread = shadowSpread,
            shadowOffsetY = if (shadowSpread > 0f) Ui.dp(context, 2f).toFloat() else 0f,
            shadowColor = if (shadowSpread > 0f) Ui.alpha(Ui.Colors.shadow, if (Ui.Colors.isLight) 0.18f else 0.46f) else 0
        )
    }

    /** Hairline separator. */
    fun divider(context: Context): Drawable =
        Ui.rounded(Ui.Colors.divider, Ui.dp(context, 0.5f))

    /**
     * A rounded tinted plate behind a glyph (icon tile).  Flat fill, hairline
     * edge — the old TL_BR gradient read as a plastic bead.
     */
    fun plate(context: Context, tint: Int, sizeDp: Float, radiusDp: Float = sizeDp / 2f): Drawable {
        val r = Ui.dp(context, radiusDp).toFloat()
        // iOS app-icon tile: one flat tint (the old TL_BR gradient read as a
        // plastic bead) with an optional hairline so it stays crisp on light.
        return SurfaceDrawable(
            radius = r,
            fill = tint,
            strokeWidth = if (OpticalTiers.current == OpticalTier.LITE) 0f else hairline(context),
            stroke = if (OpticalTiers.current == OpticalTier.LITE) 0 else Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.22f else 0.08f),
            shadowSpread = 0f,
            shadowOffsetY = 0f,
            shadowColor = 0
        )
    }

    /** 0.5dp on low-density screens, 1px-ish hairline above. */
    private fun hairline(context: Context): Float =
        maxOf(1f, context.resources.displayMetrics.density * 0.5f)

    /**
     * Paints a soft iOS-style outer shadow around a rounded rect.
     *
     * The shadow is a stack of concentric rounded-rect strokes expanding
     * outward from the body edge, each a fraction of [color]'s alpha so the
     * stack compounds into a smooth falloff.  No RenderEffect, no bitmap, no
     * software layer — eight round-rect strokes cost microseconds and read as
     * a real blurred shadow at phone sizes.
     *
     * The caller's canvas must not be clipped to the body bounds (parents that
     * host elevated surfaces set `clipToPadding = false` so the shadow can
     * spill into the gutter).
     */
    fun drawSoftShadow(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        spread: Float,
        offsetY: Float,
        color: Int,
        rings: Int = 8
    ) {
        if (spread <= 0f || rings <= 0) return
        val a = Color.alpha(color)
        if (a <= 0) return
        shadowPaint.strokeWidth = spread / rings
        shadowPaint.color = color
        shadowPaint.alpha = (a * 2f / rings).toInt().coerceIn(1, 255)
        for (i in rings downTo 1) {
            val e = (spread / rings) * (i - 0.5f)
            canvas.drawRoundRect(
                left - e, top - e + offsetY, right + e, bottom + e + offsetY,
                radius + e, radius + e, shadowPaint
            )
        }
    }

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
}

/**
 * The NIMBUS surface drawable.
 *
 * Draws, per frame, in this order:
 *  1. the soft outer shadow — [shadowSpread] px of concentric rounded-rect
 *     strokes that expand outward from the body edge, shifted down by
 *     [shadowOffsetY], each a small fraction of [shadowColor]'s alpha so the
 *     stack accumulates into a smooth falloff (a poor-man's blur with no
 *     RenderEffect, no bitmap and no software layer);
 *  2. the flat body fill;
 *  3. the hairline border.
 *
 * The shadow is deliberately painted **outside** the bounds: the body fill is
 * translucent, so anything painted under it showed through.  Ancestor layouts
 * (the screen column, the shell frame) clip only to their *own* bounds, so a
 * shadow a few dp wide around a card inside the 20dp gutter renders in full.
 *
 * The drawable also publishes a rounded [Outline], so views that set an
 * elevation get the same silhouette for the hardware shadow.
 */
class SurfaceDrawable(
    radius: Float,
    private val fill: Int,
    private val strokeWidth: Float,
    private val stroke: Int,
    private val shadowSpread: Float,
    private val shadowOffsetY: Float,
    private val shadowColor: Int
) : Drawable() {

    private val radiusPx: Float = radius
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val outline = Outline()

    private val shadowRings = if (shadowSpread > 0f) 8 else 0
    private var alphaScale = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val r = minOf(radiusPx, minOf(b.width(), b.height()) / 2f)

        // 1. Soft outer shadow: rings expand away from the body edge, so the
        //    shadow only ever appears outside the surface.
        if (shadowRings > 0 && Color.alpha(shadowColor) > 0) {
            Material.drawSoftShadow(
                canvas, b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
                r, shadowSpread, shadowOffsetY,
                Color.argb((Color.alpha(shadowColor) * alphaScale / 255), Color.red(shadowColor), Color.green(shadowColor), Color.blue(shadowColor)),
                shadowRings
            )
        }

        // 2. Flat body.
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        fillPaint.color = fill
        fillPaint.alpha = Color.alpha(fill) * alphaScale / 255
        canvas.drawRoundRect(rect, r, r, fillPaint)

        // 3. Hairline border (inside the bounds so it never clips away).
        if (strokeWidth > 0f) {
            val half = strokeWidth / 2f
            rect.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
            strokePaint.color = stroke
            strokePaint.alpha = Color.alpha(stroke) * alphaScale / 255
            strokePaint.strokeWidth = strokeWidth
            canvas.drawRoundRect(rect, maxOf(0f, r - half), maxOf(0f, r - half), strokePaint)
        }
    }

    override fun getAlpha(): Int = alphaScale

    override fun setAlpha(alpha: Int) {
        alphaScale = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getOutline(outline: Outline) {
        val b = bounds
        if (b.isEmpty) return
        if (Build.VERSION.SDK_INT >= 21) {
            val r = minOf(radiusPx, minOf(b.width(), b.height()) / 2f)
            outline.setRoundRect(b.left, b.top, b.right, b.bottom, r)
        }
    }

    override fun getPadding(padding: Rect): Boolean {
        // Nothing is reserved for the shadow: it is allowed to overlap the
        // gutter around the surface (that is what makes it read as a shadow).
        padding.set(0, 0, 0, 0)
        return false
    }
}

/**
 * The optical tier the device can afford.
 *
 * Detection is deliberately cheap and synchronous: it reads device RAM, the
 * API level and the AMOLED/light flags once at Activity start, never on the
 * frame path.  [OpticalTier.FULL] is not reserved for "fast" phones only —
 * modern mid-range devices render it at 60fps comfortably because no layer
 * needs a RenderEffect or a per-frame bitmap.
 */
enum class OpticalTier { FULL, BALANCED, LITE }

object OpticalTiers {

    @Volatile
    var current: OpticalTier = OpticalTier.FULL
        private set

    /** 0 = decide automatically, 1 = FULL, 2 = BALANCED, 3 = LITE. */
    @Volatile
    var override: Int = 0

    /** Set once by the Activity after reading the device profile. */
    fun detect(context: Context, totalRamBytes: Long, lowRam: Boolean, apiLevel: Int) {
        val auto = when {
            lowRam -> OpticalTier.LITE
            totalRamBytes < 2L * 1024 * 1024 * 1024 -> OpticalTier.BALANCED
            apiLevel < 29 -> OpticalTier.BALANCED
            else -> OpticalTier.FULL
        }
        current = when (override) {
            1 -> OpticalTier.FULL
            2 -> OpticalTier.BALANCED
            3 -> OpticalTier.LITE
            else -> auto
        }
    }
}
