package `in`.evorez.vault.app.ui

import android.graphics.Typeface
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.core.crypto.KeyFile

/**
 * Change master passphrase (re-key) screen.
 *
 * The current passphrase is verified against the vault file before anything is
 * written, so a mistyped current passphrase can never lock the user out. The new
 * passphrase must be typed twice and be at least 8 characters. A fresh key file
 * can be generated as part of the same operation.
 */
fun VaultApp.showRekey(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(spacer(18f))
    col.addView(TextView(this).apply {
        text = "CHANGE PASSPHRASE"
        textSize = 12f
        letterSpacing = 0.3f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
    })
    col.addView(spacer(8f))
    col.addView(Text.title(this, "Re-key ${vault.name}", 24f))
    col.addView(spacer(8f))
    col.addView(Text.body(this,
        "The vault is re-encrypted under the new passphrase with a fresh salt and a new random " +
            "content key. The old passphrase stops working immediately. Biometric unlock, if it " +
            "was on, is turned off because it was tied to the old key.",
        13f, Ui.Colors.textSecondary))
    col.addView(spacer(18f))

    val currentField = field("Current passphrase", password = true)
    col.addView(currentField)
    col.addView(spacer(10f))
    val newField = field("New passphrase (8+ characters)", password = true)
    col.addView(newField)
    col.addView(spacer(10f))
    val confirmField = field("Repeat new passphrase", password = true)
    col.addView(confirmField)
    col.addView(spacer(12f))

    var useNewKeyFile = false
    val keyFileCheck = android.widget.CheckBox(this).apply {
        text = "Generate a new key file as well"
        setTextColor(Ui.Colors.textPrimary)
        textSize = 14f
        isChecked = false
        setOnCheckedChangeListener { _, checked -> useNewKeyFile = checked }
    }
    col.addView(keyFileCheck)
    col.addView(spacer(8f))
    col.addView(Text.body(this,
        "A new key file replaces any previous key file for this vault. Keep it somewhere safe: " +
            "with a key file in use, both the passphrase and the key file are needed to unlock.",
        12f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Re-key vault") {
        val current = currentField.text.toString()
        val newPass = newField.text.toString()
        val confirm = confirmField.text.toString()
        when {
            current.isEmpty() -> errorView.text = "Enter your current passphrase."
            newPass.length < 8 -> errorView.text = "New passphrase must be at least 8 characters."
            newPass != confirm -> errorView.text = "The two new passphrases do not match."
            newPass == current -> errorView.text = "The new passphrase must be different."
            else -> {
                // Verify the current passphrase against the file on disk first.
                val keyMaterial = if (store.summarise().firstOrNull { it.id == vault.id }?.keyFileRequired == true) {
                    store.keyFileMaterial(store.keyFileIdFor(vault.id))
                } else null
                val check = store.load(vault.id, current.toCharArray(), keyMaterial)
                if (check !is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened) {
                    errorView.text = "Current passphrase is not correct."
                } else {
                    check.keys.wipe()
                    val newXml: ByteArray? = if (useNewKeyFile) KeyFile.generateXmlKeyFile() else null
                    val newMaterial: ByteArray? = newXml?.let { KeyFile.readMaterial(it) }
                    val ok = rekeyVault(newPass.toCharArray(), newMaterial, newXml)
                    if (ok) {
                        AndroidCrypto.clearBiometricEnvelope(app)
                        toast("Vault re-keyed. Unlock with your new passphrase.")
                    } else {
                        errorView.text = "Could not re-key the vault. Nothing was changed."
                    }
                }
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { goHome(4) }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(24f))
}
