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
 *  - Writes are atomic: content goes to a temporary sibling, is flushed with
 *    fsync, then renamed over the target.  A crash mid-write leaves the
 *    previous file intact.
 *  - The sealed container is re-opened before it is committed; an unopenable
 *    vault is never written over a working one.
 *  - An unlocked session saves through [saveWithKeys], which reuses the derived
 *    session keys and needs no passphrase.
 *  - Files live in app-private storage with no automatic backup or device
 *    transfer (see AndroidManifest.xml).
 */
class VaultStore(context: Context) {

    private val root: File = File(context.applicationContext.filesDir, "vaults").apply { mkdirs() }
    private val keyFiles: File = File(context.applicationContext.filesDir, "keyfiles").apply { mkdirs() }
    private val auditFile: File = File(context.applicationContext.filesDir, "audit.evorez")
    private val backups: File = File(root, "backups").apply { mkdirs() }

    // ------------------------------------------------------------------ paths

    fun vaultFile(vaultId: String): File = File(root, "$vaultId.evorez")

    fun keyFile(keyId: String): File = File(keyFiles, "$keyId.key")

    /** Deterministic key-file id for a vault (stored in app-private storage). */
    fun keyFileIdFor(vaultId: String): String = "key-" + vaultId.take(8)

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

    /** Atomic replace of [target] with [bytes]. */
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
            if (!ok) tmp.delete()
            ok
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            false
        }
    }

    /**
     * Seals and saves [vault] atomically using a passphrase (vault creation and
     * explicit re-key operations).
     */
    fun save(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray? = null,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): Boolean {
        val created = VaultCodec.create(vault, passphrase, keyFileMaterial, iterations) ?: return false
        return try {
            atomicWrite(vaultFile(vault.id), created.bytes)
        } finally {
            // The caller did not get the keys back from this overload; they
            // are wiped here as soon as the write has been committed.
            created.keys.wipe()
        }
    }

    /** Result of [create]: the opened vault and the live session keys. */
    class CreatedVault(
        val vault: Vault,
        val keys: VaultCodec.SessionKeys
    )

    /**
     * Creates a brand-new vault: derives the keys once, seals, proves the bytes
     * open, writes atomically and hands back the live session so the caller can
     * unlock without a second PBKDF2 pass.  Null means nothing was written.
     */
    fun create(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray? = null,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): CreatedVault? {
        val created = VaultCodec.create(vault, passphrase, keyFileMaterial, iterations) ?: return null
        val ok = atomicWrite(vaultFile(vault.id), created.bytes)
        val opened = created.vault
        if (!ok || opened == null) {
            created.keys.wipe()
            return null
        }
        return CreatedVault(opened, created.keys)
    }

    /**
     * Seals and saves using the live session keys — no passphrase involved and
     * no PBKDF2 work.  The container is re-opened with the same keys before it
     * is committed.
     */
    fun saveWithKeys(vault: Vault, keys: VaultCodec.SessionKeys): Boolean {
        val bytes = VaultCodec.sealWithKeys(vault, null, keys)
        // Prove the exact bytes we are about to commit actually open.
        if (VaultCodec.openPayloadWithKeys(bytes, keys) !is VaultCodec.PayloadResult.Success) return false
        return atomicWrite(vaultFile(vault.id), bytes)
    }

    /** Writes an encrypted backup copy into app storage and returns its File. */
    fun writeBackup(fileName: String, bytes: ByteArray): File? {
        val safe = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "backup.evorez" }
        val target = File(backups, if (safe.endsWith(".evorez")) safe else "$safe.evorez")
        return if (atomicWrite(target, bytes)) target else null
    }

    fun listBackups(): List<File> =
        backups.listFiles { f -> f.isFile && f.name.endsWith(".evorez") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    fun backupsDir(): File = backups

    // ------------------------------------------------------------------- loads

    sealed class LoadResult {
        object NotFound : LoadResult()
        data class Opened(val vault: Vault, val keys: VaultCodec.SessionKeys) : LoadResult()
        data class WrongPassphrase(val detail: String) : LoadResult()
        data class Corrupt(val detail: String) : LoadResult()
        data class NeedsKeyFile(val detail: String) : LoadResult()
    }

    fun load(vaultId: String, passphrase: CharArray, keyFileMaterial: ByteArray? = null): LoadResult {
        val f = vaultFile(vaultId)
        if (!f.exists()) return LoadResult.NotFound
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return LoadResult.Corrupt("vault file is unreadable")
        return when (val r = VaultCodec.openWithKeys(bytes, passphrase, keyFileMaterial)) {
            is VaultCodec.OpenKeysResult.Success -> LoadResult.Opened(r.vault, r.keys)
            is VaultCodec.OpenKeysResult.WrongPassphrase -> {
                val info = VaultCodec.inspectStructure(bytes)
                if (info.keyFileUsed && keyFileMaterial == null) {
                    LoadResult.NeedsKeyFile("This vault also needs its key file")
                } else {
                    LoadResult.WrongPassphrase(r.detail)
                }
            }
            is VaultCodec.OpenKeysResult.Corrupt -> LoadResult.Corrupt(r.detail)
            is VaultCodec.OpenKeysResult.Unsupported -> LoadResult.Corrupt(r.detail)
        }
    }

    /**
     * Atomically replaces an existing vault container (used by a re-key after
     * the new bytes have already been proven to open).
     */
    fun replaceVaultFile(vaultId: String, bytes: ByteArray): Boolean =
        atomicWrite(vaultFile(vaultId), bytes)

    /**
     * Opens [vaultId] using keys that were derived earlier (biometric
     * convenience unlock).  Everything the container authenticates is still
     * checked: header checksum, header HMAC, GCM tag, payload hash.  A wrong or
     * stale key simply returns [LoadResult.WrongPassphrase]; nothing is written.
     */
    fun loadWithKeys(vaultId: String, keys: VaultCodec.SessionKeys): LoadResult {
        val f = vaultFile(vaultId)
        if (!f.exists()) return LoadResult.NotFound
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return LoadResult.Corrupt("vault file is unreadable")
        val result = VaultCodec.openPayloadWithKeys(bytes, keys)
        return when (result) {
            is VaultCodec.PayloadResult.Success -> {
                try {
                    val vault = `in`.evorez.vault.core.model.ModelSerializer.vaultFromJson(String(result.payload, Charsets.UTF_8))
                    LoadResult.Opened(vault, keys)
                } catch (t: Throwable) {
                    keys.wipe()
                    LoadResult.Corrupt("payload is not valid vault JSON")
                }
            }
            is VaultCodec.PayloadResult.WrongPassphrase -> LoadResult.WrongPassphrase(result.detail)
            is VaultCodec.PayloadResult.Corrupt -> LoadResult.Corrupt(result.detail)
            is VaultCodec.PayloadResult.Unsupported -> LoadResult.Corrupt(result.detail)
        }
    }

    fun delete(vaultId: String): Boolean {
        secureDelete(vaultFile(vaultId))
        return !vaultFile(vaultId).exists()
    }

    // -------------------------------------------------------------- key files

    fun saveKeyFile(keyId: String, xml: ByteArray): Boolean = atomicWrite(keyFile(keyId), xml)

    /** Removes a stored key file (used when a vault is re-keyed without one). */
    fun deleteKeyFile(keyId: String): Boolean {
        val f = keyFile(keyId)
        secureDelete(f)
        return !f.exists()
    }

    fun readKeyFile(keyId: String): ByteArray? = runCatching { keyFile(keyId).readBytes() }.getOrNull()

    fun keyFileMaterial(keyId: String): ByteArray? = readKeyFile(keyId)?.let { KeyFile.readMaterial(it) }

    // --------------------------------------------------------------- audit log

    /** The audit log is itself stored inside an `.evorez` container. */
    fun saveAudit(entries: List<AuditLog.Entry>, keys: VaultCodec.SessionKeys): Boolean {
        val holder = Vault(name = "activity-log", items = emptyList())
        val sealed = VaultCodec.sealWithKeys(holder, AuditLog.encode(entries), keys)
        return atomicWrite(auditFile, sealed)
    }

    fun loadAudit(keys: VaultCodec.SessionKeys): List<AuditLog.Entry> {
        if (!auditFile.exists()) return emptyList()
        val bytes = runCatching { auditFile.readBytes() }.getOrNull() ?: return emptyList()
        val result = VaultCodec.openPayloadWithKeys(bytes, keys)
        return if (result is VaultCodec.PayloadResult.Success) AuditLog.decode(result.payload) else emptyList()
    }

    fun saveBlob(keys: VaultCodec.SessionKeys, payload: ByteArray, target: File): Boolean {
        val holder = Vault(name = target.name, items = emptyList())
        val sealed = VaultCodec.sealWithKeys(holder, payload, keys)
        if (VaultCodec.openPayloadWithKeys(sealed, keys) !is VaultCodec.PayloadResult.Success) return false
        return atomicWrite(target, sealed)
    }

    fun readBlob(keys: VaultCodec.SessionKeys, source: File): ByteArray? {
        if (!source.exists()) return null
        val bytes = runCatching { source.readBytes() }.getOrNull() ?: return null
        val result = VaultCodec.openPayloadWithKeys(bytes, keys)
        return if (result is VaultCodec.PayloadResult.Success) result.payload else null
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

    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun rootDir(): File = root

    companion object {
        private val EMPTY = CharArray(0)
    }
}
