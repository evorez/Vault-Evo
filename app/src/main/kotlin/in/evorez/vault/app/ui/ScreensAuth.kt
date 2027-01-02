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
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.design.NimbusCard
import `in`.evorez.vault.app.ui.design.NimbusRing
import `in`.evorez.vault.app.ui.design.SecureInput
import `in`.evorez.vault.app.ui.design.nimbusCard
import `in`.evorez.vault.app.ui.design.nimbusPrimaryButton
import `in`.evorez.vault.app.ui.design.nimbusSecondaryButton
import `in`.evorez.vault.app.ui.design.safeAreaSpacer
import `in`.evorez.vault.app.ui.clearShellFab

/**
 * Onboarding and lock screens.
 *
 * Creating a vault is a three-field flow (vault name, passphrase, confirm).  A
 * minimum passphrase length is enforced; the passphrase is never stored, only
 * its derived keys live in memory for the unlocked session.
 */
fun VaultApp.showOnboarding(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.isVerticalScrollBarEnabled = false; it.setBackgroundColor(0x00000000) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    // SafeArea.top already offsets the content root above the status bar; one
    // small extra spacer here keeps the brand mark off the cut-out without
    // doubling the inset (a second full top inset pushed everything down).
    col.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, Ui.dp(app, 18f)) })
    // Brand mark: a concentric glass orb with the accent glow inside it.
    val mark = FrameLayout(this).apply {
        background = Material.plate(app, Ui.Colors.accentMuted, 64f, 32f)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 64f), Ui.dp(app, 64f))
    }
    mark.addView(IconView(this).apply {
        icon = Icon.SHIELD; tint = Ui.Colors.accent; weightDp = 1.9f
    }, FrameLayout.LayoutParams(Ui.dp(app, 30f), Ui.dp(app, 30f), Gravity.CENTER))
    col.addView(mark)
    col.addView(spacer(18f))
    col.addView(TextView(this).apply {
        text = "EVOREZ"
        textSize = 12f
        letterSpacing = 0.32f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
    })
    col.addView(spacer(10f))
    col.addView(Text.display(this, "Your vault.\nNobody else's.", 30f))
    col.addView(spacer(10f))
    col.addView(Text.body(this, "Offline, encrypted, and entirely yours. No account, no cloud, no telemetry.", 15f))
    col.addView(spacer(28f))

    // --- feature cards (staggered rise on entry)
    // The cascade is driven by one animator per card; the intro copy above is
    // held at full opacity (never animated) so a software-rendered frame never
    // shows a half-faded ghost over it.
    val features = listOf(
        Triple(Icon.KEY, "Passwords & passkeys", "Logins, TOTP, password health and a real backup doctor."),
        Triple(Icon.NOTE, "Encrypted notes", "Rich notes with version history, kept inside the same vault."),
        Triple(Icon.TERMINAL, "Developer vault", "Signing profiles, API keys and recovery instructions."),
        Triple(Icon.AUTHENTICATOR, "Authenticator", "TOTP/HOTP/Steam, verified against the RFC test vectors.")
    )
    for ((index, feature) in features.withIndex()) {
        val (icon, title, sub) = feature
        val card = NimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CARD).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(app, 16f), Ui.dp(app, 14f), Ui.dp(app, 16f), Ui.dp(app, 14f))
            val plate = FrameLayout(app).apply {
                background = Material.plate(app, Ui.Colors.accentMuted, 40f, 13f)
                layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 40f), Ui.dp(app, 40f))
            }
            plate.addView(IconView(app).apply {
                this.icon = icon; tint = Ui.Colors.accent; weightDp = 2f
            }, FrameLayout.LayoutParams(Ui.dp(app, 19f), Ui.dp(app, 19f), Gravity.CENTER))
            addView(plate)
            val textCol = LinearLayout(app).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 14f) }
            }
            textCol.addView(Text.title(app, title, 15f))
            textCol.addView(spacer(2f))
            textCol.addView(Text.body(app, sub, 12.5f))
            addView(textCol)
        }
        col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 10f) })
        if (!Motion.reduceMotion) {
            card.alpha = 0f
            card.translationY = Ui.dp(app, 14f).toFloat()
            card.animate().alpha(1f).translationY(0f)
                .setStartDelay(60L + index * 55L)
                .setDuration(360L).setInterpolator(Motion.easeOut).start()
        }
    }

    col.addView(spacer(16f))
    col.addView(primaryButton("Create your vault") { render { showCreateVault(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(10f))
    col.addView(secondaryButton("I already have a .evorez backup") { render { showRestoreOnboarding(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(20f))
    col.addView(Text.body(this, "Passphrase is never stored. If you forget it, your data is unrecoverable — that is the point.", 12.5f, Ui.Colors.textTertiary))
}

private fun VaultApp.rootOf(frame: FrameLayout, build: () -> View) {
    val app = this
    val scroll = ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(build())
    }
    frame.addView(scroll)
}

fun VaultApp.showCreateVault(frame: FrameLayout) {
    val app = this
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(0x00000000) }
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
    col.addView(spacer(4f))
    val statusView = Text.body(this, "", 12.5f, Ui.Colors.textTertiary)
    col.addView(statusView)
    col.addView(spacer(10f))

    // Creating a vault runs PBKDF2-HMAC-SHA-256 with 600 000 iterations.  That
    // is a deliberate, expensive key derivation: it used to run three times on
    // the UI thread inside this click handler (seal, the store's re-open check,
    // then the load to enter the shell), which froze the app for several
    // seconds and left Android showing "not responding" — indistinguishable
    // from a crash.  It now runs once, on a worker thread, with the button
    // disabled and a visible status while it works; the result is applied on
    // the main thread.
    var creating = false
    val backButton = secondaryButton("Back") { render { showOnboarding(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
    lateinit var createButton: TextView
    createButton = primaryButton("Create vault") {
        if (creating) return@primaryButton
        val name = nameField.text.toString().trim().ifEmpty { "Personal" }
        val pass = passField.text.toString()
        val confirm = confirmField.text.toString()
        when {
            pass.length < 8 -> errorView.text = "Passphrase must be at least 8 characters."
            pass != confirm -> errorView.text = "The two passphrases do not match."
            else -> {
                creating = true
                errorView.text = ""
                statusView.text = "Deriving keys and writing the vault…"
                createButton.isEnabled = false
                createButton.alpha = 0.6f
                backButton.isEnabled = false
                val vault = Vault(name = name)
                val passChars = pass.toCharArray()
                val withKeyFile = useKeyFile
                val material = app.store
                // Pre-generate the key file off the main thread too: nothing
                // about it depends on the KDF, but its parse can throw on an
                // unexpected payload and that must not take down the UI.
                Thread({
                    var ok = false
                    var failure = ""
                    var created: `in`.evorez.vault.app.data.VaultStore.CreatedVault? = null
                    try {
                        val keyMaterial = if (withKeyFile) {
                            val xml = KeyFile.generateXmlKeyFile()
                            if (!material.saveKeyFile(material.keyFileIdFor(vault.id), xml)) {
                                failure = "Could not write the key file. Check device storage."
                                null
                            } else {
                                KeyFile.readMaterial(xml)
                            }
                        } else null
                        if (failure.isEmpty()) {
                            created = material.create(vault, passChars, keyMaterial, Crypto.DEFAULT_ITERATIONS)
                            if (created == null) failure = "Could not write the vault file. Check device storage."
                            ok = created != null
                        }
                    } catch (t: Throwable) {
                        failure = "Could not create the vault: ${t.message ?: t.javaClass.simpleName}"
                        ok = false
                    } finally {
                        java.util.Arrays.fill(passChars, '\u0000')
                    }
                    runOnUiThread {
                        creating = false
                        createButton.isEnabled = true
                        createButton.alpha = 1f
                        backButton.isEnabled = true
                        statusView.text = ""
                        val result = created
                        if (!ok || result == null) {
                            errorView.text = failure.ifEmpty { "Could not create the vault." }
                        } else {
                            AndroidCrypto.onboarded = true
                            recordAndOpen(result.vault, result.keys)
                        }
                    }
                }, "vault-create").start()
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) }
    col.addView(createButton)
    col.addView(spacer(10f))
    col.addView(backButton)
}

/**
 * Enters the freshly created vault from the already-derived session keys: one
 * PBKDF2 pass in total for the whole create flow, never a second one.
 */
private fun VaultApp.recordAndOpen(vault: Vault, keys: VaultCodec.SessionKeys) {
    audit = AuditLog.record(audit, AuditLog.Event.VAULT_CREATED, vault.name)
    onUnlocked(vault, keys)
}

fun VaultApp.showLock(frame: FrameLayout) {
    val app = this
    clearShellFab()
    val scroll = ScrollView(this).also {
        it.isFillViewport = true
        it.isVerticalScrollBarEnabled = false
        it.setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(safeAreaSpacer(36f))

    // The lock orb: a glass medallion whose accent halo breathes when focus is
    // in the passphrase field (the field itself is the hero of this screen).
    val summaries = store.summarise()
    val currentId = activeVaultId?.takeIf { id -> summaries.any { it.id == id } } ?: summaries.firstOrNull()?.id
    val summary = summaries.firstOrNull { it.id == currentId }

    val orb = FrameLayout(this).apply {
        background = Material.plate(app, Ui.Colors.accentMuted, 84f, 42f)
        layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 84f), Ui.dp(app, 84f))
    }
    orb.addView(IconView(this).apply {
        icon = Icon.LOCK; tint = Ui.Colors.accent; weightDp = 1.8f
    }, FrameLayout.LayoutParams(Ui.dp(app, 38f), Ui.dp(app, 38f), Gravity.CENTER))
    val orbWrap = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    }
    orbWrap.addView(orb)
    col.addView(orbWrap)
    col.addView(spacer(18f))
    col.addView(TextView(this).apply {
        text = "EVOREZ VAULT"
        textSize = 11.5f
        letterSpacing = 0.30f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(10f))
    col.addView(TextView(this).apply {
        text = "Locked"
        textSize = 32f
        setTextColor(Ui.Colors.textPrimary)
        typeface = Ui.typeface(700)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(4f))
    col.addView(TextView(this).apply {
        text = summary?.name ?: "No vault yet"
        textSize = 15f
        setTextColor(Ui.Colors.textSecondary)
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(28f))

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

    val secure = SecureInput(this, "Master passphrase")
    val passField = secure.field
    col.addView(secure, LinearLayout.LayoutParams(-1, -2))
    col.addView(spacer(10f))
    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    // The orb glow follows focus with a spring.
    passField.setOnFocusChangeListener { _, focused ->
        if (Motion.reduceMotion) {
            orb.alpha = if (focused) 1f else 0.9f
            return@setOnFocusChangeListener
        }
        Motion.spring(orb.alpha, if (focused) 1f else 0.88f, config = Motion.Spring.SNAPPY, onUpdate = { orb.alpha = it.coerceIn(0f, 1f) })
    }

    val unlock = {
        val pass = passField.text.toString()
        if (pass.isEmpty()) {
            errorView.text = "Enter your passphrase."
            secure.shake()
        } else {
            val keyMaterial = if (summary.keyFileRequired) store.keyFileMaterial(store.keyFileIdFor(summary.id)) else null
            val result = store.load(summary.id, pass.toCharArray(), keyMaterial)
            when (result) {
                is VaultStore.LoadResult.Opened -> onUnlocked(result.vault, result.keys)
                is VaultStore.LoadResult.WrongPassphrase -> {
                    audit = AuditLog.record(audit, AuditLog.Event.VAULT_OPEN_FAILED, summary.name)
                    errorView.text = "Wrong passphrase."
                    // One damped shake, never a loop: the field tells the user
                    // "no" without the screen moving under their finger.
                    secure.shake()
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
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(0x00000000) }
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
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(0x00000000) }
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
                if (!ok) {
                    result.keys.wipe()
                    errorView.text = "Could not write the restored vault."
                } else {
                    pendingRestoreBytes?.let { `in`.evorez.vault.core.util.Bytes.wipe(it) }
                    pendingRestoreBytes = null
                    pendingRestoreName = ""
                    record(AuditLog.Event.RESTORE_APPLIED, restored.name, "${restored.items.size} items")
                    // The keys that just verified the backup opened and sealed
                    // the restored vault are the same session keys: enter the
                    // vault with them instead of running a second PBKDF2 pass
                    // on the UI thread just to reopen what we just wrote.
                    onUnlocked(restored, result.keys)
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
