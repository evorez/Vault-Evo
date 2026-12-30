package `in`.evorez.vault.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.TextView

/**
 * Design system for Evorez Vault.
 *
 * A deliberately small, dependency-free style layer: rounded "glass" surfaces
 * over a black canvas, one accent colour, generous spacing and a clear type
 * scale.  Every helper returns a real Android [GradientDrawable]/[View], so the
 * same look is produced on a device without any support library.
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

        val background: Int
            get() = when (mode) {
                THEME_AMOLED -> 0xFF000000.toInt()
                THEME_LIGHT -> 0xFFF4F4F8.toInt()
                else -> 0xFF0B0B11.toInt()
            }

        val surface: Int
            get() = when (mode) {
                THEME_LIGHT -> 0xFFFFFFFF.toInt()
                else -> 0xFF14141C.toInt()
            }

        val glassFill: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x22FFFFFF
                THEME_AMOLED -> 0x12FFFFFF
                else -> 0x18FFFFFF
            }

        val glassStroke: Int
            get() = when (mode) {
                THEME_LIGHT -> 0x33000000
                else -> 0x26FFFFFF
            }

        val textPrimary: Int
            get() = if (mode == THEME_LIGHT) 0xFF101018.toInt() else 0xFFF6F6FA.toInt()

        val textSecondary: Int
            get() = if (mode == THEME_LIGHT) 0xFF5A5A6A.toInt() else 0xFFB9B9CC.toInt()

        val textTertiary: Int
            get() = if (mode == THEME_LIGHT) 0xFF8A8A9A.toInt() else 0xFF7C7C90.toInt()

        val danger: Int get() = 0xFFFF5C5C.toInt()
        val success: Int get() = 0xFF3EDC97.toInt()
        val warning: Int get() = 0xFFFFB454.toInt()
    }

    // ----------------------------------------------------------------- utils

    fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    fun sp(context: Context, value: Float): Float =
        value * context.resources.displayMetrics.scaledDensity

    fun rounded(fill: Int, radiusPx: Int, strokeWidth: Int = 0, strokeColor: Int = 0): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = radiusPx.toFloat()
        d.setColor(fill)
        if (strokeWidth > 0) d.setStroke(strokeWidth, strokeColor)
        return d
    }

    /** Glass panel background: translucent fill, hairline border, soft corners. */
    fun glass(context: Context, radiusDp: Float = 22f, fill: Int = Colors.glassFill): GradientDrawable =
        rounded(fill, dp(context, radiusDp), dp(context, 1f), Colors.glassStroke)

    fun accentPanel(context: Context, radiusDp: Float = 22f, alpha: Int = 0x33): GradientDrawable {
        val c = (Colors.accent and 0x00FFFFFF) or (alpha shl 24)
        return rounded(c, dp(context, radiusDp), dp(context, 1f), (Colors.accent and 0x00FFFFFF) or 0x66 shl 24)
    }

    fun accentPill(context: Context, radiusDp: Float = 999f): GradientDrawable =
        rounded(Colors.accent, dp(context, radiusDp))

    // ----------------------------------------------------------- typography

    fun typeface(weight: Int): Typeface = when (weight) {
        Typeface.BOLD -> Typeface.create("sans-serif-medium", Typeface.BOLD)
        else -> Typeface.create("sans-serif", weight)
    }

    val mono: Typeface = Typeface.MONOSPACE
}

/** Small helpers to build text views without repeating boilerplate. */
object Text {

    fun title(c: Context, text: String, size: Float = 26f, color: Int = Ui.Colors.textPrimary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            typeface = Ui.typeface(Typeface.BOLD)
            includeFontPadding = false
            setLineSpacing(0f, 1.05f)
        }

    fun body(c: Context, text: String, size: Float = 14.5f, color: Int = Ui.Colors.textSecondary): TextView =
        TextView(c).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            includeFontPadding = false
            setLineSpacing(Ui.dp(c, 2f).toFloat(), 1.15f)
        }

    fun label(c: Context, text: String, color: Int = Ui.Colors.textTertiary): TextView =
        TextView(c).apply {
            this.text = text.uppercase()
            textSize = 11f
            setTextColor(color)
            letterSpacing = 0.12f
            typeface = Ui.typeface(Typeface.BOLD)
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
}

/** A view that remembers a tap with ripple-free press feedback. */
fun View.press(): View = apply {
    isClickable = true
    isFocusable = true
    setOnTouchListener { v, e ->
        when (e.action) {
            android.view.MotionEvent.ACTION_DOWN -> v.alpha = 0.72f
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> v.alpha = 1f
        }
        false
    }
}

fun Int.alpha(a: Float): Int = Color.argb((a * 255).toInt().coerceIn(0, 255), Color.red(this), Color.green(this), Color.blue(this))
