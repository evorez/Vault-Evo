package `in`.evorez.vault.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import `in`.evorez.vault.app.ui.REQUEST_PICK_ATTACHMENT
import `in`.evorez.vault.app.ui.VaultApp
import `in`.evorez.vault.app.ui.REQUEST_PICK_BACKUP_ONBOARD
import `in`.evorez.vault.app.ui.REQUEST_PICK_BACKUP_SETTINGS
import `in`.evorez.vault.app.ui.REQUEST_PICK_IMPORT
import `in`.evorez.vault.app.ui.REQUEST_PICK_KDBX
import `in`.evorez.vault.app.ui.showKdbxImport
import `in`.evorez.vault.app.ui.pendingKdbxBytes
import `in`.evorez.vault.app.ui.pendingKdbxName
import `in`.evorez.vault.app.ui.onBackupPickedForOnboarding
import `in`.evorez.vault.app.ui.pendingAttachment
import `in`.evorez.vault.app.ui.pendingAttachmentName
import `in`.evorez.vault.app.ui.pendingImportBytes
import `in`.evorez.vault.app.ui.pendingImportName
import `in`.evorez.vault.app.ui.showDevProject
import `in`.evorez.vault.app.ui.showImportPreview
import `in`.evorez.vault.app.ui.showKeystorePasswordPrompt
import `in`.evorez.vault.app.ui.showLock
import `in`.evorez.vault.app.ui.pendingCertBytes
import `in`.evorez.vault.app.ui.pendingDevProjectId
import `in`.evorez.vault.app.ui.REQUEST_PICK_CERT
import `in`.evorez.vault.app.ui.REQUEST_PICK_PHOTO_QR
import `in`.evorez.vault.app.ui.REQUEST_PERMISSION_CAMERA
import `in`.evorez.vault.app.ui.onQrScanned
import `in`.evorez.vault.app.ui.pendingQrScanHint
import `in`.evorez.vault.app.ui.pendingQrUri
import `in`.evorez.vault.app.ui.showAuthenticator
import `in`.evorez.vault.app.ui.showQrConfirm
import `in`.evorez.vault.app.ui.showQrScan
import `in`.evorez.vault.app.ui.decodeQrFromImage
import `in`.evorez.vault.app.ui.storeCertificates
import `in`.evorez.vault.app.ui.showItemEditor
import `in`.evorez.vault.core.model.Attachment
import `in`.evorez.vault.core.util.Bytes
import java.security.MessageDigest

/**
 * MainActivity — the mandatory entry point required by the product brief.
 *
 * It is a thin subclass of [VaultApp] that exists so the manifest can name a
 * conventional MAIN/LAUNCHER activity while the whole UI lives in one
 * framework-only Activity (no AndroidX, no Compose runtime needed at build
 * time in this sandbox; see docs/ARCHITECTURE.md).
 */
class MainActivity : VaultApp() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        pickerReturned()
        // A picker result must never resurrect a locked session: if the vault
        // locked while the picker was open, drop the result and show the lock
        // screen. (Onboarding pickers are the exception: they run locked.)
        val needsUnlocked = requestCode == REQUEST_PICK_IMPORT || requestCode == REQUEST_PICK_KDBX ||
            requestCode == REQUEST_PICK_ATTACHMENT || requestCode == REQUEST_PICK_CERT
        if (needsUnlocked && vault == null) {
            render { showLock(it) }
            return
        }
        when (requestCode) {
            REQUEST_PICK_BACKUP_ONBOARD, REQUEST_PICK_BACKUP_SETTINGS -> {
                onBackupPickedForOnboarding(data)
            }
            REQUEST_PICK_IMPORT -> {
                val uri = data?.data ?: return
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return
                pendingImportBytes = bytes
                pendingImportName = uri.lastPathSegment ?: "import.csv"
                render { showImportPreview(it) }
            }
            REQUEST_PICK_KDBX -> {
                val uri = data?.data ?: return
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return
                pendingKdbxBytes = bytes
                pendingKdbxName = uri.lastPathSegment ?: "database.kdbx"
                render { showKdbxImport(it) }
            }
            REQUEST_PICK_CERT -> {
                val uri = data?.data ?: return
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return
                val name = uri.lastPathSegment ?: "file"
                if (`in`.evorez.vault.core.cert.CertificateInspector.looksLikeKeystore(bytes, name)) {
                    pendingCertBytes = bytes
                    render { showKeystorePasswordPrompt(it) }
                } else {
                    val meta = `in`.evorez.vault.core.cert.CertificateInspector.inspectCertificate(bytes)
                    if (meta == null) {
                        toast("That file is not a certificate or keystore")
                    } else {
                        storeCertificates(listOf(meta), pendingDevProjectId)
                        toast("Certificate imported")
                        render { showDevProject(it, pendingDevProjectId ?: "") }
                    }
                }
            }
            REQUEST_PICK_ATTACHMENT -> {
                val uri = data?.data ?: return
                val bytes = runCatching { contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull() ?: return
                if (bytes.size > MAX_ATTACHMENT_BYTES) {
                    toast("Attachment is larger than the 16 MB limit")
                    return
                }
                val name = uri.lastPathSegment ?: "attachment"
                val digest = Bytes.toHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                pendingAttachment = Attachment(
                    id = `in`.evorez.vault.core.model.newId(),
                    fileName = name,
                    mimeType = contentResolver.getType(uri) ?: "application/octet-stream",
                    sizeBytes = bytes.size.toLong(),
                    sha256 = digest,
                    data = bytes
                )
                pendingAttachmentName = name
                val id = currentNewItemId ?: "new:file"
                render { showItemEditor(it, id) }
            }
            REQUEST_PICK_PHOTO_QR -> {
                // Cancelled picker (data null / RESULT_CANCELED) or a locked
                // session: return to the authenticator without touching state.
                val uri = data?.data
                if (uri == null || vault == null) {
                    pendingQrUri = null
                    render { showAuthenticator(it) }
                    return
                }
                val text = decodeQrFromImage(uri)
                if (text == null) {
                    toast("No QR code found in that image")
                    render { showAuthenticator(it) }
                } else {
                    onQrScanned(text)
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSION_CAMERA) return
        val granted = grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            // Permission was granted at the moment of use; show the scanner again.
            render { showQrScan(it, pendingQrScanHint) }
        } else {
            toast("Camera permission is needed to scan a QR code")
            render { showAuthenticator(it) }
        }
    }

    private val currentNewItemId: String? = "new:file"

    companion object {
        const val MAX_ATTACHMENT_BYTES = 16 * 1024 * 1024
    }
}
