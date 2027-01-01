package `in`.evorez.vault.app.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.design.NimbusCard
import `in`.evorez.vault.app.ui.design.NimbusMeter
import `in`.evorez.vault.app.ui.design.NimbusSegmented
import `in`.evorez.vault.app.ui.design.NimbusSlider
import `in`.evorez.vault.app.ui.design.NimbusSwitch
import `in`.evorez.vault.app.ui.design.nimbusCard
import `in`.evorez.vault.app.ui.design.nimbusPrimaryButton
import `in`.evorez.vault.app.ui.design.nimbusSecondaryButton
import `in`.evorez.vault.app.ui.design.nimbusSheetBody
import `in`.evorez.vault.core.gen.PasswordGenerator

/**
 * The NIMBUS password generator, presented as a bottom sheet.
 *
 * It drives the real [PasswordGenerator] from :core (never a local copy), shows
 * live entropy, and the strength meter fills with a spring on every change.
 * The generated secret is shown as text so it can be copied with the guarded
 * clipboard; nothing is logged or persisted.
 */
fun VaultApp.showGeneratorSheet(prefill: ((String) -> Unit)? = null) {
    val app = this
    val overlay = `in`.evorez.vault.app.ui.design.overlayOf(this)
    if (overlay == null) {
        // No shell host (should not happen): fall back to a screen.
        render { showGeneratorScreen(it) }
        return
    }
    val state = GeneratorState()

    lateinit var output: TextView
    lateinit var meter: NimbusMeter
    lateinit var strengthLabel: TextView
    lateinit var bitsLabel: TextView
    lateinit var lengthLabel: TextView
    lateinit var slider: NimbusSlider

    fun regenerate(animateRoll: Boolean) {
        val policy = state.policy()
        val value = runCatching { PasswordGenerator.generate(policy) }.getOrElse { "" }
        state.value = value
        val bits = PasswordGenerator.entropyBits(policy)
        if (animateRoll && !Motion.reduceMotion) {
            // Motion 35 — character "roll": scramble → solve, one character
            // slot at a time, then the final secret fades in with a small lift.
            output.animate().cancel()
            val frames = 5
            for (i in 0 until frames) {
                output.postDelayed({
                    output.text = runCatching { PasswordGenerator.generate(policy) }.getOrElse { value }
                }, i * 34L)
            }
            output.postDelayed({
                output.text = value
                output.setTextColor(Ui.Colors.textPrimary)
                output.alpha = 0.35f
                output.scaleX = 0.985f
                output.animate().alpha(1f).scaleX(1f).setDuration(160L)
                    .setInterpolator(Motion.easeOutBack).start()
            }, frames * 34L)
            output.setTextColor(Ui.Colors.accent)
        } else {
            output.text = value
        }
        meter.animateTo((bits / 128.0).toFloat().coerceIn(0f, 1f))
        strengthLabel.text = PasswordGenerator.strengthLabel(bits)
        bitsLabel.text = "%.0f bits of entropy".format(bits)
    }

    val body = nimbusSheetBody(this, "Password generator", "Generated on-device with a CSPRNG. Nothing is stored.") { sheet ->
        // A close control at the top of the sheet: dragging the handle down also
        // dismisses, but a tap target is the accessible path.
        val closeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(-1, -2)
        }
        closeRow.addView(nimbusSecondaryButton(this, "Close", compact = true) { overlay.dismiss() })
        sheet.addView(closeRow)
        // Output card
        sheet.addView(nimbusCard(this, Nimbus.R_CARD, elevated = true, padH = 16f, padV = 16f) { card ->
            output = Text.mono(this, "", 17f, Ui.Colors.textPrimary).apply {
                setLineSpacing(Ui.dp(app, 4f).toFloat(), 1.1f)
                setTextIsSelectable(true)
            }
            card.addView(output)
            card.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 14f)) })
            meter = NimbusMeter(this, Ui.Colors.warning, Ui.Colors.success)
            card.addView(meter, LinearLayout.LayoutParams(-1, Ui.dp(this, 8f)))
            card.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 8f)) })
            val labels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            strengthLabel = Text.title(this, "", 13f, Ui.Colors.textPrimary).apply { typeface = Ui.typeface(600) }
            bitsLabel = Text.body(this, "", 12f, Ui.Colors.textTertiary)
            labels.addView(strengthLabel, LinearLayout.LayoutParams(0, -2, 1f))
            labels.addView(bitsLabel)
            card.addView(labels)
        })
        sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 12f)) })

        // Kind segmented control
        val kinds = listOf("Random", "Passphrase", "PIN")
        sheet.addView(NimbusSegmented(this, kinds, state.kindIndex) { index ->
            state.kindIndex = index
            lengthLabel.text = state.lengthLabel()
            slider.setValueProgrammatic(state.length().toFloat().coerceIn(8f, 64f))
            regenerate(false)
        }, LinearLayout.LayoutParams(-1, -2))
        sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 14f)) })

        // Length slider
        val lengthRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        lengthRow.addView(Text.label(this, "Length"))
        lengthLabel = Text.number(this, state.lengthLabel(), 14f, Ui.Colors.textPrimary).apply {
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        lengthRow.addView(lengthLabel)
        sheet.addView(lengthRow)
        sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 4f)) })
        slider = NimbusSlider(this, 8f, 64f, state.length().toFloat(), steps = 28) { v ->
            state.setLength(v.toInt())
            lengthLabel.text = state.lengthLabel()
            regenerate(false)
        }
        sheet.addView(slider, LinearLayout.LayoutParams(-1, Ui.dp(this, 44f)))

        // Character-class switches
        sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 8f)) })
        fun toggleRow(key: String, label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, Ui.dp(app, 8f), 0, Ui.dp(app, 8f))
            }
            row.addView(Text.title(this, label, 14f).apply {
                typeface = Ui.typeface(540)
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            val sw = NimbusSwitch(this).apply {
                text = label
                isChecked = checked
                setOnCheckedChangeListener { _, now -> onChange(now); regenerate(false) }
            }
            row.addView(sw)
            sheet.addView(row)
        }
        toggleRow("upper", "Uppercase A–Z", true) { state.upper = it }
        toggleRow("lower", "Lowercase a–z", true) { state.lower = it }
        toggleRow("digits", "Digits 0–9", true) { state.digits = it }
        toggleRow("symbols", "Symbols", true) { state.symbols = it }
        toggleRow("similar", "Exclude look-alikes (Il1O0)", false) { state.excludeSimilar = it }

        sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 14f)) })
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        actions.addView(nimbusSecondaryButton(this, "Copy", tint = Ui.Colors.accent) {
            if (state.value.isNotEmpty()) {
                copySecret("Generated password", state.value)
                overlay.dismiss()
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        actions.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
        actions.addView(nimbusPrimaryButton(this, "New password") { regenerate(true) }.also {
            it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        sheet.addView(actions)
        if (prefill != null) {
            sheet.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 10f)) })
            sheet.addView(nimbusSecondaryButton(this, "Use this password") {
                prefill(state.value)
                overlay.dismiss()
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
    }
    overlay.presentSheet(body, origin = shellFab)
    regenerate(false)
}

/** Fallback full-screen generator for the rare case with no shell overlay. */
fun VaultApp.showGeneratorScreen(frame: FrameLayout) {
    val app = this
    val scroll = ScrollViewHost(this).scroll
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout
    col.addView(Text.label(this, "Generator"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Password generator", 24f))
    col.addView(spacer(10f))
    col.addView(Text.body(this, "Open this from Home › Generate while your vault is unlocked.", 13f))
    col.addView(spacer(16f))
    col.addView(secondaryButton("Back") { goHome() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

private class ScrollViewHost(app: android.content.Context) {
    val scroll = android.widget.ScrollView(app).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        addView(android.widget.LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dp(app, 20f), Ui.dp(app, 24f), Ui.dp(app, 20f), Ui.dp(app, 40f))
        })
    }
}

/** Mutable generator state (kept out of the view code so it survives a redraw). */
class GeneratorState {
    var kindIndex: Int = 0
    var upper: Boolean = true
    var lower: Boolean = true
    var digits: Boolean = true
    var symbols: Boolean = true
    var excludeSimilar: Boolean = false
    var value: String = ""

    private var randomLength: Int = 20
    private var wordCount: Int = 5
    private var pinLength: Int = 6

    fun length(): Int = when (kindIndex) {
        1 -> wordCount * 2
        2 -> pinLength
        else -> randomLength
    }

    fun setLength(v: Int) {
        when (kindIndex) {
            1 -> wordCount = (v / 2).coerceIn(3, 10)
            2 -> pinLength = v.coerceIn(4, 16)
            else -> randomLength = v.coerceIn(8, 64)
        }
    }

    fun lengthLabel(): String = when (kindIndex) {
        1 -> "$wordCount words"
        2 -> "$pinLength digits"
        else -> "$randomLength characters"
    }

    fun policy(): PasswordGenerator.Policy = when (kindIndex) {
        1 -> PasswordGenerator.Policy(kind = PasswordGenerator.Kind.PASSPHRASE, wordCount = wordCount).let { p ->
            if (p.validate() == null) p else PasswordGenerator.Policy(kind = PasswordGenerator.Kind.PASSPHRASE)
        }
        2 -> PasswordGenerator.Policy(kind = PasswordGenerator.Kind.PIN, length = pinLength)
        else -> {
            var p = PasswordGenerator.Policy(
                kind = PasswordGenerator.Kind.RANDOM,
                length = randomLength,
                upper = upper, lower = lower, digits = digits, symbols = symbols,
                excludeSimilar = excludeSimilar
            )
            if (p.validate() != null) {
                // Fall back to an all-classes policy rather than throwing.
                p = p.copy(upper = true, lower = true, digits = true, symbols = false, length = maxOf(randomLength, 8))
                if (p.validate() != null) p = PasswordGenerator.Policy()
            }
            p
        }
    }
}
