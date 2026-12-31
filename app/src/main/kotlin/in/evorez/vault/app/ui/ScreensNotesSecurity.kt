package `in`.evorez.vault.app.ui

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.app.security.BiometricGate
import `in`.evorez.vault.core.audit.PasswordHealth
import `in`.evorez.vault.core.auth.Otp
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.NoteKind
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.VaultItem

var activeNotebookId: String? = null

/** Notes tab: notebook chips, pinned notes, list of notes. */
fun VaultApp.renderNotesTab(frame: FrameLayout) {
    val app = this
    val scroll = tabContainer(frame)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return
    val notes = vault.notes().filter { !it.trashed && !it.archived }
        .filter { activeNotebookId == null || it.notebookId == activeNotebookId }

    col.addView(Text.title(this, "Notes", 26f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "${notes.size} encrypted note${if (notes.size == 1) "" else "s"} · every note lives inside the vault container", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(12f))

    // Notebook selector (nested tree flattened into chips).
    val tree = `in`.evorez.vault.core.ops.VaultOps.notebookTree(vault.notebooks)
    if (vault.notebooks.isNotEmpty()) {
        val chipRow = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun addChip(label: String, notebookId: String?) {
            val selected = activeNotebookId == notebookId
            val chip = TextView(this).apply {
                text = label
                textSize = 12.5f
                setTextColor(if (selected) 0xFF101018.toInt() else Ui.Colors.textSecondary)
                background = if (selected) Ui.accentPill(app, 14f) else Ui.glass(app, 14f)
                setPadding(Ui.dp(app, 14f), Ui.dp(app, 8f), Ui.dp(app, 14f), Ui.dp(app, 8f))
                press()
                setOnClickListener { activeNotebookId = notebookId; refreshTab() }
            }
            chips.addView(chip)
            chips.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
        }
        addChip("All notes", null)
        for (nb in vault.notebooks) addChip(nb.name, nb.id)
        chipRow.addView(chips)
        col.addView(chipRow)
        col.addView(spacer(12f))
    }

    if (notes.isEmpty()) {
        col.addView(card(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Text.title(app, "No notes yet", 16f))
            addView(spacer(6f))
            addView(Text.body(app, "Notes are a first-class product here: kinds, pinning, favourites, undo and version history. Tap + to write one.", 13f))
        }))
        col.addView(spacer(10f))
        col.addView(primaryButton("New note") { render { showNoteEditor(it, null) } }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
    } else {
        val pinned = notes.filter { it.pinned || it.favorite }.sortedByDescending { it.modifiedAt }
        val rest = notes.filter { !it.pinned && !it.favorite }.sortedByDescending { it.modifiedAt }
        if (pinned.isNotEmpty()) {
            col.addView(Text.label(this, "Pinned"))
            col.addView(spacer(8f))
            for (n in pinned) col.addView(noteCard(n))
            col.addView(spacer(16f))
        }
        if (rest.isNotEmpty()) {
            col.addView(Text.label(this, "All notes"))
            col.addView(spacer(8f))
            for (n in rest) col.addView(noteCard(n))
        }
    }
    col.addView(spacer(24f))
}

private fun VaultApp.noteCard(note: NoteItem): View {
    val app = this
    val cardView = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.glass(app, 18f)
        setPadding(Ui.dp(app, 16f), Ui.dp(app, 14f), Ui.dp(app, 16f), Ui.dp(app, 14f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 10f) }
        press()
        setOnClickListener { render { showNoteEditor(it, note.id) } }
    }
    val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    titleRow.addView(Text.title(this, note.title.ifEmpty { "(untitled note)" }, 16f).also {
        it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    if (note.pinned) titleRow.addView(TextView(this).apply { text = "PIN"; textSize = 10f; setTextColor(Ui.Colors.accent); typeface = Ui.typeface(Typeface.BOLD) })
    cardView.addView(titleRow)
    cardView.addView(spacer(6f))
    if (note.content.isNotBlank()) {
        cardView.addView(Text.body(this, note.content.take(240), 13f, Ui.Colors.textSecondary))
        cardView.addView(spacer(8f))
    }
    cardView.addView(Text.body(this, note.kind.wire + " · " + relativeTime(note.modifiedAt), 11.5f, Ui.Colors.textTertiary))
    return cardView
}

/** Security tab: health score, backup doctor, session settings summary. */
fun VaultApp.renderSecurityTab(frame: FrameLayout) {
    val app = this
    val scroll = tabContainer(frame)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return
    val report = PasswordHealth.analyse(vault)

    col.addView(Text.title(this, "Security", 26f))
    col.addView(spacer(14f))

    val scoreColor = when (report.severity) {
        PasswordHealth.Severity.OK -> Ui.Colors.success
        PasswordHealth.Severity.LOW -> Ui.Colors.accent
        PasswordHealth.Severity.MEDIUM -> Ui.Colors.warning
        PasswordHealth.Severity.HIGH -> Ui.Colors.danger
    }
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Password health"))
        addView(spacer(8f))
        addView(TextView(app).apply {
            text = "${report.score}"
            textSize = 40f
            setTextColor(scoreColor)
            typeface = Ui.typeface(Typeface.BOLD)
        })
        addView(Text.body(app, "${report.strong} strong · ${report.weak} weak · ${report.reused} reused · ${report.empty} empty", 13f))
        addView(spacer(6f))
        addView(Text.body(app, "Analysed offline on this device. Nothing was sent anywhere.", 11.5f, Ui.Colors.textTertiary))
    }))
    col.addView(spacer(14f))

    if (report.issues.isNotEmpty()) {
        col.addView(Text.label(this, "Issues"))
        col.addView(spacer(8f))
        for (issue in report.issues.take(12)) {
            col.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(Text.title(app, issue.title.ifEmpty { "(untitled)" }, 14f))
                addView(spacer(3f))
                addView(Text.body(app, issue.message, 12.5f, Ui.Colors.textSecondary))
            }).also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) } })
        }
        col.addView(spacer(10f))
    }

    // Backup Doctor entry
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Backup Doctor"))
        addView(spacer(8f))
        addView(Text.title(app, if (AndroidCrypto.lastBackupAt == 0L) "No verified backup" else "Last verified " + relativeTime(AndroidCrypto.lastBackupAt), 16f))
        addView(spacer(8f))
        addView(secondaryButton("Open Backup Doctor") { render { showBackupDoctor(it) } }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
    }))
    col.addView(spacer(14f))

    // Autofill
    val autofillOn = AndroidCrypto.autofillEnabled(app)
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Autofill"))
        addView(spacer(8f))
        addView(Text.title(app, if (autofillOn) "In-app autofill switch: on" else "In-app autofill switch: off", 16f))
        addView(spacer(6f))
        addView(Text.body(
            app,
            "Evorez Vault can fill logins in other apps and browsers you allow it in. " +
                "It only offers a login while this vault is unlocked in the app, and only when the caller " +
                "can be verified (trusted browser or pinned app signing certificate). " +
                "Passwords go straight to the system autofill framework and are never logged or stored. " +
                "Pick Evorez Vault in Android Settings > System > Languages & input > Autofill service to enable it system-wide.",
            12.5f,
            Ui.Colors.textSecondary
        ))
        addView(spacer(10f))
        addView(secondaryButton(if (autofillOn) "Turn autofill off" else "Turn autofill on") {
            AndroidCrypto.setAutofillEnabled(app, !autofillOn)
            if (autofillOn) {
                `in`.evorez.vault.app.autofill.AutofillSessionCache.clear()
            }
            toast(if (autofillOn) "Autofill turned off" else "Autofill turned on")
            rerender()
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        addView(spacer(8f))
        addView(secondaryButton("Open Android autofill settings") {
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE))
            } catch (t: Throwable) {
                toast("Open Settings > System > Languages & input > Autofill service")
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        addView(spacer(8f))
        addView(secondaryButton("Autofill security & app links") { render { showAutofillSecurity(it) } }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2)
        })
    }))
    col.addView(spacer(14f))

    // Biometric convenience unlock
    val bioEnrolled = BiometricGate.canUnlock(this, vault.id)
    val bioGloballyOn = AndroidCrypto.isBiometricUnlockEnabled(app)
    val bioVaultId = AndroidCrypto.biometricVaultId(app)
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Biometric unlock"))
        addView(spacer(8f))
        addView(Text.title(
            app,
            if (bioEnrolled) "Enabled for this vault" else "Not enabled for this vault",
            16f
        ))
        addView(spacer(6f))
        addView(Text.body(
            app,
            "Biometric unlock keeps a copy of this vault's derived unlock key wrapped by an " +
                "Android Keystore key that needs a fresh biometric confirmation. " +
                "The passphrase still opens the vault and is never stored. " +
                "Deleting the envelope, changing biometric enrolment or resetting the Keystore " +
                "only means you type your passphrase again.",
            12.5f,
            Ui.Colors.textSecondary
        ))
        if (bioGloballyOn && bioVaultId != null && bioVaultId != vault.id) {
            addView(spacer(6f))
            addView(Text.body(app, "Enabled for another vault on this device.", 12f, Ui.Colors.warning))
        }
        addView(spacer(10f))
        addView(secondaryButton(if (bioEnrolled) "Re-enable / replace" else "Enable biometric unlock") {
            val currentKeys = sessionKeys
            if (currentKeys == null) {
                toast("Unlock the vault first")
            } else {
                BiometricGate.enrol(
                    activity = app,
                    vaultId = vault.id,
                    keys = currentKeys,
                    onDone = { ok, reason ->
                        if (ok) {
                            toast("Biometric unlock enabled")
                            record(AuditLog.Event.VAULT_OPENED, "biometric unlock enabled")
                            rerender()
                        } else {
                            toast(reason ?: "Biometric unlock was not enabled")
                        }
                    }
                )
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        if (bioEnrolled || bioGloballyOn) {
            addView(spacer(8f))
            addView(secondaryButton("Disable biometric unlock") {
                AndroidCrypto.clearBiometricEnvelope(app)
                record(AuditLog.Event.VAULT_LOCKED, "biometric unlock disabled")
                toast("Biometric unlock disabled")
                rerender()
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
    }))
    col.addView(spacer(14f))

    // Session
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.label(app, "Session"))
        addView(spacer(8f))
        addView(Text.body(app, "Unlocked ${session.unlockedForMillis() / 1000}s ago\nAuto-lock after ${timeoutLabel(session.autoLockTimeoutMillis)} idle\n" + (if (session.lockOnBackground) "Locks on leaving the app" else "Stays unlocked in background"), 13f))
        addView(spacer(10f))
        addView(secondaryButton("Lock now") { lock() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    }))
    col.addView(spacer(24f))
}

/** Settings tab: appearance, vault controls, about. */
fun VaultApp.renderSettingsTab(frame: FrameLayout) {
    val app = this
    val scroll = tabContainer(frame)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return

    col.addView(Text.title(this, "Settings", 26f))
    col.addView(spacer(16f))

    // Appearance
    col.addView(Text.label(this, "Appearance"))
    col.addView(spacer(8f))
    val themeRow = row()
    for ((label, mode) in listOf("Dark" to Ui.THEME_DARK, "AMOLED" to Ui.THEME_AMOLED, "Light" to Ui.THEME_LIGHT)) {
        val selected = Ui.Colors.mode == mode
        val b = secondaryButton(label) {
            Ui.Colors.mode = mode
            AndroidCrypto.themeMode = mode
            goHome(4)
        }.apply {
            if (selected) background = Ui.accentPanel(app, 16f, 0x44)
        }
        b.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        themeRow.addView(b)
        themeRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 8f), 1) })
    }
    col.addView(themeRow)
    col.addView(spacer(10f))

    val accentRow = row()
    for ((i, pair) in Ui.ACCENTS.withIndex()) {
        val dot = TextView(this).apply {
            text = "●"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(pair.second)
            alpha = if (Ui.Colors.accent == pair.second) 1f else 0.45f
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            press()
            setOnClickListener {
                Ui.Colors.accent = pair.second
                AndroidCrypto.accentIndex = i
                goHome(4)
            }
        }
        accentRow.addView(dot)
    }
    col.addView(accentRow)
    col.addView(spacer(18f))

    // Auto-lock
    col.addView(Text.label(this, "Auto-lock after inactivity"))
    col.addView(spacer(8f))
    for ((label, ms) in `in`.evorez.vault.core.session.SessionManager.TIMEOUT_PRESETS) {
        val selected = session.autoLockTimeoutMillis == ms
        col.addView(secondaryButton(label + if (selected) "  ✓" else "") {
            session.autoLockTimeoutMillis = ms
            AndroidCrypto.autoLockMillis = ms
            goHome(4)
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) } })
    }
    col.addView(spacer(10f))

    // Lock on background toggle
    val lockRow = row()
    val checkbox = android.widget.CheckBox(this).apply {
        text = "Lock when leaving the app"
        setTextColor(Ui.Colors.textPrimary)
        textSize = 14f
        isChecked = session.lockOnBackground
        setOnCheckedChangeListener { _, checked ->
            session.lockOnBackground = checked
            AndroidCrypto.lockOnBackground = checked
        }
    }
    lockRow.addView(checkbox)
    col.addView(lockRow)
    col.addView(spacer(18f))

    // Vault management
    col.addView(Text.label(this, "Vault"))
    col.addView(spacer(8f))
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, vault.name, 16f))
        addView(spacer(4f))
        addView(Text.body(app, "${vault.items.size} items · ${store.sizeBytes() / 1024} KB encrypted storage", 13f))
    }))
    col.addView(spacer(10f))
    col.addView(secondaryButton("Create another vault") { render { showCreateVault(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Change master passphrase") { render { showRekey(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Export encrypted backup") { backupNow() }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Export to KeePass (KDBX)") { render { showKdbxExport(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Import from a file") { render { showImport(it) } }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(18f))

    // About
    col.addView(Text.label(this, "About"))
    col.addView(spacer(8f))
    col.addView(Text.body(this,
        "Evorez Vault 1.0.0\n" +
            "Container: EVRX v1 · PBKDF2-HMAC-SHA-256 · AES-256-GCM\n" +
            "App id: in.evorez.vault.agent2 (Agent 2 build)\n" +
            "No account, no telemetry, no network permission.\n" +
            "Licences: see docs/LICENSES.md",
        12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(24f))
}
