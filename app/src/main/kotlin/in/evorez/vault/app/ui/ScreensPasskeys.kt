package `in`.evorez.vault.app.ui

import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.IconView
import `in`.evorez.vault.app.ui.design.nimbusBackButton
import `in`.evorez.vault.app.ui.design.nimbusScroll
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.webauthn.PasskeyOps

/**
 * Passkey management (Phase 3B).
 *
 * Lists every passkey in the vault grouped by relying party, allows creating a
 * passkey for a website through the same registration path the system
 * Credential Manager provider uses, and allows deleting a passkey. The list
 * never shows private key material.
 */
fun VaultApp.showPasskeys(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Back to security") { render { showAutofillSecurity(it) } })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Passkeys"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Passkeys", 24f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(
        this,
        "Passkeys are stored encrypted in the vault. Android offers them through Credential Manager while the vault is unlocked.",
        12.5f, Ui.Colors.textSecondary
    )))
    col.addView(spacer(14f))

    col.addView(primaryButton("Create a passkey") {
        render { showCreatePasskey(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(14f))

    val items = PasskeyOps.all(vault)
    if (items.isEmpty()) {
        col.addView(Text.body(this, "No passkeys yet.", 13f, Ui.Colors.textSecondary))
    } else {
        for (rp in PasskeyOps.relyingParties(vault)) {
            col.addView(Text.label(this, rp))
            col.addView(spacer(6f))
            for (item in items.filter { it.passkey?.relyingParty == rp }) {
                val p = item.passkey!!
                val who = listOfNotNull(p.userName?.takeIf { it.isNotBlank() }, p.userDisplayName?.takeIf { it.isNotBlank() })
                    .distinct().joinToString(" · ").ifBlank { "Passkey" }
                col.addView(card(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    val head = LinearLayout(app).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                    }
                    head.addView(IconView(app).apply {
                        icon = Icon.KEY
                        tint = Ui.Colors.accent
                        weightDp = 2f
                    }, LinearLayout.LayoutParams(Ui.dp(app, 18f), Ui.dp(app, 18f)).apply { marginEnd = Ui.dp(app, 10f) })
                    head.addView(Text.title(app, who, 15f), LinearLayout.LayoutParams(0, -2, 1f))
                    addView(head)
                    addView(spacer(4f))
                    addView(Text.body(app, "Created ${android.text.format.DateFormat.getDateFormat(app).format(p.createdAt)} · used ${p.signCount} time(s)", 12f, Ui.Colors.textTertiary))
                    addView(spacer(8f))
                    addView(secondaryButton("Delete passkey") {
                        val updated = PasskeyOps.delete(vault, item.id)
                        if (edit { updated }) {
                            record(AuditLog.Event.ITEM_DELETED, item.title, detail = "passkey")
                            toast("Passkey deleted")
                            render { showPasskeys(it) }
                        } else {
                            toast("Could not save — check storage")
                        }
                    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
                }))
                col.addView(spacer(8f))
            }
        }
    }
    col.addView(spacer(12f))
    col.addView(Text.body(
        this,
        "To make Evorez Vault the system autofill / credential provider, enable it in Android's credential manager settings.",
        11.5f, Ui.Colors.textTertiary))
    col.addView(spacer(6f))
    col.addView(secondaryButton("Open Android credential settings") {
        try {
            startActivity(android.content.Intent("android.settings.CREDENTIAL_PROVIDER"))
        } catch (t: Throwable) {
            try {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS))
            } catch (t2: Throwable) {
                toast("Open Settings > Passwords & accounts > Credential manager")
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Back to security") { render { showAutofillSecurity(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

/** Creates a passkey for a website the user names, with an explicit origin. */
fun VaultApp.showCreatePasskey(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Cancel") { render { showPasskeys(it) } })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "New passkey"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Create a passkey", 22f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this, "The passkey is bound to the website's domain and only offered to that site.", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(14f))

    val siteField = field("Website (e.g. github.com)", "")
    val userField = field("Account name (e.g. alice@example.com)", "")
    val nameField = field("Display name (optional)", "")
    col.addView(siteField); col.addView(spacer(10f))
    col.addView(userField); col.addView(spacer(10f))
    col.addView(nameField); col.addView(spacer(16f))

    col.addView(primaryButton("Create passkey") {
        val site = siteField.text.toString().trim()
        val host = PasskeyOps.canonicalRp(site)
        if (host == null) {
            toast("Enter a website like github.com")
            return@primaryButton
        }
        val user = userField.text.toString().trim()
        if (user.isEmpty()) {
            toast("Enter an account name")
            return@primaryButton
        }
        val origin = "https://$host"
        val registered = PasskeyOps.register(
            vault = vault,
            rp = host,
            origin = origin,
            userName = user,
            userDisplayName = nameField.text.toString().trim().ifEmpty { user }
        )
        if (registered == null) {
            toast("Could not create a passkey for that site")
            return@primaryButton
        }
        if (edit { registered.vault }) {
            record(AuditLog.Event.ITEM_CREATED, registered.item.title, detail = "passkey")
            toast("Passkey created")
            render { showPasskeys(it) }
        } else {
            toast("Could not save — check storage")
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(8f))
    col.addView(secondaryButton("Cancel") { render { showPasskeys(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}
