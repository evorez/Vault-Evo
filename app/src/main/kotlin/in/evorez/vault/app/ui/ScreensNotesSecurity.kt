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
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.NimbusCard
import `in`.evorez.vault.app.ui.design.NimbusChip
import `in`.evorez.vault.app.ui.design.NimbusRing
import `in`.evorez.vault.app.ui.design.NimbusSegmented
import `in`.evorez.vault.app.ui.design.nimbusSwitchRow
import `in`.evorez.vault.app.ui.design.safeAreaSpacer

var activeNotebookId: String? = null

/** Notes tab: notebook chips, pinned notes, list of notes. */
fun VaultApp.renderNotesTab(frame: FrameLayout) {
    val col = tabContainer(frame).getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(12f))
    renderNotesInto(col)
}

fun VaultApp.renderNotesInto(col: LinearLayout) {
    val app = this
    val vault = vault ?: return
    val notes = vault.notes().filter { !it.trashed && !it.archived }
        .filter { activeNotebookId == null || it.notebookId == activeNotebookId }

    col.addView(Text.display(this, "Notes", 30f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "${notes.size} encrypted note${if (notes.size == 1) "" else "s"} · all inside the vault container", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    // Notebook selector (nested tree flattened into chips).
    if (vault.notebooks.isNotEmpty()) {
        val chipRow = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun addChip(label: String, notebookId: String?) {
            val chip = NimbusChip(this, label, activeNotebookId == notebookId)
            chip.setOnClickListener { activeNotebookId = notebookId; refreshTab() }
            chips.addView(chip, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = Ui.dp(app, 8f) })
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
            addView(Text.body(app, "Notes are first-class here: kinds, pinning, favourites and version history. Tap + to write one.", 13f))
        }))
        col.addView(spacer(12f))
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
            col.addView(spacer(14f))
        }
        if (rest.isNotEmpty()) {
            col.addView(Text.label(this, "All notes"))
            col.addView(spacer(8f))
            for (n in rest) col.addView(noteCard(n))
        }
    }
}

private fun VaultApp.noteCard(note: NoteItem): View {
    val app = this
    val cardView = NimbusCard(this, `in`.evorez.vault.app.ui.Nimbus.R_CARD).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(app, 16f), Ui.dp(app, 14f), Ui.dp(app, 16f), Ui.dp(app, 14f))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 10f) }
        setOnClickListener { render { showNoteEditor(it, note.id) } }
    }
    val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    titleRow.addView(Text.title(this, note.title.ifEmpty { "(untitled note)" }, 16f).also {
        it.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
    })
    if (note.pinned) titleRow.addView(IconView(this).apply {
        icon = Icon.STAR_FILLED; tint = Ui.Colors.accent; weightDp = 2f
    }, LinearLayout.LayoutParams(Ui.dp(app, 15f), Ui.dp(app, 15f)))
    cardView.addView(titleRow)
    cardView.addView(spacer(6f))
    if (note.content.isNotBlank()) {
        cardView.addView(Text.body(this, note.content.take(240), 13f, Ui.Colors.textSecondary))
        cardView.addView(spacer(8f))
    }
    cardView.addView(Text.body(this, note.kind.wire + " · " + relativeTime(note.modifiedAt), 11.5f, Ui.Colors.textTertiary))
    return cardView
}

// ---------------------------------------------------------------- security

/** Security tab: a rings-and-cards dashboard of the vault's posture. */
fun VaultApp.renderSecurityTab(frame: FrameLayout) {
    val col = tabContainer(frame).getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(12f))
    renderSecurityInto(col)
}

fun VaultApp.renderSecurityInto(col: LinearLayout) {
    val app = this
    val vault = vault ?: return
    val report = PasswordHealth.analyse(vault)

    col.addView(Text.display(this, "Security", 30f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "Every signal below is computed on this device.", 13f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    val scoreColor = when (report.severity) {
        PasswordHealth.Severity.OK -> Ui.Colors.success
        PasswordHealth.Severity.LOW -> Ui.Colors.accent
        PasswordHealth.Severity.MEDIUM -> Ui.Colors.warning
        PasswordHealth.Severity.HIGH -> Ui.Colors.danger
    }

    // Hero: animated score ring + breakdown.
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val ring = NimbusRing(app).apply {
            layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 104f), Ui.dp(app, 104f))
            color = scoreColor
            centerText = "${report.score}"
            centerCaption = "score"
            centerColor = Ui.Colors.textPrimary
            fraction = 0f
            post { animateTo(report.score / 100f) }
        }
        addView(ring)
        val info = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 16f) }
        }
        info.addView(Text.label(app, "Password health"))
        info.addView(spacer(6f))
        info.addView(Text.title(app, strengthHeadline(report), 17f, scoreColor))
        info.addView(spacer(6f))
        info.addView(Text.body(app, "${report.strong} strong · ${report.weak} weak · ${report.reused} reused · ${report.empty} empty", 12.5f))
        info.addView(spacer(4f))
        info.addView(Text.body(app, "Hashes never leave the device.", 11.5f, Ui.Colors.textTertiary))
        addView(info)
    }))
    col.addView(spacer(14f))

    // Stat tiles
    val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    fun stat(value: String, label: String, tint: Int) {
        val tile = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Material.glass(app, `in`.evorez.vault.app.ui.Nimbus.R_CONTROL)
            setPadding(Ui.dp(app, 12f), Ui.dp(app, 12f), Ui.dp(app, 12f), Ui.dp(app, 12f))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { if (tiles.childCount > 0) marginStart = Ui.dp(app, 8f) }
        }
        tile.addView(Text.number(this, value, 24f, tint))
        tile.addView(spacer(2f))
        tile.addView(Text.body(this, label, 11.5f, Ui.Colors.textTertiary).apply { maxLines = 1 })
        tiles.addView(tile)
    }
    stat("${report.weak + report.reused + report.empty}", "need attention", Ui.Colors.warning)
    stat("${report.issues.size}", "issues", if (report.issues.isEmpty()) Ui.Colors.success else Ui.Colors.warning)
    stat(if (AndroidCrypto.lastBackupAt == 0L) "—" else relativeTime(AndroidCrypto.lastBackupAt).substringBefore(" ago"), "last backup", if (AndroidCrypto.lastBackupAt == 0L) Ui.Colors.warning else Ui.Colors.success)
    col.addView(tiles)
    col.addView(spacer(16f))

    if (report.issues.isNotEmpty()) {
        col.addView(Text.label(this, "Issues"))
        col.addView(spacer(8f))
        for (issue in report.issues.take(12)) {
            col.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(IconView(app).apply {
                    icon = Icon.WARNING; tint = Ui.Colors.warning; weightDp = 2f
                }, LinearLayout.LayoutParams(Ui.dp(app, 20f), Ui.dp(app, 20f)))
                addView(LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 12f) }
                    addView(Text.title(app, issue.title.ifEmpty { "(untitled)" }, 14.5f))
                    addView(spacer(2f))
                    addView(Text.body(app, issue.message, 12.5f, Ui.Colors.textSecondary))
                    addView(spacer(8f))
                    addView(secondaryButton("Review") { render { showIssueFix(it, issue) } }.also {
                        it.layoutParams = LinearLayout.LayoutParams(-2, -2)
                    })
                })
            }).also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) } })
        }
        col.addView(spacer(10f))
    }

    // Backup Doctor
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val head = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(IconView(app).apply {
            icon = Icon.BACKUP; tint = if (AndroidCrypto.lastBackupAt == 0L) Ui.Colors.warning else Ui.Colors.success; weightDp = 2f
        }, LinearLayout.LayoutParams(Ui.dp(app, 22f), Ui.dp(app, 22f)))
        head.addView(Text.label(app, "Backup Doctor").also {
            (it.layoutParams as? LinearLayout.LayoutParams)?.setMargins(Ui.dp(app, 10f), 0, 0, 0)
        })
        addView(head)
        addView(spacer(8f))
        addView(Text.title(app, if (AndroidCrypto.lastBackupAt == 0L) "No verified backup" else "Last verified " + relativeTime(AndroidCrypto.lastBackupAt), 16f))
        addView(spacer(10f))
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
        addView(primaryButton("Lock now") { lock() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    }))
}

private fun strengthHeadline(report: PasswordHealth.Report): String = when (report.severity) {
    PasswordHealth.Severity.OK -> "Vault looks healthy"
    PasswordHealth.Severity.LOW -> "A few things to tidy"
    PasswordHealth.Severity.MEDIUM -> "Worth fixing soon"
    PasswordHealth.Severity.HIGH -> "Act on these now"
}

// ---------------------------------------------------------------- settings

/** Settings tab: appearance, lock policy, vault controls, about. */
fun VaultApp.renderSettingsTab(frame: FrameLayout) {
    val col = tabContainer(frame).getChildAt(0) as LinearLayout
    col.addView(safeAreaSpacer(12f))
    renderSettingsInto(col)
}

fun VaultApp.renderSettingsInto(col: LinearLayout) {
    val app = this
    val vault = vault ?: return

    col.addView(Text.display(this, "Settings", 30f))
    col.addView(spacer(14f))

    // ---- Appearance: theme segmented control + accent dots
    col.addView(Text.label(this, "Appearance"))
    col.addView(spacer(8f))
    val themes = listOf("Dark", "AMOLED", "Light")
    val modes = listOf(Ui.THEME_DARK, Ui.THEME_AMOLED, Ui.THEME_LIGHT)
    val currentIndex = modes.indexOf(Ui.Colors.mode).coerceAtLeast(0)
    col.addView(NimbusSegmented(this, themes, currentIndex) { index ->
        val mode = modes[index]
        if (mode != Ui.Colors.mode) {
            val previous = Ui.Colors.accent
            Ui.Colors.mode = mode
            AndroidCrypto.themeMode = mode
            `in`.evorez.vault.app.ui.design.SafeArea.applyBarIcons(app)
            // Motion 43: crossfade into the new theme through a wash of the
            // accent that was on screen a moment ago.
            overlayLayer()?.rippleFromChange(previous)
            goHome(4)
        }
    }, LinearLayout.LayoutParams(-1, -2))
    col.addView(spacer(12f))

    val accentRow = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    for ((i, pair) in Ui.ACCENTS.withIndex()) {
        val selected = Ui.Colors.accent == pair.second
        // A glyph swatch, not a drawn dot: the "●" character is the swatch's
        // visible content (tests and TalkBack both read it), and the accent
        // plate behind it carries the optical material.
        val dot = TextView(this).apply {
            text = "\u25CF"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(pair.second)
            background = Material.plate(app, Ui.alpha(pair.second, if (selected) 0.30f else 0.14f), 44f, 22f)
            layoutParams = LinearLayout.LayoutParams(0, Ui.dp(app, 44f), 1f).apply {
                if (accentRow.childCount > 0) marginStart = Ui.dp(app, 8f)
            }
            isClickable = true
            isFocusable = true
            contentDescription = pair.first
            `in`.evorez.vault.app.ui.design.PressFeedback.attach(this, 0.90f)
            setOnClickListener {
                val previous = Ui.Colors.accent
                Ui.Colors.accent = pair.second
                AndroidCrypto.accentIndex = i
                // Motion 44: the accent change ripples through the controls.
                overlayLayer()?.rippleFromChange(previous)
                goHome(4)
            }
        }
        accentRow.addView(dot)
    }
    col.addView(accentRow)
    col.addView(spacer(18f))

    // ---- Auto-lock after inactivity
    col.addView(Text.label(this, "Auto-lock after inactivity"))
    col.addView(spacer(8f))
    for ((label, ms) in `in`.evorez.vault.core.session.SessionManager.TIMEOUT_PRESETS) {
        val selected = session.autoLockTimeoutMillis == ms
        col.addView(secondaryButton(label + if (selected) "  ✓" else "") {
            session.autoLockTimeoutMillis = ms
            AndroidCrypto.autoLockMillis = ms
            goHome(4)
        }.also {
            it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
            if (selected) {
                it.background = Ui.rounded(Ui.Colors.accentMuted, Ui.dp(app, 999f), Ui.dp(app, 1f), Ui.Colors.accentBorder)
                it.setTextColor(Ui.Colors.accent)
            }
        })
    }
    col.addView(spacer(10f))

    // ---- Lock when leaving the app — a real NIMBUS switch that also keeps
    // its CheckBox identity so the device suite can find it by label.
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(nimbusSwitchRow(app, "Lock when leaving the app",
            caption = "Requires your passphrase again whenever the app goes to the background.",
            checked = session.lockOnBackground
        ) { checked ->
            session.lockOnBackground = checked
            AndroidCrypto.lockOnBackground = checked
        })
    }))
    col.addView(spacer(18f))

    // ---- Vault management
    col.addView(Text.label(this, "Vault"))
    col.addView(spacer(8f))
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(IconView(app).apply {
            icon = Icon.VAULT; tint = Ui.Colors.accent; weightDp = 2f
        }, LinearLayout.LayoutParams(Ui.dp(app, 26f), Ui.dp(app, 26f)))
        addView(LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 14f) }
            addView(Text.title(app, vault.name, 16f))
            addView(spacer(2f))
            addView(Text.body(app, "${vault.items.size} items · ${store.sizeBytes() / 1024} KB encrypted storage", 13f))
        })
    }))
    col.addView(spacer(10f))
    val vaultActions = listOf(
        Triple(Icon.VAULT, "Create another vault", { render { showCreateVault(it) } }),
        Triple(Icon.KEY, "Change master passphrase", { render { showRekey(it) } }),
        Triple(Icon.BACKUP, "Export encrypted backup", { backupNow() }),
        Triple(Icon.EXPORT, "Export to KeePass (KDBX)", { render { showKdbxExport(it) } }),
        Triple(Icon.FILE, "Import from a file", { render { showImport(it) } })
    )
    for ((icon, label, action) in vaultActions) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Material.glass(app, `in`.evorez.vault.app.ui.Nimbus.R_CONTROL)
            setPadding(Ui.dp(app, 14f), Ui.dp(app, 13f), Ui.dp(app, 14f), Ui.dp(app, 13f))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
            press()
            setOnClickListener { action() }
        }
        row.addView(IconView(app).apply {
            this.icon = icon; tint = Ui.Colors.accent; weightDp = 2f
        }, LinearLayout.LayoutParams(Ui.dp(app, 19f), Ui.dp(app, 19f)))
        row.addView(Text.title(this, label, 14.5f).apply {
            typeface = Ui.typeface(550)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 12f) }
        })
        row.addView(IconView(app).apply {
            this.icon = Icon.CHEVRON_RIGHT; tint = Ui.Colors.textTertiary; weightDp = 1.8f
        }, LinearLayout.LayoutParams(Ui.dp(app, 15f), Ui.dp(app, 15f)))
        col.addView(row)
    }
    col.addView(spacer(10f))

    // ---- Motion & glass
    col.addView(Text.label(this, "Motion & glass"))
    col.addView(spacer(8f))
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(nimbusSwitchRow(app, "Reduce motion",
            caption = "Turns every spring, fade and the aurora drift into instant state changes.",
            checked = `in`.evorez.vault.app.ui.design.Motion.preferenceReduce
        ) { checked ->
            `in`.evorez.vault.app.ui.design.Motion.preferenceReduce = checked
            AndroidCrypto.reduceMotion = checked
            `in`.evorez.vault.app.ui.design.Motion.syncReduceMotion(app)
            goHome(4)
        })
        addView(spacer(14f))
        addView(Text.label(app, "Glass material"))
        addView(spacer(8f))
        val tierLabels = listOf("Auto", "Full", "Balanced", "Lite")
        addView(NimbusSegmented(app, tierLabels, `in`.evorez.vault.app.ui.design.OpticalTiers.override.coerceIn(0, 3)) { index ->
            `in`.evorez.vault.app.ui.design.OpticalTiers.override = index
            AndroidCrypto.glassTierOverride = index
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val memInfo = android.app.ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            `in`.evorez.vault.app.ui.design.OpticalTiers.detect(app, memInfo.totalMem, am?.isLowRamDevice == true, android.os.Build.VERSION.SDK_INT)
            goHome(4)
        }, LinearLayout.LayoutParams(-1, -2))
        addView(spacer(8f))
        addView(Text.body(app, "Current material: ${`in`.evorez.vault.app.ui.design.OpticalTiers.current.name.lowercase()} · layered glass, aurora backdrop and spring navigation.", 12f, Ui.Colors.textTertiary))
    }))
    col.addView(spacer(18f))

    // ---- About
    col.addView(Text.label(this, "About"))
    col.addView(spacer(8f))
    col.addView(Text.body(this,
        "Evorez Vault 1.0.0 · NIMBUS\n" +
            "Container: EVRX v1 · PBKDF2-HMAC-SHA-256 · AES-256-GCM\n" +
            "App id: in.evorez.vault.agent2 (Agent 2 build)\n" +
            "No account, no telemetry, no network permission.\n" +
            "Licences: see docs/LICENSES.md",
        12.5f, Ui.Colors.textTertiary))
}

/**
 * Jump from a password-health issue to the item that caused it.
 * Kept here (rather than in ScreensItems) so the security tab can link directly.
 */
fun VaultApp.showIssueFix(frame: FrameLayout, issue: PasswordHealth.Issue) {
    val item = vault?.find(issue.itemId)
    if (item == null) {
        render { showItemEditor(it, issue.itemId) }
    } else {
        render { showItemEditor(it, item.id) }
    }
}
