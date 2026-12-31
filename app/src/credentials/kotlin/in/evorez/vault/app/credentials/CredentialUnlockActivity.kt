package `in`.evorez.vault.app.credentials

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.PendingIntentHandler
import `in`.evorez.vault.app.autofill.AutofillSessionCache
import `in`.evorez.vault.app.data.VaultStore
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.BiometricGate
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.app.ui.Text
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.press

/**
 * Unlocks the vault for an in-flight Credential Manager get request (Phase 3B).
 *
 * Fired by the "Unlock Evorez Vault" authentication action the provider offers
 * while the vault is locked. The system attaches the original
 * `BeginGetCredentialRequest` to this intent; once the user unlocks, we build
 * the real credential entries from it and return them through
 * [PendingIntentHandler.setBeginGetCredentialResponse]. If the user cancels, we
 * return RESULT_CANCELED so the system re-surfaces the selector.
 *
 * Like the autofill and provider services, this reveals nothing until the vault
 * actually opens (`VaultStore.load` verifies the GCM tag).
 */
class CredentialUnlockActivity : Activity() {

    companion object {
        const val ACTION_UNLOCK = "in.evorez.vault.app.credentials.action.UNLOCK_FOR_GET"
    }

    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val beginRequest = runCatching { PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) }.getOrNull()
        if (beginRequest == null) {
            finishWithCancel()
            return
        }
        showUnlockUi()
    }

    private fun showUnlockUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.Colors.background)
            setPadding(dp(24f), dp(48f), dp(24f), dp(24f))
        }
        setContentView(root)

        root.addView(Text.label(this, "Evorez Vault"))
        root.addView(spacer(8f))
        root.addView(Text.title(this, "Unlock to continue", 22f))
        root.addView(spacer(8f))
        root.addView(Text.body(this,
            "Your vault is locked. Unlock it to offer your saved passkeys and passwords to this request.",
            12.5f, Ui.Colors.textSecondary))
        root.addView(spacer(18f))

        // Prefer the vault the user last opened, falling back to the first valid one.
        val validSummaries = VaultStore(this).summarise().filter { it.valid }
        val summary = validSummaries.firstOrNull { it.id == AndroidCrypto.lastVaultId }
            ?: validSummaries.firstOrNull() ?: run {
            finishWithCancel()
            return
        }
        val passField = EditText(this).apply {
            hint = "Master passphrase"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textSize = 15f
            setTextColor(Ui.Colors.textPrimary)
            setHintTextColor(Ui.Colors.textTertiary)
            background = Ui.glass(this@CredentialUnlockActivity, 14f, 0x1AFFFFFF)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        root.addView(passField)
        root.addView(spacer(10f))
        val errorView = Text.body(this, "", 12.5f, Ui.Colors.danger)
        root.addView(errorView)
        root.addView(spacer(10f))

        fun attemptUnlock() {
            val pass = passField.text.toString()
            val store = VaultStore(this)
            val material = if (summary.keyFileRequired) store.keyFileMaterial(store.keyFileIdFor(summary.id)) else null
            when (val result = store.load(summary.id, pass.toCharArray(), material)) {
                is VaultStore.LoadResult.Opened -> onOpened(summary.id, result.vault, result.keys)
                is VaultStore.LoadResult.WrongPassphrase -> errorView.text = "Wrong passphrase."
                is VaultStore.LoadResult.Corrupt -> errorView.text = "Vault is damaged: ${result.detail}"
                is VaultStore.LoadResult.NeedsKeyFile -> errorView.text = "This vault also needs its key file."
                is VaultStore.LoadResult.NotFound -> errorView.text = "Vault file is missing."
            }
        }

        root.addView(primaryButton("Unlock") { attemptUnlock() })
        root.addView(spacer(10f))

        if (BiometricGate.canUnlock(this, summary.id)) {
            root.addView(secondaryButton("Unlock with biometrics") {
                BiometricGate.unlock(
                    activity = this,
                    vaultId = summary.id,
                    onKeys = { bioKeys ->
                        val opened = VaultStore(this).loadWithKeys(summary.id, bioKeys)
                        if (opened is VaultStore.LoadResult.Opened) {
                            onOpened(summary.id, opened.vault, opened.keys)
                        } else {
                            AndroidCrypto.clearBiometricEnvelope(this)
                            errorView.text = "Biometric unlock could not verify this vault. Use your passphrase."
                        }
                    },
                    onFailed = { reason -> errorView.text = reason }
                )
            })
            root.addView(spacer(10f))
        }

        root.addView(secondaryButton("Cancel") { finishWithCancel() })
    }

    private fun onOpened(
        vaultId: String,
        vault: `in`.evorez.vault.core.model.Vault,
        keys: `in`.evorez.vault.core.format.VaultCodec.SessionKeys
    ) {
        if (done) {
            keys.wipe()
            return
        }
        done = true
        // Publish the unlocked session exactly as the in-app unlock does, so the
        // provider and any second request see a consistent unlocked state.
        DeviceSession.publishUnlocked(this, vaultId, AndroidCrypto.isHardwareBacked())
        AutofillSessionCache.publish(vaultId, vault)
        SessionKeyCache.publish(vaultId, keys)

        val beginRequest = runCatching { PendingIntentHandler.retrieveBeginGetCredentialRequest(intent) }.getOrNull()
        val response: BeginGetCredentialResponse = if (beginRequest != null) {
            runCatching { GetResponseBuilder.build(this, beginRequest, vault) }
                .getOrElse { BeginGetCredentialResponse.Builder().build() }
        } else {
            BeginGetCredentialResponse.Builder().build()
        }
        val resultIntent = Intent()
        PendingIntentHandler.setBeginGetCredentialResponse(resultIntent, response)
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    private fun finishWithCancel() {
        if (done) return
        done = true
        setResult(RESULT_CANCELED)
        finish()
    }

    // ------------------------------------------------------------ local views

    private fun dp(value: Float): Int = Ui.dp(this, value)

    private fun spacer(heightDp: Float): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(heightDp))
    }

    private fun primaryButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 15.5f
        setTextColor(0xFF101018.toInt())
        typeface = Ui.typeface(Typeface.BOLD)
        background = Ui.accentPill(this@CredentialUnlockActivity, 16f)
        setPadding(dp(18f), dp(15f), dp(18f), dp(15f))
        press()
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }

    private fun secondaryButton(text: String, onClick: () -> Unit): TextView = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        textSize = 14.5f
        setTextColor(Ui.Colors.textPrimary)
        background = Ui.glass(this@CredentialUnlockActivity, 16f)
        setPadding(dp(16f), dp(13f), dp(16f), dp(13f))
        press()
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
}
