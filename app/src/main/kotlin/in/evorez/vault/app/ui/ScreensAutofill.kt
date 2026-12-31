package `in`.evorez.vault.app.ui

import android.content.pm.PackageManager
import android.graphics.Typeface
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.autofill.AutofillDiagnostics
import `in`.evorez.vault.app.autofill.TrustEvidence
import `in`.evorez.vault.app.autofill.TrustedBrowsers
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.core.model.AppBinding
import `in`.evorez.vault.core.model.LoginItem

/**
 * Autofill security screen: the in-app switch, strict hardware-backed mode,
 * trusted browsers (certificate-pinned), recent autofill decisions and the
 * certificate-pinned app bindings stored on logins.
 */
fun VaultApp.showAutofillSecurity(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val scroll = ScrollView(this).also { it.isFillViewport = true; it.setBackgroundColor(Ui.Colors.background) }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(spacer(18f))
    col.addView(TextView(this).apply {
        text = "AUTOFILL SECURITY"
        textSize = 12f
        letterSpacing = 0.3f
        setTextColor(Ui.Colors.accent)
        typeface = Ui.typeface(Typeface.BOLD)
    })
    col.addView(spacer(8f))
    col.addView(Text.title(this, "Who may be filled", 24f))
    col.addView(spacer(8f))
    col.addView(Text.body(this,
        "Evorez Vault only offers a login while this vault is unlocked in the app, and only when the caller can be verified. " +
            "A native app must match a login's pinned signing certificate; a web page must be shown by the system browser, a " +
            "browser you pin below, or an app the operating system says owns the domain.",
        12.5f, Ui.Colors.textSecondary))
    col.addView(spacer(16f))

    // In-app switch
    val on = AndroidCrypto.autofillEnabled(app)
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, if (on) "Autofill switch: on" else "Autofill switch: off", 16f))
        addView(spacer(8f))
        addView(secondaryButton(if (on) "Turn autofill off" else "Turn autofill on") {
            AndroidCrypto.setAutofillEnabled(app, !on)
            if (on) `in`.evorez.vault.app.autofill.AutofillSessionCache.clear()
            toast(if (on) "Autofill turned off" else "Autofill turned on")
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
    }))
    col.addView(spacer(14f))

    // Strict mode
    val strict = AndroidCrypto.autofillRequireHardwareBacked(app)
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, if (strict) "Strict mode: on" else "Strict mode: off", 16f))
        addView(spacer(4f))
        addView(Text.body(app,
            if (strict) "Autofill is only served when this device's Keystore key is hardware-backed."
            else "Strict mode refuses autofill on devices with a software-only Keystore. Turn it on for the strongest posture.",
            12.5f, Ui.Colors.textSecondary))
        addView(spacer(8f))
        addView(secondaryButton(if (strict) "Turn strict mode off" else "Turn strict mode on") {
            AndroidCrypto.setAutofillRequireHardwareBacked(app, !strict)
            rerender()
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    }))
    col.addView(spacer(14f))

    // Trusted browsers
    col.addView(Text.label(this, "Trusted browsers (certificate-pinned)"))
    col.addView(spacer(8f))
    val trusted = TrustedBrowsers.list(app)
    if (trusted.isEmpty()) {
        col.addView(Text.body(this, "No extra browsers pinned. The system's default browser is trusted automatically.", 12.5f, Ui.Colors.textTertiary))
    } else {
        for (b in trusted) {
            col.addView(card(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(Text.title(app, b.packageName, 14f))
                addView(spacer(3f))
                addView(Text.body(app, "cert " + (b.certificateSha256.firstOrNull()?.take(24) ?: "?") + "…", 11.5f, Ui.Colors.textTertiary))
                addView(spacer(8f))
                addView(secondaryButton("Remove") {
                    TrustedBrowsers.remove(app, b.packageName)
                    rerender()
                }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
            }).also { it.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) } })
        }
    }
    col.addView(spacer(6f))
    col.addView(Text.body(this,
        "Add a browser by typing its package name. Its current signing certificate is read from the system and pinned, so a " +
            "sideloaded copy with the same package name will not match.",
        11.5f, Ui.Colors.textTertiary))
    col.addView(spacer(6f))
    val pkgField = field("Browser package (e.g. com.brave.browser)")
    val browserErr = Text.body(this, "", 12.5f, Ui.Colors.danger)
    col.addView(pkgField)
    col.addView(spacer(6f))
    col.addView(browserErr)
    col.addView(spacer(4f))
    col.addView(secondaryButton("Pin this browser") {
        val pkg = pkgField.text.toString().trim()
        when {
            pkg.isEmpty() -> browserErr.text = "Enter a package name."
            !isInstalled(pkg) -> browserErr.text = "No app with that package name is installed or visible."
            else -> {
                val certs = TrustEvidence.signingCertificateFingerprints(app, pkg)
                if (certs.isEmpty()) {
                    browserErr.text = "Could not read that app's signing certificate."
                } else {
                    TrustedBrowsers.add(app, pkg, certs)
                    toast("Pinned $pkg")
                    rerender()
                }
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(16f))

    // App bindings (logins <-> applications)
    col.addView(Text.label(this, "App links (certificate-pinned)"))
    col.addView(spacer(8f))
    val logins = vault.logins().filter { !it.trashed }
    if (logins.isEmpty()) {
        col.addView(Text.body(this, "No logins yet. App links appear here once you add a login.", 12.5f, Ui.Colors.textTertiary))
    } else {
        for (login in logins) col.addView(appBindingCard(login))
    }
    col.addView(spacer(16f))

    // Recent decisions
    col.addView(Text.label(this, "Recent autofill decisions (this session only)"))
    col.addView(spacer(8f))
    val recent = AutofillDiagnostics.recent()
    if (recent.isEmpty()) {
        col.addView(Text.body(this, "No autofill requests yet in this session.", 12.5f, Ui.Colors.textTertiary))
    } else {
        for (e in recent.take(12)) {
            col.addView(Text.body(this,
                (if (e.served) "✓ " else "✕ ") + (e.packageName ?: "(no package)") +
                    (if (e.domain != null) " → ${e.domain}" else "") +
                    " · " + (e.refusal ?: "${e.candidateCount} offered"),
                11.5f,
                if (e.served) Ui.Colors.success else Ui.Colors.textTertiary))
            col.addView(spacer(3f))
        }
    }
    col.addView(spacer(20f))

    // Passkeys (Phase 3B)
    col.addView(Text.label(this, "Passkeys"))
    col.addView(spacer(8f))
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val count = `in`.evorez.vault.core.webauthn.PasskeyOps.all(vault).size
        addView(Text.title(app, "$count passkey(s) in this vault", 16f))
        addView(spacer(4f))
        addView(Text.body(app,
            "Passkeys sign in to websites without a password. Android offers them through Credential Manager while the vault is unlocked.",
            12.5f, Ui.Colors.textSecondary))
        addView(spacer(8f))
        addView(secondaryButton("Manage passkeys") { render { showPasskeys(it) } }
            .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    }))
    col.addView(spacer(16f))

    col.addView(secondaryButton("Back") { goHome(3) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

private fun VaultApp.isInstalled(pkg: String): Boolean = try {
    packageManager.getApplicationInfo(pkg, 0)
    true
} catch (t: Throwable) {
    false
}

private fun VaultApp.appBindingCard(login: LoginItem): View {
    val app = this
    val cardView = card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, login.title.ifEmpty { "(untitled)" }, 14.5f))
        addView(spacer(4f))
        if (login.appBindings.isEmpty()) {
            addView(Text.body(app, "No app linked — web autofill only.", 12f, Ui.Colors.textTertiary))
        } else {
            for (b in login.appBindings) {
                addView(Text.body(app, "${b.packageName}  ·  cert ${b.certificateSha256.firstOrNull()?.take(16) ?: "?"}…", 12f, Ui.Colors.textSecondary))
                addView(spacer(2f))
            }
        }
        addView(spacer(8f))
        val field = field("App package to link (e.g. com.example.bank)")
        addView(field)
        addView(spacer(6f))
        val err = Text.body(app, "", 12f, Ui.Colors.danger)
        addView(err)
        addView(spacer(4f))
        addView(secondaryButton("Link app by signing certificate") {
            val pkg = field.text.toString().trim()
            when {
                pkg.isEmpty() -> err.text = "Enter a package name."
                !isInstalled(pkg) -> err.text = "No app with that package name is installed or visible."
                else -> {
                    val certs = TrustEvidence.signingCertificateFingerprints(app, pkg)
                    if (certs.isEmpty()) {
                        err.text = "Could not read that app's signing certificate."
                    } else {
                        val binding = AppBinding(pkg, certs, displayName = pkg, verifiedAt = System.currentTimeMillis())
                        val ok = edit { v ->
                            v.copy(items = v.items.map { item ->
                                if (item.id == login.id && item is LoginItem) {
                                    item.copy(appBindings = item.appBindings.filterNot { it.packageName.equals(pkg, true) } + binding)
                                } else item
                            })
                        }
                        if (ok) {
                            record(`in`.evorez.vault.core.audit.AuditLog.Event.ITEM_UPDATED, login.title, "linked $pkg")
                            toast("Linked $pkg to ${login.title.ifEmpty { "login" }}")
                            rerender()
                        } else {
                            err.text = "Could not save the vault."
                        }
                    }
                }
            }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        if (login.appBindings.isNotEmpty()) {
            addView(spacer(6f))
            addView(secondaryButton("Remove all app links") {
                edit { v ->
                    v.copy(items = v.items.map { item ->
                        if (item.id == login.id && item is LoginItem) item.copy(appBindings = emptyList()) else item
                    })
                }
                rerender()
            }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        }
    })
    cardView.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
    return cardView
}
