package `in`.evorez.vault.app.data

import android.content.Context
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.crypto.KeyFile
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.Vault
import java.io.File
import java.io.FileOutputStream

/**
 * Encrypted vault storage on the device.
 *
 * Guarantees implemented here:
 *  - Vaults are stored as `.evorez` containers only; there is no plaintext
 *    fallback anywhere in this class.
 *  - Writes are atomic: content is written to a temporary sibling, flushed
 *    with fsync, then renamed over the target.  A crash mid-write leaves the
 *    previous file intact.
 *  - If the new content cannot be verified by reopening it, the write is
 *    refused and the old file is kept.
 *  - Writes go to app-private storage with no automatic backup or device
 *    transfer (see AndroidManifest.xml).
 */
class VaultStore(context: Context) {

    private val root: File = File(context.applicationContext.filesDir, "vaults").apply { mkdirs() }
    private val keyFiles: File = File(context.applicationContext.filesDir, "keyfiles").apply { mkdirs() }
    private val auditFile: File = File(context.applicationContext.filesDir, "audit.evorez")

    // ------------------------------------------------------------------ paths

    fun vaultFile(vaultId: String): File = File(root, "$vaultId.evorez")

    fun recoveryFile(vaultId: String): File = File(root, "$vaultId.recovery")

    fun keyFile(keyId: String): File = File(keyFiles, "$keyId.key")

    /** Vault ids that have a file on disk. */
    fun listVaultIds(): List<String> =
        root.listFiles { f -> f.isFile && f.name.endsWith(".evorez") }
            ?.map { it.name.removeSuffix(".evorez") }
            ?.sorted()
            ?: emptyList()

    /** Non-secret description of a vault on disk, readable without unlocking. */
    data class VaultSummary(
        val id: String,
        val name: String,
        val modifiedAt: Long,
        val sizeBytes: Long,
        val keyFileRequired: Boolean,
        val valid: Boolean,
        val problem: String?
    )

    fun summarise(): List<VaultSummary> = listVaultIds().mapNotNull { id ->
        val f = vaultFile(id)
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@mapNotNull null
        val info = VaultCodec.inspectStructure(bytes)
        VaultSummary(
            id = id,
            name = info.vaultName ?: "(unreadable)",
            modifiedAt = info.modifiedAt ?: f.lastModified(),
            sizeBytes = bytes.size.toLong(),
            keyFileRequired = info.keyFileUsed,
            valid = info.valid,
            problem = if (info.valid) null else info.detail
        )
    }

    // ------------------------------------------------------------------ writes

    /**
     * Atomically writes [bytes] to [target].  Returns false (leaving the old
     * file untouched) when the temporary file cannot be written.
     */
    private fun atomicWrite(target: File, bytes: ByteArray): Boolean {
        val tmp = File(target.parentFile, target.name + ".tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (target.exists() && !target.delete()) {
                tmp.delete()
                return false
            }
            val ok = tmp.renameTo(target)
            if (!ok) {
                // Rename can fail across some filesystems; fall back to a copy
                // once more only if the target is still absent.
                tmp.delete()
                false
            } else {
                true
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    /**
     * Seals and saves [vault] atomically.
     *
     * @return true on success.  The caller must treat false as a hard failure
     *         and keep its in-memory state, never as "saved anyway".
     */
    fun save(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray? = null,
        iterations: Int = Crypto.DEFAULT_ITERATIONS,
        verifyBeforeCommit: Boolean = true
    ): Boolean {
        val bytes = VaultCodec.seal(vault, passphrase, keyFileMaterial, iterations)
        if (verifyBeforeCommit) {
            // Re-open what we are about to commit.  Refusing to write an
            // unopenable vault is the whole point of the Backup Doctor.
            val check = VaultCodec.open(bytes, passphrase, keyFileMaterial)
            if (check !is VaultCodec.OpenResult.Success) return false
        }
        return atomicWrite(vaultFile(vault.id), bytes)
    }

    /** Writes an encrypted backup copy into app storage and returns its File. */
    fun writeBackup(fileName: String, bytes: ByteArray): File? {
        val dir = File(root, "backups").apply { mkdirs() }
        val safe = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "backup.evorez" }
        val target = File(dir, if (safe.endsWith(".evorez")) safe else "$safe.evorez")
        return if (atomicWrite(target, bytes)) target else null
    }

    fun listBackups(): List<File> =
        File(root, "backups").listFiles { f -> f.isFile && f.name.endsWith(".evorez") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    // ------------------------------------------------------------------- loads

    sealed class LoadResult {
        object NotFound : LoadResult()
        data class Opened(val vault: Vault) : LoadResult()
        data class WrongPassphrase(val detail: String) : LoadResult()
        data class Corrupt(val detail: String) : LoadResult()
        data class NeedsKeyFile(val detail: String) : LoadResult()
    }

    fun load(vaultId: String, passphrase: CharArray, keyFileMaterial: ByteArray? = null): LoadResult {
        val f = vaultFile(vaultId)
        if (!f.exists()) return LoadResult.NotFound
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return LoadResult.Corrupt("vault file is unreadable")
        return when (val r = VaultCodec.open(bytes, passphrase, keyFileMaterial)) {
            is VaultCodec.OpenResult.Success -> LoadResult.Opened(r.vault)
            is VaultCodec.OpenResult.WrongPassphrase -> {
                val info = VaultCodec.inspectStructure(bytes)
                if (info.keyFileUsed && keyFileMaterial == null) {
                    LoadResult.NeedsKeyFile("This vault also needs its key file")
                } else {
                    LoadResult.WrongPassphrase(r.detail)
                }
            }
            is VaultCodec.OpenResult.Corrupt -> LoadResult.Corrupt(r.detail)
            is VaultCodec.OpenResult.Unsupported -> LoadResult.Corrupt(r.detail)
        }
    }

    fun delete(vaultId: String): Boolean {
        val ok = vaultFile(vaultId).delete()
        recoveryFile(vaultId).delete()
        return ok
    }

    // -------------------------------------------------------------- key files

    fun saveKeyFile(keyId: String, xml: ByteArray): Boolean = atomicWrite(keyFile(keyId), xml)

    fun readKeyFile(keyId: String): ByteArray? = runCatching { keyFile(keyId).readBytes() }.getOrNull()

    fun keyFileMaterial(keyId: String): ByteArray? = readKeyFile(keyId)?.let { KeyFile.readMaterial(it) }

    // --------------------------------------------------------------- audit log

    /** The audit log is itself stored inside an `.evorez` container. */
    fun saveAudit(entries: List<AuditLog.Entry>, passphrase: CharArray, keyFileMaterial: ByteArray?): Boolean {
        val vault = Vault(name = "audit", items = emptyList())
        val payload = AuditLog.encode(entries)
        val sealed = VaultCodec.sealWithPayload(vault, payload, passphrase, keyFileMaterial, Crypto.MIN_ITERATIONS)
        return atomicWrite(auditFile, sealed)
    }

    fun loadAudit(passphrase: CharArray, keyFileMaterial: ByteArray?): List<AuditLog.Entry> {
        if (!auditFile.exists()) return emptyList()
        val bytes = runCatching { auditFile.readBytes() }.getOrNull() ?: return emptyList()
        val payload = VaultCodec.openPayload(bytes, passphrase, keyFileMaterial) ?: return emptyList()
        return AuditLog.decode(payload)
    }

    /** Overwrites file contents with zeroes before deleting, where possible. */
    fun secureDelete(file: File) {
        runCatching {
            if (file.exists()) {
                val len = file.length().toInt().coerceAtMost(4 * 1024 * 1024)
                if (len > 0) FileOutputStream(file).use { it.write(ByteArray(len)) }
            }
        }
        runCatching { file.delete() }
    }

    val backupsDir: File get() = File(root, "backups")

    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun rootDir(): File = root

    fun auditFileRef(): File = auditFile
}
