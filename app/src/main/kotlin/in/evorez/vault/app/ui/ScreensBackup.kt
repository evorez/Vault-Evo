package `in`.evorez.vault.app.ui

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.ui.design.Icon
import `in`.evorez.vault.app.ui.design.nimbusActionRow
import `in`.evorez.vault.app.ui.design.nimbusBackButton
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.design.NimbusMeter
import `in`.evorez.vault.app.ui.design.nimbusScroll
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.backup.BackupDoctor
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.io.ImportExport
import `in`.evorez.vault.core.model.Vault
import java.io.File

/** Runs the verified export + doctor cycle and offers the file to the user. */
fun VaultApp.backupNow(): Unit {
    val app = this
    val vault = vault ?: return
    val passField = field("Backup passphrase (may be the vault passphrase)", password = true)
    val col = column()
    val scroll = nimbusScroll(this) { col }
    root?.let { frame ->
        frame.removeAllViews()
        frame.addView(scroll)
    }
    col.addView(nimbusBackButton(this, "Back") { goHome() })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Encrypted backup"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Create a verified backup", 22f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this, "The vault is sealed with a fresh salt under this passphrase, then verified through all five Backup Doctor stages before it is reported as good.", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(16f))
    col.addView(passField)
    col.addView(spacer(10f))
    val status = Text.body(this, "", 13f, Ui.Colors.textSecondary)
    col.addView(status)
    col.addView(spacer(12f))
    col.addView(primaryButton("Create backup") {
        val pass = passField.text.toString()
        if (pass.length < 8) {
            status.text = "Use at least 8 characters for the backup passphrase."
            return@primaryButton
        }
        status.text = "Sealing vault…"
        val bytes = runCatching {
            `in`.evorez.vault.core.format.VaultCodec.seal(vault, pass.toCharArray(), null, Crypto.DEFAULT_ITERATIONS)
        }.getOrNull()
        if (bytes == null) {
            status.text = "Could not seal the vault."
            return@primaryButton
        }
        status.text = "Running Backup Doctor (5 stages)…"
        val report = BackupDoctor.verify("backup.evorez", bytes, pass.toCharArray())
        if (!report.recoverable) {
            record(AuditLog.Event.BACKUP_FAILED, "backup", report.summary)
            status.text = "Verification failed: ${report.summary}"
            return@primaryButton
        }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val fileName = vault.name.replace(Regex("[^A-Za-z0-9]"), "_") + "-" + stamp + ".evorez"
        val file = store.writeBackup(fileName, bytes)
        if (file == null) {
            status.text = "Could not write the backup file."
            return@primaryButton
        }
        AndroidCrypto.lastBackupAt = System.currentTimeMillis()
        record(AuditLog.Event.BACKUP_EXPORTED, file.name, "${vault.items.size} items")
        record(AuditLog.Event.BACKUP_VERIFIED, file.name, report.summary)
        toast("Backup created and verified")
        shareFile(file)
        goHome(0)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { goHome() }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

private fun VaultApp.shareFile(file: File) {
    val app = this
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Save or share encrypted backup"))
    }
}

/** Backup Doctor screen: five-stage report on the newest backup. */
fun VaultApp.showBackupDoctor(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Back") { goHome(3) })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Security"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Backup Doctor", 24f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this, "A file existing proves nothing. Each backup is verified through five stages, and the fifth actually restores it into a separate vault.", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(16f))

    val passField = field("Recovery passphrase to verify with", password = true)
    col.addView(passField)
    col.addView(spacer(10f))
    val reportHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    col.addView(reportHolder)

    fun renderReport(report: BackupDoctor.Report) {
        reportHolder.removeAllViews()
        val passed = report.stages.count { it.status == BackupDoctor.Status.PASS }
        val total = report.stages.size.coerceAtLeast(1)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val ring = `in`.evorez.vault.app.ui.design.NimbusRing(app).apply {
            fraction = passed.toFloat() / total.toFloat()
            color = if (report.recoverable) Ui.Colors.success else Ui.Colors.warning
            centerText = "$passed/$total"
            centerColor = if (report.recoverable) Ui.Colors.success else Ui.Colors.warning
        }
        head.addView(ring, LinearLayout.LayoutParams(Ui.dp(app, 72f), Ui.dp(app, 72f)))
        val textSide = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(app, 14f) }
        }
        textSide.addView(Text.title(app, if (report.recoverable) "Recoverable" else "Not verified", 18f, if (report.recoverable) Ui.Colors.success else Ui.Colors.warning))
        textSide.addView(spacer(6f))
        textSide.addView(Text.body(app, report.summary, 12.5f, Ui.Colors.textSecondary))
        head.addView(textSide)
        val cardView = card(head)
        reportHolder.addView(cardView)
        reportHolder.addView(spacer(12f))
        for (stage in report.stages) {
            val color = when (stage.status) {
                BackupDoctor.Status.PASS -> Ui.Colors.success
                BackupDoctor.Status.FAIL -> Ui.Colors.danger
                BackupDoctor.Status.SKIPPED -> Ui.Colors.warning
                BackupDoctor.Status.NOT_REACHED -> Ui.Colors.textTertiary
            }
            val stageCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(Text.title(app, "${stage.stage.number}. ${stage.stage.label}", 14f, color))
                addView(spacer(4f))
                addView(Text.body(app, stage.detail, 12.5f))
            }
            // Motion 39 — each stage settles its own progress bar as the
            // report lands, staggered by stage number so the chain reads as a
            // sequence of checkpoints rather than five identical cards.
            val fraction = when (stage.status) {
                BackupDoctor.Status.PASS -> 1f
                BackupDoctor.Status.FAIL -> 0.55f
                BackupDoctor.Status.SKIPPED -> 0.28f
                BackupDoctor.Status.NOT_REACHED -> 0.08f
            }
            val bar = NimbusMeter(this, color, color)
            stageCard.addView(spacer(10f))
            stageCard.addView(bar, LinearLayout.LayoutParams(-1, Ui.dp(app, 5f)))
            val cardView = card(stageCard)
            cardView.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(app, 8f) }
            reportHolder.addView(cardView)
            if (Motion.reduceMotion) {
                bar.animateTo(fraction)
            } else {
                bar.postDelayed({ bar.animateTo(fraction) }, 90L * (stage.stage.number - 1).coerceAtLeast(0))
            }
        }
        if (report.findings.isNotEmpty()) {
            reportHolder.addView(Text.label(this, "Findings", Ui.Colors.warning))
            reportHolder.addView(spacer(6f))
            for (f in report.findings) {
                reportHolder.addView(Text.body(this, "· " + f.name.replace('_', ' ').lowercase(), 12.5f))
            }
            reportHolder.addView(spacer(8f))
        }
    }

    col.addView(primaryButton("Verify newest backup") {
        val newest = store.listBackups().firstOrNull()
        if (newest == null) {
            renderReport(BackupDoctor.verify("(none)", null))
        } else {
            val bytes = runCatching { newest.readBytes() }.getOrNull()
            val pass = passField.text.toString()
            val report = BackupDoctor.verify(
                fileName = newest.name,
                bytes = bytes,
                passphrase = pass.takeIf { it.isNotEmpty() }?.toCharArray(),
                keyFileMaterial = null,
                vaultModifiedAt = vault.modifiedAt,
                lastGoodAt = AndroidCrypto.lastBackupAt.takeIf { it > 0L },
                nowMillis = System.currentTimeMillis()
            )
            renderReport(report)
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(14f))

    col.addView(Text.label(this, "Recovery checklist"))
    col.addView(spacer(8f))
    for (line in BackupDoctor.checklist()) {
        col.addView(Text.body(this, "· $line", 13f))
        col.addView(spacer(4f))
    }
    col.addView(spacer(16f))
    col.addView(secondaryButton("Back") { goHome(3) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(24f))
}

/** Import screen: file chooser then preview. */
fun VaultApp.showImport(frame: FrameLayout) {
    val app = this
    val col = column()
    frame.addView(nimbusScroll(this) { col })
    col.addView(nimbusBackButton(this, "Back") { goHome(4) })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Import"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Import credentials", 22f))
    col.addView(spacer(10f))
    col.addView(card(Text.body(this, "Supported: Chrome / Google Password Manager CSV, Bitwarden CSV, KeePass CSV, 1Password CSV, Aegis JSON and Evorez JSON. Nothing is written until you approve the preview.", 12.5f, Ui.Colors.textSecondary)))
    col.addView(spacer(16f))
    col.addView(primaryButton("Choose file") {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        launchExternalPicker(intent, REQUEST_PICK_IMPORT)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Import a KeePass (KDBX) database") {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        launchExternalPicker(intent, REQUEST_PICK_KDBX)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Back") { goHome(4) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

const val REQUEST_PICK_IMPORT = 4301
const val REQUEST_PICK_KDBX = 4302

var pendingImportBytes: ByteArray? = null
var pendingImportName: String = ""

fun VaultApp.showImportPreview(frame: FrameLayout) {
    val app = this
    val vault = vault ?: return
    val bytes = pendingImportBytes
    if (bytes == null) {
        render { showImport(it) }
        return
    }
    val col = column()
    frame.addView(nimbusScroll(this) { col })

    col.addView(nimbusBackButton(this, "Back") { pendingImportBytes = null; goHome(4) })
    col.addView(spacer(14f))
    col.addView(Text.label(this, "Import preview"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, pendingImportName, 20f))
    col.addView(spacer(12f))

    val preview = runCatching { ImportExport.preview(pendingImportName, bytes, vault) }.getOrNull()
    if (preview == null) {
        col.addView(Text.body(this, "This file could not be read as a supported import format.", 13.5f, Ui.Colors.danger))
        col.addView(spacer(12f))
        col.addView(secondaryButton("Back") { pendingImportBytes = null; goHome(4) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        return
    }

    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, preview.accepted.size.toString() + " items ready", 18f))
        addView(spacer(4f))
        addView(Text.body(app, "Format: ${preview.format.label}\nDuplicates skipped: ${preview.duplicateCount}\nRows skipped: ${preview.skippedCount}", 13f))
    }))
    col.addView(spacer(12f))

    if (preview.warnings.isNotEmpty()) {
        col.addView(Text.label(this, "Warnings", Ui.Colors.warning))
        col.addView(spacer(6f))
        for (w in preview.warnings) col.addView(Text.body(this, "· $w", 12.5f))
        col.addView(spacer(10f))
    }
    if (preview.unsupported.isNotEmpty()) {
        col.addView(Text.label(this, "Unsupported content", Ui.Colors.warning))
        col.addView(spacer(6f))
        for (u in preview.unsupported) col.addView(Text.body(this, "· $u", 12.5f))
        col.addView(spacer(10f))
    }

    col.addView(Text.label(this, "Items"))
    col.addView(spacer(8f))
    for (row in preview.rows.take(20)) {
        col.addView(Text.body(this, "· ${row.item.title}${if (row.duplicateOf != null) " (duplicate)" else ""}", 13f))
        col.addView(spacer(3f))
    }
    col.addView(spacer(16f))

    col.addView(primaryButton("Import ${preview.accepted.size} items") {
        val (updated, summary) = ImportExport.apply(vault, preview)
        this.vault = updated
        val ok = saveVault()
        if (ok) {
            record(AuditLog.Event.IMPORT_APPLIED, pendingImportName, "${summary.imported} items")
            pendingImportBytes = null
            toast("Imported ${summary.imported} items")
            goHome(1)
        } else {
            toast("Could not save after import")
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") { pendingImportBytes = null; goHome(4) }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}
