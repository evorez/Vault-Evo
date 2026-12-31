package `in`.evorez.vault.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.data.VaultStore
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.BiometricGate
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.crypto.KeyFile
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.session.SessionManager

/**
 * Onboarding and lock screens.
 *
 * Creating a vault is a three-field flow (vault name, passphrase, confirm).  A
 * minimum passphrase length is enforced; the passphrase is never stored, only
 * its derived keys live in memory for the unlocked session.
 */
fun VaultApp.showOnboarding(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(TextView(this).apply {
        text = "EVOREZ"
        textSize = 12f
        letterSpacing = 0.3f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
    })
    col.addView(spacer(10f))
    col.addView(Text.title(this, "Your vault.\nNobody else's.", 30f))
    col.addView(spacer(8f))
    col.addView(Text.body(this, "Offline, encrypted, and entirely yours. No account, no cloud, no telemetry.", 15f))
    col.addView(spacer(26f))

    // --- feature cards
    for ((title, sub) in listOf(
        "Passwords & passkeys" to "Logins, TOTP, password health and a real backup doctor.",
        "Encrypted notes" to "Rich notes with version history, kept inside the same vault.",
        "Developer vault" to "Signing profiles, API keys and recovery instructions.",
        "Authenticator" to "TOTP/HOTP/Steam, verified against the RFC test vectors."
    )) {
        val card = card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Text.title(app, title, 15f))
            addView(spacer(4f))
            addView(Text.body(app, sub, 13f))
        })
        col.addView(card)
        col.addView(spacer(10f))
    }

    col.addView(spacer(14f))
    col.addView(primaryButton("Create your vault") { render { showCreateVault(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(10f))
    col.addView(secondaryButton("I already have a .evorez backup") { render { showRestoreOnboarding(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(18f))
    col.addView(Text.body(this, "Passphrase is never stored. If you forget it, your data is unrecoverable — that is the point.", 12.5f, Ui.Colors.textTertiary))
}

private fun VaultApp.rootOf(frame: FrameLayout, build: () -> View) {
    val app = this
    val scroll = ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Ui.Colors.background)
        addView(build())
    }
    frame.addView(scroll)
}

fun VaultApp.showCreateVault(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(Text.label(this, "New vault"))
    col.addView(spacer(8f))
    col.addView(Text.title(this, "Set up your vault", 24f))
    col.addView(spacer(18f))

    val nameField = field("Vault name", "Personal")
    val passField = field("Master passphrase", password = true)
    val confirmField = field("Repeat passphrase", password = true)
    col.addView(nameField); col.addView(spacer(10f))
    col.addView(passField); col.addView(spacer(10f))
    col.addView(confirmField); col.addView(spacer(6f))
    col.addView(Text.body(this, "At least 8 characters. A passphrase of 4+ words is stronger and easier to remember.", 12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(16f))

    var useKeyFile = false
    val keyFileBox = android.widget.CheckBox(this).apply {
        text = "Also require a key file"
        textSize = 14f
        setTextColor(Ui.Colors.textPrimary)
        setOnCheckedChangeListener { _, checked -> useKeyFile = checked }
    }
    col.addView(keyFileBox)
    col.addView(spacer(6f))
    col.addView(Text.body(this, "A key file is a second secret. Keep a copy — without it the vault cannot be opened.", 12f, Ui.Colors.textTertiary))

    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(spacer(8f))
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Create vault") {
        val name = nameField.text.toString().trim().ifEmpty { "Personal" }
        val pass = passField.text.toString()
        val confirm = confirmField.text.toString()
        when {
            pass.length < 8 -> errorView.text = "Passphrase must be at least 8 characters."
            pass != confirm -> errorView.text = "The two passphrases do not match."
            else -> {
                val vault = Vault(name = name)
                val keyMaterial = if (useKeyFile) {
                    val xml = KeyFile.generateXmlKeyFile()
                    store.saveKeyFile(store.keyFileIdFor(vault.id), xml)
                    KeyFile.readMaterial(xml)
                } else null
                val ok = store.save(vault, pass.toCharArray(), keyMaterial, Crypto.DEFAULT_ITERATIONS)
                if (!ok) {
                    errorView.text = "Could not write the vault file. Check device storage."
                } else {
                    AndroidCrypto.onboarded = true
                    recordAndOpen(vault, pass, keyMaterial)
                }
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Back") { render { showOnboarding(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
}

private fun VaultApp.recordAndOpen(vault: Vault, pass: String, keyMaterial: ByteArray?) {
    val app = this
    val opened = store.load(vault.id, pass.toCharArray(), keyMaterial)
    when (opened) {
        is VaultStore.LoadResult.Opened -> {
            audit = AuditLog.record(audit, AuditLog.Event.VAULT_CREATED, vault.name)
            onUnlocked(opened.vault, opened.keys)
        }
        else -> toast("Vault was written but could not be reopened: $opened")
    }
}

fun VaultApp.showLock(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(spacer(50f))
    col.addView(TextView(this).apply {
        text = "EVOREZ VAULT"
        textSize = 12f
        letterSpacing = 0.3f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(14f))
    col.addView(TextView(this).apply {
        text = "Locked"
        textSize = 30f
        setTextColor(Ui.Colors.textPrimary)
        typeface = Ui.typeface(Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(6f))

    val summaries = store.summarise()
    val currentId = activeVaultId?.takeIf { id -> summaries.any { it.id == id } } ?: summaries.firstOrNull()?.id
    val summary = summaries.firstOrNull { it.id == currentId }
    col.addView(TextView(this).apply {
        text = summary?.name ?: "No vault yet"
        textSize = 15f
        setTextColor(Ui.Colors.textSecondary)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(26f))

    if (summary == null) {
        col.addView(primaryButton("Create a vault") { render { showCreateVault(it) } }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        col.addView(spacer(10f))
        col.addView(secondaryButton("Restore a backup") { render { showRestoreOnboarding(it) } }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
        return
    }

    val passField = field("Master passphrase", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    val unlock = {
        val pass = passField.text.toString()
        if (pass.isEmpty()) {
            errorView.text = "Enter your passphrase."
        } else {
            val keyMaterial = if (summary.keyFileRequired) store.keyFileMaterial(store.keyFileIdFor(summary.id)) else null
            val result = store.load(summary.id, pass.toCharArray(), keyMaterial)
            when (result) {
                is VaultStore.LoadResult.Opened -> onUnlocked(result.vault, result.keys)
                is VaultStore.LoadResult.WrongPassphrase -> {
                    audit = AuditLog.record(audit, AuditLog.Event.VAULT_OPEN_FAILED, summary.name)
                    errorView.text = "Wrong passphrase."
                }
                is VaultStore.LoadResult.Corrupt -> errorView.text = "Vault file is damaged: ${result.detail}"
                is VaultStore.LoadResult.NeedsKeyFile -> errorView.text = "This vault also needs its key file."
                is VaultStore.LoadResult.NotFound -> errorView.text = "Vault file is missing."
            }
        }
    }
    col.addView(primaryButton("Unlock") { unlock() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))

    if (BiometricGate.canUnlock(this, summary.id)) {
        col.addView(secondaryButton("Unlock with biometrics") {
            BiometricGate.unlock(
                activity = app,
                vaultId = summary.id,
                onKeys = { bioKeys ->
                    val opened = onUnlockedWithKeys(summary.id, bioKeys)
                    if (!opened) {
                        // The released keys no longer open this vault (stale
                        // envelope after a passphrase change, for instance).
                        // Drop the envelope and fall back to the passphrase.
                        AndroidCrypto.clearBiometricEnvelope(app)
                        toast("Biometric unlock could not verify this vault. Use your passphrase.")
                        rerender()
                    }
                },
                onFailed = { reason ->
                    toast(reason)
                }
            )
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(10f))
    }
    col.addView(spacer(10f))

    if (summaries.size > 1) {
        col.addView(Text.label(this, "Other vaults on this device"))
        col.addView(spacer(8f))
        for (s in summaries.filter { it.id != summary.id }) {
            col.addView(secondaryButton(s.name + (if (s.keyFileRequired) "  ·  key file" else "")) {
                activeVaultId = s.id
                AndroidCrypto.lastVaultId = s.id
                rerender()
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            col.addView(spacer(8f))
        }
        col.addView(spacer(10f))
    }

    col.addView(Text.body(this, "Automatic lock: ${timeoutLabel(session.autoLockTimeoutMillis)} of inactivity", 12.5f, Ui.Colors.textTertiary))
}

fun timeoutLabel(millis: Long): String = when {
    millis <= 5_000L -> "immediately"
    millis < 60_000L -> "${millis / 1000}s"
    millis < 3_600_000L -> "${millis / 60_000} min"
    else -> "${millis / 3_600_000} h"
}

/** Onboarding path for restoring an existing encrypted backup. */
fun VaultApp.showRestoreOnboarding(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(Text.label(this, "Restore"))
    col.addView(spacer(8f))
    col.addView(Text.title(this, "Restore a backup", 24f))
    col.addView(spacer(8f))
    col.addView(Text.body(this, "Pick a .evorez backup file and enter its passphrase. The backup is restored into a brand-new vault; nothing else on this device is touched.", 13.5f))
    col.addView(spacer(20f))

    val pick = primaryButton("Choose backup file") {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/octet-stream", "*/*"))
        }
        @Suppress("DEPRECATION")
        launchExternalPicker(intent, REQUEST_PICK_BACKUP_ONBOARD)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) }
    col.addView(pick)
    col.addView(spacer(10f))
    col.addView(secondaryButton("Back") { render { showOnboarding(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
}

const val REQUEST_PICK_BACKUP_ONBOARD = 4101
const val REQUEST_PICK_BACKUP_SETTINGS = 4102

/** Handles the result of the onboarding backup picker. */
fun VaultApp.onBackupPickedForOnboarding(data: Intent?) {
    val app = this
    val uri = data?.data
    if (uri == null) {
        toast("No file selected")
        return
    }
    val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
    if (bytes == null) {
        toast("Could not read that file")
        return
    }
    // Store it temporarily inside the app sandbox so the flow can ask for the
    // passphrase on a separate screen.
    pendingRestoreBytes = bytes
    pendingRestoreName = uri.lastPathSegment ?: "backup.evorez"
    render { showRestorePassphrase(it) }
}

var pendingRestoreBytes: ByteArray? = null
var pendingRestoreName: String = ""

fun VaultApp.showRestorePassphrase(frame: FrameLayout) {
    val app = this
    val bytes = pendingRestoreBytes
    if (bytes == null) {
        render { showOnboarding(it) }
        return
    }
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(Text.label(this, "Restore backup"))
    col.addView(spacer(8f))
    col.addView(Text.title(this, "$pendingRestoreName", 20f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "${bytes.size} bytes", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(18f))

    val info = VaultCodec.inspectStructure(bytes)
    val card = card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, if (info.valid) "Container looks valid" else "Container problem", 15f, if (info.valid) Ui.Colors.success else Ui.Colors.danger))
        addView(spacer(6f))
        addView(Text.body(app, "Vault: ${info.vaultName ?: "?"}\nKDF iterations: ${info.iterations ?: "?"}\nKey file: ${if (info.keyFileUsed) "required" else "not used"}", 13f))
    })
    col.addView(card)
    col.addView(spacer(16f))

    val passField = field("Backup passphrase", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Restore into a new vault") {
        val pass = passField.text.toString()
        // Refuse structurally broken containers before doing any KDF work, and
        // make the key-file requirement explicit instead of failing obscurely.
        if (!info.valid) {
            errorView.text = "Backup is damaged: ${info.detail}"
            return@primaryButton
        }
        if (info.keyFileUsed) {
            errorView.text = "This backup needs its key file; restore it from Settings, where a key file can be supplied."
            return@primaryButton
        }
        val result = VaultCodec.openWithKeys(bytes, pass.toCharArray(), null)
        when (result) {
            is VaultCodec.OpenKeysResult.Success -> {
                val restored = `in`.evorez.vault.core.io.ImportExport.restoreAsNewVault(result.vault, result.vault.name + " (restored)")
                val ok = store.saveWithKeys(restored, result.keys)
                result.keys.wipe()
                if (!ok) {
                    errorView.text = "Could not write the restored vault."
                } else {
                    pendingRestoreBytes?.let { `in`.evorez.vault.core.util.Bytes.wipe(it) }
                    pendingRestoreBytes = null
                    pendingRestoreName = ""
                    record(AuditLog.Event.RESTORE_APPLIED, restored.name, "${restored.items.size} items")
                    val opened = store.load(restored.id, pass.toCharArray(), null)
                    if (opened is VaultStore.LoadResult.Opened) onUnlocked(opened.vault, opened.keys)
                    else errorView.text = "Restored but could not reopen."
                }
            }
            is VaultCodec.OpenKeysResult.WrongPassphrase -> errorView.text = "Wrong passphrase for this backup."
            is VaultCodec.OpenKeysResult.Corrupt -> errorView.text = "Backup is damaged: ${result.detail}"
            is VaultCodec.OpenKeysResult.Unsupported -> errorView.text = "Unsupported backup: ${result.detail}"
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") {
        pendingRestoreBytes?.let { `in`.evorez.vault.core.util.Bytes.wipe(it) }
        pendingRestoreBytes = null
        pendingRestoreName = ""
        render { showOnboarding(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}
