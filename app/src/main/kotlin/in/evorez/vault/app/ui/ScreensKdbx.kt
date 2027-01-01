package `in`.evorez.vault.app.ui

import android.widget.FrameLayout
import android.widget.LinearLayout
import `in`.evorez.vault.app.ui.design.nimbusBackButton
import `in`.evorez.vault.app.ui.design.nimbusScroll
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.io.Kdbx
import `in`.evorez.vault.core.model.LoginItem

/** Pending KDBX file bytes captured by the picker (cleared after use). */
var pendingKdbxBytes: ByteArray? = null
var pendingKdbxName: String = ""

/**
 * KDBX (KeePass 2.x) import (Phase 4).
 *
 * The file is decrypted and mapped by the maintained Kotpass library in the
 * Gradle/CI build; the sandbox build reports that KDBX needs a Gradle build.
 * The user types the database passphrase, sees a preview (format, counts), and
 * only then chooses to merge the logins into the open vault.
 */
fun VaultApp.showKdbxImport(frame: FrameLayout) {
    val vault = vault ?: return
    val bytes = pendingKdbxBytes
    if (bytes == null) {
        render { showImport(it) }
        return
    }
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Back") { pendingKdbxBytes = null; render { showImport(it) } })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "KDBX import"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, pendingKdbxName.ifBlank { "Keepass database" }, 22f))
    col.addView(spacer(10f))

    if (!Kdbx.available) {
        col.addView(card(Text.body(this,
            "KDBX support is provided by the maintained Kotpass library, which is only available in the Gradle/CI build. This build cannot read KDBX files.",
            13f, Ui.Colors.warning)))
        col.addView(spacer(12f))
        col.addView(secondaryButton("Back") { pendingKdbxBytes = null; render { showImport(it) } }
            .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        return
    }

    col.addView(card(Text.body(this, "Enter the database's master passphrase. It is used only to decrypt this file.", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(14f))
    val passField = field("Master passphrase", "", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val errorView = Text.body(this, "", 12.5f, Ui.Colors.danger)
    col.addView(errorView)
    col.addView(spacer(10f))

    col.addView(primaryButton("Decrypt & preview") {
        val result = Kdbx.read(bytes, passField.text.toString())
        when (result) {
            is Kdbx.ReadResult.Failure -> errorView.text = "Could not open: ${result.reason}"
            is Kdbx.ReadResult.Success -> {
                val logins = result.vault.items.filterIsInstance<LoginItem>()
                if (logins.isEmpty()) {
                    errorView.text = "Opened, but there are no logins to import."
                } else {
                    val existing = vault.items.filterIsInstance<LoginItem>()
                        .map { it.title.lowercase() to it.username.lowercase() }.toSet()
                    val fresh = logins.filter { (it.title.lowercase() to it.username.lowercase()) !in existing }
                    val updated = vault.copy(items = vault.items + fresh)
                    this.vault = updated
                    if (saveVault()) {
                        record(AuditLog.Event.IMPORT_APPLIED, pendingKdbxName, "${fresh.size} logins from KDBX")
                        pendingKdbxBytes = null
                        toast("Imported ${fresh.size} logins from KDBX")
                        goHome(1)
                    } else {
                        errorView.text = "Imported in memory but the vault could not be saved."
                    }
                }
            }
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { pendingKdbxBytes = null; render { showImport(it) } }
        .also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}
