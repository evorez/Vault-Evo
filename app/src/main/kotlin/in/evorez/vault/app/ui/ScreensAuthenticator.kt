package `in`.evorez.vault.app.ui

import android.app.Activity
import android.content.Intent
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.app.qr.QrView
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.model.AuthenticatorGroup
import `in`.evorez.vault.core.model.TotpAlgorithm
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.otp.AuthenticatorOps
import `in`.evorez.vault.core.qr.QrCode
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.design.NimbusCard
import `in`.evorez.vault.app.ui.design.NimbusRing
import `in`.evorez.vault.app.ui.design.PressFeedback
import `in`.evorez.vault.app.ui.design.NimbusSegmented
import `in`.evorez.vault.app.ui.design.nimbusSecondaryButton
import `in`.evorez.vault.app.ui.design.safeAreaSpacer

/**
 * The authenticator tab.
 *
 * Every way of adding an entry is here: scan a QR with the camera (explicit
 * tap only — see ScreensQrScan), import a QR from a picked image, or type the
 * secret by hand. Entries can be grouped, can show their own `otpauth://` QR
 * for moving to another device, and the whole set can be exported as an
 * encrypted container.
 */
fun VaultApp.showAuthenticator(frame: FrameLayout) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
        addView(column())
    }
    frame.addView(scroll)
    val col = scroll.getChildAt(0) as LinearLayout
    val vault = vault ?: return

    col.addView(safeAreaSpacer(8f))
    col.addView(Text.label(this, "Authenticator"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "One-time codes", 24f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, "Computed on-device with HMAC; nothing is sent anywhere.", 12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    // ---- Add actions ------------------------------------------------------
    col.addView(primaryButton("Scan QR code") {
        render { showQrScan(it, "Point the camera at the authenticator QR code") }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Enter manually") {
        render { showManualOtpEntry(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Import QR from image") {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        launchExternalPicker(intent, REQUEST_PICK_PHOTO_QR)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Manage groups") {
        render { showAuthenticatorGroups(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Export authenticator (encrypted)") {
        render { showOtpExport(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(16f))

    // ---- Entries, grouped -------------------------------------------------
    val sections = vault.authenticatorSections()
    if (sections.isEmpty() || sections.all { it.second.isEmpty() }) {
        col.addView(Text.body(this, "No authenticator entries yet.", 13.5f))
    } else {
        data class OtpRow(val item: TotpItem, val code: TextView, val countdown: TextView, val ring: NimbusRing, val period: TextView)
        val rows = ArrayList<OtpRow>()

        fun addRow(item: TotpItem) {
            val copyGlyph = IconView(this).apply {
                this.icon = Icon.COPY; tint = Ui.Colors.textSecondary; weightDp = 1.9f
                layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 18f), Ui.dp(app, 18f))
            }
            val codeView = TextView(this).apply {
                text = "------"
                textSize = 27f
                typeface = Ui.mono
                setTextColor(Ui.Colors.textPrimary)
                // No letter-spacing: the code must read as one exact string.
                letterSpacing = 0f
                includeFontPadding = false
            }
            val countdownView = TextView(this).apply {
                text = "--"; textSize = 12f; setTextColor(Ui.Colors.textTertiary)
            }
            val periodView = TextView(this).apply {
                text = "${item.period} s period"; textSize = 11.5f; setTextColor(Ui.Colors.textTertiary)
            }
            val ring = NimbusRing(app, 4f).apply {
                layoutParams = LinearLayout.LayoutParams(Ui.dp(app, 40f), Ui.dp(app, 40f))
                color = Ui.Colors.accent
                fraction = 1f
            }
            val cardView = NimbusCard(app, `in`.evorez.vault.app.ui.Nimbus.R_CARD).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(app, 16f), Ui.dp(app, 14f), Ui.dp(app, 14f), Ui.dp(app, 14f))
                addView(ring)
                val textCol = LinearLayout(app).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 14f) }
                }
                // Title is the issuer (or the account label when there is no
                // issuer) as its own TextView; the account label sits under it
                // when it adds information.  Keeping them separate means either
                // can be read exactly by TalkBack and by the device suite.
                val rowTitle = item.issuer.ifEmpty { item.title }
                textCol.addView(Text.title(app, rowTitle, 14.5f))
                if (item.title.isNotBlank() && item.title != rowTitle) {
                    textCol.addView(Text.body(app, item.title, 12f, Ui.Colors.textTertiary).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
                textCol.addView(spacer(4f))
                textCol.addView(codeView)
                textCol.addView(spacer(4f))
                val meta = LinearLayout(app).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                meta.addView(countdownView)
                meta.addView(periodView.also {
                    (it.layoutParams as? LinearLayout.LayoutParams)?.setMargins(Ui.dp(app, 8f), 0, 0, 0)
                })
                textCol.addView(meta)
                addView(textCol)
            }
            // Tapping the card opens the entry's actions (QR, group, delete);
            // the copy glyph is a one-tap shortcut that copies the live code
            // and pulses in confirmation.
            cardView.setOnClickListener { showOtpActions(item) }
            val glyphWrap = FrameLayout(app).apply {
                background = Material.glass(app, 999f)
                setPadding(Ui.dp(app, 10f), Ui.dp(app, 10f), Ui.dp(app, 10f), Ui.dp(app, 10f))
                isClickable = true
                addView(copyGlyph)
                PressFeedback.attach(this, 0.92f)
                setOnClickListener {
                    val code = AuthenticatorOps.codeFor(item, System.currentTimeMillis() / 1000L)
                    if (code != null) {
                        copySecret(item.title, code)
                        record(AuditLog.Event.OTP_COPIED, item.title)
                    }
                    PressFeedback.pulse(this)
                    Motion.tick(this)
                }
            }
            cardView.removeView(copyGlyph)
            cardView.addView(glyphWrap)
            // Attach the row (this is the line that makes the entry visible:
            // the groups below only add section labels).
            col.addView(cardView)
            col.addView(spacer(10f))
            rows += OtpRow(item, codeView, countdownView, ring, periodView)
        }

        for ((group, items) in sections) {
            if (items.isEmpty()) continue
            col.addView(Text.label(this, group?.name?.uppercase() ?: "UNGROUPED"))
            col.addView(spacer(8f))
            for (item in items) addRow(item)
            col.addView(spacer(6f))
        }

        fun refreshCodes() {
            val now = System.currentTimeMillis()
            val unixSeconds = now / 1000L
            for (row in rows) {
                val fresh = AuthenticatorOps.codeFor(row.item, unixSeconds) ?: "------"
                if (row.code.text.toString() != fresh) {
                    // Cross-fade a new code in instead of blinking it.
                    row.code.text = fresh
                    if (!Motion.reduceMotion) {
                        row.code.alpha = 0.35f
                        row.code.animate().alpha(1f).setDuration(260L).setInterpolator(Motion.easeOut).start()
                    }
                }
                if (row.item.kind == "hotp") {
                    row.countdown.text = "HOTP · counter ${row.item.counter}"
                    row.ring.fraction = 1f
                } else {
                    val remaining = `in`.evorez.vault.core.auth.Otp.secondsRemaining(row.item.period, now)
                    row.countdown.text = "$remaining s"
                    // The ring drains continuously and refills on rollover.
                    val fraction = remaining / row.item.period.toFloat()
                    row.ring.fraction = fraction.coerceIn(0f, 1f)
                    row.ring.color = if (remaining <= 5) Ui.Colors.warning else Ui.Colors.accent
                }
            }
        }
        refreshCodes()
        onTick = { refreshCodes() }
    }

    col.addView(spacer(12f))
    col.addView(secondaryButton("Back") { goHome(1) }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, -2)
    })
    col.addView(spacer(24f))
}

// ---------------------------------------------------------------- add steps

/** Manual OTP entry: label, issuer, secret, digits, period, algorithm, kind. */
fun VaultApp.showManualOtpEntry(frame: FrameLayout) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Add manually"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Authenticator entry", 22f))
    col.addView(spacer(14f))

    val labelField = field("Label (e.g. alice@example.com)", "")
    val issuerField = field("Issuer (e.g. GitHub)", "")
    val secretField = field("Secret (base32)", "")
    val digitsField = field("Digits (6-8)", "6")
    val periodField = field("Period seconds", "30")
    col.addView(labelField); col.addView(spacer(10f))
    col.addView(issuerField); col.addView(spacer(10f))
    col.addView(secretField); col.addView(spacer(10f))
    col.addView(digitsField); col.addView(spacer(10f))
    col.addView(periodField); col.addView(spacer(10f))

    var selectedKind = "totp"
    val kindButtons = ArrayList<Pair<String, TextView>>()
    val kindRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    for (value in listOf("totp", "hotp", "steam")) {
        val b = secondaryButton(value.uppercase()) {
            selectedKind = value
            for ((v, view) in kindButtons) view.alpha = if (v == selectedKind) 1f else 0.45f
        }
        b.layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        kindButtons += value to b
        kindRow.addView(b)
    }
    kindButtons.first().second.alpha = 1f
    col.addView(Text.body(this, "Type", 12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(6f))
    col.addView(kindRow)
    col.addView(spacer(14f))

    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Add entry") {
        val label = labelField.text.toString().trim()
        val issuer = issuerField.text.toString().trim()
        val secret = secretField.text.toString().trim()
        val digits = digitsField.text.toString().trim().toIntOrNull() ?: 6
        val period = periodField.text.toString().trim().toIntOrNull() ?: 30
        val built = runCatching {
            AuthenticatorOps.entryFromManual(
                label = label, issuer = issuer, secret = secret,
                digits = digits, period = period,
                algorithm = TotpAlgorithm.SHA1, kind = selectedKind
            )
        }.getOrNull()
        if (built == null) {
            errorView.text = "Check the label and the base32 secret."
            return@primaryButton
        }
        var updated = vault ?: return@primaryButton
        updated = updated.copy(items = updated.items + built)
        this.vault = updated
        if (saveVault()) {
            record(AuditLog.Event.ITEM_CREATED, built.title, "authenticator (manual)")
            toast("Entry added")
            render { showAuthenticator(it) }
        } else {
            errorView.text = "Could not save the vault."
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { render { showAuthenticator(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/** Actions for one entry: copy, show its QR, move group, delete, advance HOTP. */
private fun VaultApp.showOtpActions(item: TotpItem) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    render { frame ->
        frame.removeAllViews()
        frame.addView(scroll)
        val col = column()
        scroll.addView(col)

        col.addView(`in`.evorez.vault.app.ui.design.nimbusBackButton(this, "Back") { render { showAuthenticator(it) } })
        col.addView(spacer(14f))
        col.addView(Text.label(this, "Authenticator entry"))
        col.addView(spacer(6f))
        col.addView(Text.title(this, item.issuer.ifEmpty { item.title }, 22f))
        col.addView(spacer(10f))
        col.addView(card(Text.body(this,
            "Type: ${item.kind.uppercase()} · ${item.digits} digits · ${item.period} s · ${item.algorithm.wire}",
            12.5f, Ui.Colors.textSecondary)))
        col.addView(spacer(14f))

        col.addView(primaryButton("Copy current code") {
            val code = AuthenticatorOps.codeFor(item, System.currentTimeMillis() / 1000L)
            if (code == null) {
                toast("This entry has no valid secret")
            } else {
                copySecret(item.title, code)
                record(AuditLog.Event.OTP_COPIED, item.title)
                if (item.isHotp) {
                    // HOTP advances after a code is used.
                    val next = AuthenticatorOps.advanceCounter(item)
                    vault = vault?.let { v ->
                        v.copy(items = v.items.map { old ->
                            if (old is TotpItem && old.id == next.id) next else old
                        })
                    }
                    saveVault()
                }
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(8f))

        col.addView(secondaryButton("Show QR (to move to another device)") {
            render { showOtpQr(it, item) }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(8f))

        if (vault?.authenticatorGroups?.isNotEmpty() == true) {
            col.addView(secondaryButton("Move to group") { render { showGroupPicker(it, item) } }
                .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            col.addView(spacer(8f))
        }

        col.addView(secondaryButton("Delete entry") {
            val current = vault ?: return@secondaryButton
            vault = current.copy(items = current.items.map { old ->
                if (old is TotpItem && old.id == item.id) old.copy(trashed = true) else old
            })
            if (saveVault()) {
                record(AuditLog.Event.ITEM_DELETED, item.title, "authenticator")
                render { showAuthenticator(it) }
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(8f))
        col.addView(secondaryButton("Back") { render { showAuthenticator(it) } }
            .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(24f))
    }
}

/**
 * Displays the entry's `otpauth://` URI as a QR, behind an explicit "Show QR"
 * confirmation so the secret is not put on screen without a deliberate tap.
 */
fun VaultApp.showOtpQr(frame: FrameLayout, item: TotpItem) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "OTP QR"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, item.issuer.ifEmpty { item.title }, 22f))
    col.addView(spacer(4f))
    col.addView(Text.body(this,
        "This QR contains the secret. Anyone who scans it can generate codes — show it only when you are moving the entry to another device.",
        12.5f, Ui.Colors.warning))
    col.addView(spacer(14f))

    val qr = QrView(this)
    qr.layoutParams = LinearLayout.LayoutParams(-1, Ui.dp(this, 300f))
    qr.setMatrix(QrCode.encode(AuthenticatorOps.uriFor(item), QrCode.Ecc.M), 0xFF000000.toInt(), 0xFFFFFFFF.toInt())
    col.addView(qr)
    col.addView(spacer(14f))

    col.addView(secondaryButton("Back") { render { showAuthenticator(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/** Picks a group to move an entry into (or back to ungrouped). */
fun VaultApp.showGroupPicker(frame: FrameLayout, item: TotpItem) {
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)
    col.addView(Text.label(this, "Move to group"))
    col.addView(spacer(10f))
    val groups = vault?.authenticatorGroups ?: emptyList()
    for (g in groups) {
        col.addView(secondaryButton(g.name.ifEmpty { "Group" }) {
            vault = vault?.let { AuthenticatorOps.moveToGroup(it, item.id, g.id) }
            if (saveVault()) {
                toast("Moved to ${g.name}")
                render { showAuthenticator(it) }
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        col.addView(spacer(8f))
    }
    col.addView(secondaryButton("No group") {
        vault = vault?.let { AuthenticatorOps.moveToGroup(it, item.id, null) }
        if (saveVault()) render { showAuthenticator(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Back") { render { showAuthenticator(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

/** Group management: create and remove groups. */
fun VaultApp.showAuthenticatorGroups(frame: FrameLayout) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Groups"))
    col.addView(spacer(10f))
    val nameField = field("New group name", "")
    col.addView(nameField)
    col.addView(spacer(8f))
    col.addView(primaryButton("Create group") {
        val name = nameField.text.toString().trim()
        if (name.isEmpty()) {
            toast("Enter a group name")
            return@primaryButton
        }
        vault = vault?.let { AuthenticatorOps.addGroup(it, name).first }
        if (saveVault()) render { showAuthenticatorGroups(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(16f))

    val groups = vault?.authenticatorGroups ?: emptyList()
    if (groups.isEmpty()) {
        col.addView(Text.body(this, "No groups yet.", 13f))
    } else {
        for (g in groups) {
            col.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(Text.title(app, g.name.ifEmpty { "Group" }, 15f))
                addView(spacer(4f))
                addView(Text.body(app, "${vault?.totps()?.count { it.groupId == g.id } ?: 0} entries", 12f, Ui.Colors.textTertiary))
                addView(spacer(6f))
                addView(secondaryButton("Remove group") {
                    vault = vault?.let { AuthenticatorOps.removeGroup(it, g.id) }
                    if (saveVault()) render { showAuthenticatorGroups(it) }
                }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            }))
            col.addView(spacer(10f))
        }
    }
    col.addView(spacer(8f))
    col.addView(secondaryButton("Back") { render { showAuthenticator(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/**
 * Encrypted authenticator export. The entry document is sealed with the vault
 * container format under a passphrase the user chooses here, so the file is
 * useless without it.
 */
fun VaultApp.showOtpExport(frame: FrameLayout) {
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(0x00000000)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Export"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Encrypted authenticator export", 20f))
    col.addView(spacer(6f))
    col.addView(Text.body(this,
        "The export is encrypted with a passphrase you choose. Without it the file cannot be read.",
        12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    val passField = field("Export passphrase", "", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val errorView = Text.body(this, "", 13f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Export to file") {
        val pass = passField.text.toString()
        if (pass.length < 8) {
            errorView.text = "Use a passphrase of at least 8 characters."
            return@primaryButton
        }
        val current = vault ?: return@primaryButton
        val json = AuthenticatorOps.exportJson(current)
        // Seal the JSON as a payload inside the same container format the vault
        // uses, so the export is protected by exactly the same construction.
        val sealed = runCatching {
            `in`.evorez.vault.core.format.VaultCodec.sealWithPayload(
                current, json.toByteArray(Charsets.UTF_8), pass.toCharArray(), null
            )
        }.getOrNull()
        if (sealed == null) {
            errorView.text = "Could not create the export container."
            return@primaryButton
        }
        val ok = writeExportFile("evorez-authenticator-" + System.currentTimeMillis() + ".evrx-otp", sealed)
        if (ok) {
            record(AuditLog.Event.BACKUP_EXPORTED, "authenticator export")
            toast("Export saved")
            render { showAuthenticator(it) }
        } else {
            errorView.text = "Could not write the export file."
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Back") { render { showAuthenticator(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/** Writes an encrypted export to the app's own external files directory. */
private fun VaultApp.writeExportFile(name: String, bytes: ByteArray): Boolean = try {
    val dir = getExternalFilesDir(null) ?: filesDir
    val file = java.io.File(dir, name)
    file.writeBytes(bytes)
    true
} catch (t: Throwable) {
    false
}
