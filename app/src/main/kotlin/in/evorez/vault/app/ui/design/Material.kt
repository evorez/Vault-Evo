package `in`.evorez.vault.app.ui.design

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.Text
import `in`.evorez.vault.app.ui.Ui

/**
 * NIMBUS optical materials.
 *
 * Three tiers, chosen by [OpticalTiers.current]:
 *
 *  - [OpticalTier.FULL]      layered glass: a gradient body, a specular rim, an
 *                            inner top highlight and a soft outer shadow.
 *  - [OpticalTier.BALANCED]  body + stroke rim, no specular/shadow layers.
 *  - [OpticalTier.LITE]      a flat translucent fill with a hairline border.
 *
 * Every surface in the app goes through [Material.glass] / [Material.accent],
 * so lowering the tier (or turning glass off entirely for a reader-mode
 * preference) restyles the entire product without touching a screen.
 */
object Material {

    /**
     * A glass surface.  [strong] selects the bolder fill used by floating
     * navigation and sheets; [elevated] adds the full shadow stack and is only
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
        val r = Ui.dp(context, radiusDp)
        val tier = OpticalTiers.current
        if (tier == OpticalTier.LITE) {
            return Ui.rounded(fill, r, Ui.dp(context, 1f), stroke)
        }
        // Body: a diagonal gradient from the specular top-left to the rim.
        val body = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(
                Ui.mix(fill, Ui.Colors.specular, 0.42f),
                fill,
                Ui.mix(fill, Ui.Colors.rim, 0.5f)
            )
            orientation = GradientDrawable.Orientation.TL_BR
            setStroke(Ui.dp(context, 1f), stroke)
        }
        if (tier == OpticalTier.BALANCED && !elevated) return body
        val layers = ArrayList<Drawable>(3)
        // Outer shadow (a soft dark gradient offset below the body reads as a
        // floating surface without needing RenderEffect or a hardware layer).
        if (elevated && tier == OpticalTier.FULL) {
            layers += shadow(context, r)
        }
        layers += body
        if (tier == OpticalTier.FULL) layers += specular(context, r)
        return LayerDrawable(layers.toTypedArray())
    }

    /** Accent-tinted glass: used for the active tab lens, primary buttons, chips. */
    fun accent(
        context: Context,
        radiusDp: Float = Nimbus.R_PILL,
        strength: Float = 1f,
        glow: Boolean = false
    ): Drawable {
        val r = Ui.dp(context, radiusDp)
        val base = Ui.Colors.accent
        val tier = OpticalTiers.current
        val top = Ui.mix(base, Color.WHITE, 0.26f * strength)
        val bottom = Ui.mix(base, Color.BLACK, 0.10f * strength)
        if (tier == OpticalTier.LITE) {
            return Ui.rounded(Ui.mix(base, Ui.Colors.surface, 0.12f), r, Ui.dp(context, 1f), Ui.alpha(base, 0.5f))
        }
        val body = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(top, base, bottom)
            orientation = GradientDrawable.Orientation.TL_BR
            setStroke(Ui.dp(context, 1f), Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.55f else 0.22f))
        }
        return body
    }

    /** Opaque sheet / popover surface with the largest radius and a border. */
    fun sheet(context: Context, radiusDp: Float = Nimbus.R_SHEET): Drawable {
        val fill = Ui.Colors.surfaceElevated
        val r = Ui.dp(context, radiusDp)
        val tier = OpticalTiers.current
        val body = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(
                Ui.mix(fill, Ui.Colors.specular, if (tier == OpticalTier.FULL) 0.22f else 0.10f),
                fill,
                Ui.mix(fill, Ui.Colors.background, 0.35f)
            )
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            setStroke(Ui.dp(context, 1f), Ui.Colors.glassStrokeStrong)
        }
        if (tier != OpticalTier.FULL) return body
        return LayerDrawable(arrayOf(body, specular(context, r)))
    }

    /** Hairline separator. */
    fun divider(context: Context): Drawable =
        Ui.rounded(Ui.Colors.divider, Ui.dp(context, 0.5f))

    /** Circular icon plate behind a glyph. */
    fun plate(context: Context, tint: Int, sizeDp: Float, radiusDp: Float = sizeDp / 2f): Drawable {
        val r = Ui.dp(context, radiusDp)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(
                Ui.mix(tint, Color.WHITE, 0.18f),
                tint,
                Ui.mix(tint, Color.BLACK, 0.18f)
            )
            orientation = GradientDrawable.Orientation.TL_BR
            setStroke(Ui.dp(context, 1f), Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.4f else 0.16f))
        }
    }

    private fun shadow(context: Context, r: Int): Drawable {
        // A single dark gradient just under the body; on light themes it is
        // softened so glass does not look dirty.
        val dark = if (Ui.Colors.isLight) Ui.alpha(0xFF0A0C1C.toInt(), 0.10f) else Ui.alpha(Color.BLACK, 0.34f)
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(dark, Ui.alpha(dark, 0.25f), Color.TRANSPARENT)
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
        }
    }

    private fun specular(context: Context, r: Int): Drawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r.toFloat()
            colors = intArrayOf(Ui.Colors.specular, Ui.alpha(Ui.Colors.specular, 0f))
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            setStroke(Ui.dp(context, 1f), Ui.alpha(Color.WHITE, if (Ui.Colors.isLight) 0.55f else 0.10f))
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
