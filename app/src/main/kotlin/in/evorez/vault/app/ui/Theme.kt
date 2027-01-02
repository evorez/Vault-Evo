package `in`.evorez.vault.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.widget.TextView

/**
 * NIMBUS design system — tokens.
 *
 * The whole app is styled from this one object: an optical, layered material
 * palette over an aurora canvas, one accent colour, an iOS-inspired type scale
 * and a consistent radius/spacing rhythm.  Every helper returns a real Android
 * drawable or view, so the same look is produced on a device without any
 * support library (see docs/ARCHITECTURE.md, "Why not Compose?").
 *
 * `object Ui` keeps its original public surface (`Ui.Colors`, `Ui.dp`,
 * `Ui.glass`, `Text.*`, `View.press()`), so screens written before NIMBUS keep
 * working; the values behind those names are the NIMBUS tokens.
 */
object Ui {

    // --------------------------------------------------------------- palette

    const val ACCENT_VIOLET = 0xFF8A6DFF.toInt()
    const val ACCENT_TEAL = 0xFF2FD4B8.toInt()
    const val ACCENT_AMBER = 0xFFFFB454.toInt()
    const val ACCENT_ROSE = 0xFFFF5C8A.toInt()
    const val ACCENT_SKY = 0xFF4FA8FF.toInt()

    val ACCENTS: List<Pair<String, Int>> = listOf(
        "Violet" to ACCENT_VIOLET,
        "Teal" to ACCENT_TEAL,
        "Amber" to ACCENT_AMBER,
        "Rose" to ACCENT_ROSE,
        "Sky" to ACCENT_SKY
    )

    const val THEME_DARK = 0
    const val THEME_AMOLED = 1
    const val THEME_LIGHT = 2

    /** Colours resolved from the active theme mode. */
    object Colors {
        var mode: Int = THEME_DARK
        var accent: Int = ACCENT_VIOLET

        val isLight: Boolean get() = mode == THEME_LIGHT
        val isAmoled: Boolean get() = mode == THEME_AMOLED

        /** Canvas: the gradient the aurora backdrop is painted over. */
        val background: Int
            get() = when (mode) {
                THEME_AMOLED -> 0xFF000000.toInt()
                THEME_LIGHT -> 0xFFF2F2F7.toInt()
                else -> 0xFF0A0A0F.toInt()
            }

        val backgroundTop: Int
            get() = when (mode) {
                THEME_AMOLED -> 0xFF000000.toInt()
                THEME_LIGHT -> 0xFFF8F8FC.toInt()
                else -> 0xFF101017.toInt()
            }

        val backgroundBottom: Int
            get() = when (mode) {
                THEME_AMOLED -> 0xFF000000.toInt()
                THEME_LIGHT -> 0xFFE9E9EF.toInt()
                else -> 0xFF07070A.toInt()
            }

        /** Opaque raised surface (cards inside sheets, dense panels). */
        val surface: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xFFFFFFFF.toInt()
                THEME_AMOLED -> 0xFF0E0E14.toInt()
                else -> 0xFF15161F.toInt()
            }

        val surfaceElevated: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xFFFFFFFF.toInt()
                THEME_AMOLED -> 0xFF16161E.toInt()
                else -> 0xFF1C1D29.toInt()
            }

        /**
         * Flat translucent fill used by cards and controls.
         *
         * iOS-like grouped cards are a single uniform fill over the canvas, not
         * a gradient: the old NIMBUS glass painted a white specular band across
         * the top 34 % of every card, which read as a grey slab with a hard
         * seam through the middle of the list.
         */
        val glassFill: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xE6FFFFFF.toInt()
                THEME_AMOLED -> 0x12FFFFFF
                else -> 0x14FFFFFF
            }

        /** Slightly brighter fill for floating bars and sheets. */
        val glassFillStrong: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xF5FFFFFF.toInt()
                THEME_AMOLED -> 0x1CFFFFFF
                else -> 0x1FFFFFFF
            }

        /** Hairline border: 0.5dp, ~10 % white (dark) / ~7 % black (light). */
        val glassStroke: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x120A0C1C
                THEME_AMOLED -> 0x1AFFFFFF
                else -> 0x1AFFFFFF
            }

        val glassStrokeStrong: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x1C0A0C1C
                THEME_AMOLED -> 0x26FFFFFF
                else -> 0x26FFFFFF
            }

        /**
         * Kept for the aurora touch highlight only.  Surfaces no longer paint
         * a specular band — that was the "reflection" seam across the top of
         * every card.
         */
        val specular: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x59FFFFFF
                THEME_AMOLED -> 0x12FFFFFF
                else -> 0x14FFFFFF
            }

        /** Faint bottom rim, used only where a surface needs separating. */
        val rim: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x0A0A0C1C
                THEME_AMOLED -> 0x0AFFFFFF
                else -> 0x0AFFFFFF
            }

        val divider: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x1F000000
                else -> 0x24FFFFFF
            }

        /** Soft outer shadow (dark) — iOS-like elevation, never painted inside a card. */
        val shadow: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xFF0A0C1C.toInt()
                else -> 0xFF000000.toInt()
            }

        val textPrimary: Int
            get() = if (mode == THEME_LIGHT) 0xFF0B0D19.toInt() else 0xFFF5F6FB.toInt()

        val textSecondary: Int
            get() = if (mode == THEME_LIGHT) 0xFF555A70.toInt() else 0xFFAEB3C8.toInt()

        val textTertiary: Int
            get() = if (mode == THEME_LIGHT) 0xFF878BA3.toInt() else 0xFF71768C.toInt()

        /** Text drawn on an accent-filled control. */
        val textOnAccent: Int get() = 0xFF0B0B12.toInt()

        val accentSoft: Int get() = alpha(accent, 0.16f)
        val accentMuted: Int get() = alpha(accent, 0.30f)
        val accentBorder: Int get() = alpha(accent, 0.42f)

        val danger: Int get() = 0xFFFF5F63.toInt()
        val success: Int get() = 0xFF34D399.toInt()
        val warning: Int get() = 0xFFFFB454.toInt()

        val scrim: Int
            get() = if (mode == THEME_LIGHT) 0x66090B18 else 0xB305060B.toInt()

        /** Aurora glow colours painted behind every screen (kept quiet). */
        val auroraA: Int get() = alpha(accent, if (mode == THEME_LIGHT) 0.20f else 0.22f)
        val auroraB: Int get() = alpha(ACCENT_TEAL, if (mode == THEME_LIGHT) 0.14f else 0.12f)
        val auroraC: Int get() = alpha(ACCENT_ROSE, if (mode == THEME_LIGHT) 0.11f else 0.10f)
    }

    // ----------------------------------------------------------------- utils

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun sp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.scaledDensity

    fun alpha(color: Int, a: Float): Int =
        Color.argb((a * 255f).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * k).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt()
        )
    }

    fun rounded(fill: Int, radiusPx: Int, strokeWidth: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = radiusPx.toFloat()
        d.setColor(fill)
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor)
        return d
    }

    /** Glass panel background: translucent fill, hairline border, soft corners. */
    fun glass(context: Context, radiusDp: Float = Nimbus.R_CARD, fill: Int = Colors.glassFill): GradientDrawable =
        rounded(fill, dp(context, radiusDp), dp(context, 1f), Colors.glassStroke)

    fun accentPanel(context: Context, radiusDp: Float = Nimbus.R_CARD, alpha: Int = 0x33): GradientDrawable {
        val c = (Colors.accent and 0x00FFFFFF) or (alpha shl 24)
        return rounded(c, dp(context, radiusDp), dp(context, 1f), (Colors.accent and 0x00FFFFFF) or 0x66 shl 24)
    }

    fun accentPill(context: Context, radiusDp: Float = 999f): GradientDrawable =
        rounded(Colors.accent, dp(context, radiusDp))

    // ----------------------------------------------------------- typography

    /**
     * Weight-aware typeface in the system UI family.  API 28+ resolves a real
     * variable weight; older releases fall back to the closest named cut.
     */
    fun typeface(weight: Int): Typeface =
        if (Build.VERSION.SDK_INT >= 28) {
            Typeface.create("sans-serif", weight)
        } else {
            when {
                weight <= 300 -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                weight >= 800 -> Typeface.create("sans-serif-black", Typeface.NORMAL)
                weight >= 600 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                weight >= 500 -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
                else -> Typeface.create("sans-serif", Typeface.NORMAL)
            }
        }

    /** Tabular-figure typeface for code readouts, scores and countdowns. */
    val tabular: Typeface by lazy {
        Typeface.create(Typeface.create("sans-serif", 600), Typeface.NORMAL)
    }

    val mono: Typeface = Typeface.MONOSPACE

    /** The weight the bold heading cut should map to. */
    val BOLD: Int get() = 700
}

/** Radii, spacing and type scale shared by every NIMBUS component. */
object Nimbus {
    const val R_PILL = 999f
    const val R_CHIP = 12f
    const val R_CONTROL = 14f
    const val R_FIELD = 16f
    const val R_CARD = 20f
    const val R_PANEL = 24f
    const val R_SHEET = 28f

    const val S1 = 4f
    const val S2 = 8f
    const val S3 = 12f
    const val S4 = 16f
    const val S5 = 20f
    const val S6 = 28f
}

/** Small helpers to build text views without repeating boilerplate. */
object Text {

    fun title(c: Context, text: String, size: Float = 26f, color: Int = Ui.Colors.textPrimary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = Ui.typeface(700)
            includeFontPadding = false
            setLineSpacing(0f, 1.08f)
            // SF-style slight negative tracking on larger text.
            letterSpacing = when {
                size >= 28f -> -0.025f
                size >= 20f -> -0.018f
                size >= 16f -> -0.010f
                else -> 0f
            }
        }

    /** Large iOS-style section display heading with tight tracking. */
    fun display(c: Context, text: String, size: Float = 32f, color: Int = Ui.Colors.textPrimary): TextView =
        title(c, text, size, color).apply {
            letterSpacing = -0.028f
        }

    fun body(c: Context, text: String, size: Float = 14.5f, color: Int = Ui.Colors.textSecondary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(Ui.dp(c, 2f).toFloat(), 1.18f)
        }

    /**
     * iOS-style grouped-section header / kicker label.
     *
     * The label is ALWAYS uppercased: device tests and TalkBack address these
     * headers by their uppercased text ("ADD MANUALLY", "KDBX IMPORT",
     * "CHANGE PASSPHRASE", "SAVE PASSWORD", …), so this is part of the UI
     * contract, not a style choice.  It is calmer than the old kicker (smaller
     * tracking, 13sp/600 rather than 11sp tracked-out) so it sits closer to
     * iOS's secondary section captions.
     */
    fun label(c: Context, text: String, color: Int = Ui.Colors.textTertiary): TextView =
        TextView(c).apply {
            this.text = text.uppercase()
            textSize = 12.5f
            setTextColor(color)
            letterSpacing = 0.08f
            typeface = Ui.typeface(600)
            includeFontPadding = false
        }

    fun mono(c: Context, text: String, size: Float = 15f, color: Int = Ui.Colors.textPrimary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = Ui.mono
            includeFontPadding = false
            letterSpacing = 0.05f
        }

    /** Numeric readout: displays aligned, no letter-spacing noise. */
    fun number(c: Context, text: String, size: Float = 28f, color: Int = Ui.Colors.textPrimary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = Ui.tabular
            includeFontPadding = false
        }
}

/** A view that remembers a tap with a spring press. */
fun View.press(): View = apply {
    isClickable = true
    isFocusable = true
    `in`.evorez.vault.app.ui.design.PressFeedback.attach(this)
    // Every NIMBUS control opts into the pressed-glass accent wash.
    `in`.evorez.vault.app.ui.design.PressFeedback.tintOnPress(this)
}

fun Int.alpha(a: Float): Int = Ui.alpha(this, a)
