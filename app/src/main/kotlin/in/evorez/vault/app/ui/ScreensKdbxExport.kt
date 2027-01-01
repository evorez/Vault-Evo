package `in`.evorez.vault.app.ui

import android.content.Intent
import android.net.Uri
import android.widget.FrameLayout
import android.widget.LinearLayout
import `in`.evorez.vault.app.ui.design.nimbusBackButton
import `in`.evorez.vault.app.ui.design.nimbusScroll
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.io.Kdbx
import java.io.File

/**
 * KDBX export (Phase 4). Seals the open vault as a KeePass 2.x (KDBX 4.1)
 * database using the maintained Kotpass library and offers the file to the
 * user through the share sheet — exactly like the encrypted backup export.
 *
 * The KDBX export is a *copy*: the vault itself remains an EVRX container and
 * nothing about the existing EVRX databases changes.
 */
fun VaultApp.showKdbxExport(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Back") { goHome(4) })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "KDBX export"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Export to KeePass", 22f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this,
        "Writes a KDBX 4.1 database you can open in KeePass, KeePassXC or KeePassDX. Logins, notes, folders and TOTP secrets are included; passkeys and attachments are not.",
        12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(14f))

    if (!Kdbx.available) {
        col.addView(card(Text.body(this,
            "KDBX support is provided by the maintained Kotpass library, which is only available in the Gradle/CI build. This build cannot write KDBX files.",
            13f, Ui.Colors.warning)))
        col.addView(spacer(12f))
        col.addView(secondaryButton("Back") { goHome(4) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        return
    }

    val passField = field("KDBX passphrase", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val status = Text.body(this, "", 12.5f, Ui.Colors.textSecondary)
    col.addView(status)
    col.addView(spacer(10f))

    col.addView(primaryButton("Export KDBX") {
        val pass = passField.text.toString()
        if (pass.length < 8) {
            status.text = "Use at least 8 characters for the KDBX passphrase."
            return@primaryButton
        }
        val bytes = Kdbx.write(vault, pass)
        if (bytes == null || bytes.isEmpty()) {
            status.text = "Could not write the KDBX database."
            return@primaryButton
        }
        // Prove the bytes we are about to hand out actually open again.
        val verify = Kdbx.read(bytes, pass)
        if (verify !is Kdbx.ReadResult.Success) {
            status.text = "Export failed verification; no file written."
            return@primaryButton
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val fileName = vault.name.replace(Regex("[^A-Za-z0-9]"), "_") + "-" + stamp + ".kdbx"
        val file = File(store.backupsDir(), fileName)
        val written = runCatching { file.writeBytes(bytes) }.isSuccess
        if (!written) {
            status.text = "Could not save the KDBX file."
            return@primaryButton
        }
        record(AuditLog.Event.BACKUP_EXPORTED, file.name, "${verify.summary.entryCount} entries (KDBX)")
        toast("KDBX exported and verified")
        shareKdbx(file)
        goHome(0)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { goHome(4) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

private fun VaultApp.shareKdbx(file: File) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Save or share KDBX database"))
    }
}
