package `in`.evorez.vault.core.format

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.crypto.DerivedKeys
import `in`.evorez.vault.core.crypto.KeyDerivation
import `in`.evorez.vault.core.model.ModelSerializer
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.util.Bytes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * Seals and opens `.evorez` vault containers.
 *
 * Container layout (big-endian):
 * ```
 *   magic            4 bytes  "EVRX"
 *   formatVersion    u16
 *   flags            u16      bit0 = key file used
 *   headerLength     u32
 *   header           headerLength bytes (prefix + HMAC-SHA-256)
 *   ciphertext       remainder (AES-256-GCM, AAD = everything above)
 * ```
 *
 * Key schedule: composite key -> PBKDF2-HMAC-SHA-256 -> 64 bytes
 * -> encryption key (32) + MAC key (32).
 *
 * Session keys
 * ------------
 * Opening a container produces a [SessionKeys] holding the PBKDF2 output and
 * the salt it was derived with.  An unlocked session keeps *that* (never the
 * passphrase) and re-seals edits with [sealWithKeys], which reuses the salt and
 * keys but always generates a fresh random GCM nonce.  Reusing a key with a
 * fresh nonce is safe; reusing a nonce is not, which is why the IV is never
 * cached anywhere.
 */
object VaultCodec {

    // ------------------------------------------------------------------ result

    /** The derived key material for an open vault, plus the KDF parameters. */
    class SessionKeys(
        val salt: ByteArray,
        val iterations: Int,
        val kdfId: Int,
        val cipherId: Int,
        val formatVersion: Int,
        val keyFileUsed: Boolean,
        val encryptionKey: ByteArray,
        val macKey: ByteArray
    ) {
        fun wipe() {
            Bytes.wipe(encryptionKey)
            Bytes.wipe(macKey)
            Bytes.wipe(salt)
        }
    }

    sealed class OpenResult {
        data class Success(val vault: Vault, val header: VaultHeader) : OpenResult()
        data class WrongPassphrase(val detail: String) : OpenResult()
        data class Corrupt(val reason: CorruptReason, val detail: String) : OpenResult()
        data class Unsupported(val detail: String) : OpenResult()
    }

    enum class CorruptReason { MAGIC, VERSION, TRUNCATED, HEADER_CHECKSUM, HEADER_HMAC, PAYLOAD_TAG, PAYLOAD_HASH }

    /** Structural inspection that needs no passphrase. */
    data class StructureInfo(
        val valid: Boolean,
        val reason: CorruptReason?,
        val detail: String,
        val formatVersion: Int?,
        val vaultName: String?,
        val createdAt: Long?,
        val modifiedAt: Long?,
        val iterations: Int?,
        val kdfId: Int?,
        val cipherId: Int?,
        val keyFileUsed: Boolean,
        val fileSizeBytes: Long
    )

    /** Full verification performed with the passphrase. */
    sealed class VerifyResult {
        data class Ok(val vault: Vault, val header: VaultHeader) : VerifyResult()
        data class WrongPassphrase(val detail: String) : VerifyResult()
        data class Corrupt(val reason: CorruptReason, val detail: String) : VerifyResult()
    }

    /** Result of opening a container without interpreting the payload. */
    sealed class PayloadResult {
        data class Success(val payload: ByteArray, val header: VaultHeader, val keys: SessionKeys) : PayloadResult()
        data class WrongPassphrase(val detail: String) : PayloadResult()
        data class Corrupt(val reason: CorruptReason, val detail: String) : PayloadResult()
        data class Unsupported(val detail: String) : PayloadResult()
    }

    /** Result of opening a container into a vault plus reusable session keys. */
    sealed class OpenKeysResult {
        data class Success(val vault: Vault, val header: VaultHeader, val keys: SessionKeys) : OpenKeysResult()
        data class WrongPassphrase(val detail: String) : OpenKeysResult()
        data class Corrupt(val reason: CorruptReason, val detail: String) : OpenKeysResult()
        data class Unsupported(val detail: String) : OpenKeysResult()
    }

    // ------------------------------------------------------------------- seal

    fun seal(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): ByteArray {
        val salt = Crypto.newSalt()
        val keys = deriveKeys(passphrase, keyFileMaterial, salt, iterations, keyFileMaterial != null)
        return try {
            sealWithKeys(vault, ModelSerializer.vaultToJson(vault).toByteArray(Charsets.UTF_8), keys)
        } finally {
            keys.wipe()
        }
    }

    /**
     * Result of a one-shot create: the sealed bytes plus the derived
     * [SessionKeys] for the exact salt that was sealed with, so the caller can
     * restore the session with no second PBKDF2 pass.
     */
    class Created(
        val bytes: ByteArray,
        val keys: SessionKeys
    ) {
        /** The vault as it was sealed (re-read from the verified payload). */
        var vault: Vault? = null
    }

    /**
     * Seals a brand-new [vault] and proves the result opens, deriving the keys
     * exactly once.  [VaultStore.save] used to seal, re-open (which ran the key
     * derivation again), and the caller then loaded the written file (a third
     * derivation) — three 600 000-iteration PBKDF2 passes for one tap on
     * "Create vault".  This does the same verification with one derivation and
     * hands the live keys back to the caller.  Returns null when the sealed
     * bytes cannot be re-opened (never expected; callers surface it as an
     * error rather than crashing).
     */
    fun create(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): Created? {
        val salt = Crypto.newSalt()
        val keys = deriveKeys(passphrase, keyFileMaterial, salt, iterations, keyFileMaterial != null)
        return try {
            val bytes = sealWithKeys(vault, null, keys)
            val check = openPayloadWithKeys(bytes, keys)
            if (check is PayloadResult.Success) {
                val reopened = try {
                    ModelSerializer.vaultFromJson(String(check.payload, Charsets.UTF_8))
                } catch (t: Throwable) {
                    null
                }
                if (reopened == null) {
                    keys.wipe()
                    null
                } else {
                    Created(bytes, keys).also { it.vault = reopened }
                }
            } else {
                keys.wipe()
                null
            }
        } catch (t: Throwable) {
            keys.wipe()
            null
        }
    }

    /**
     * Seals an arbitrary payload inside a container whose header advertises
     * [vault]'s metadata.  Used for companion encrypted files (for example the
     * activity log) that must be protected by exactly the same construction.
     */
    fun sealWithPayload(
        vault: Vault,
        payload: ByteArray,
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): ByteArray {
        val salt = Crypto.newSalt()
        val keys = deriveKeys(passphrase, keyFileMaterial, salt, iterations, keyFileMaterial != null)
        return try {
            sealWithKeys(vault, payload, keys)
        } finally {
            keys.wipe()
        }
    }

    /** Derives and wraps the session keys for a brand-new salt. */
    fun deriveKeys(
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        salt: ByteArray,
        iterations: Int,
        keyFileUsed: Boolean
    ): SessionKeys {
        require(passphrase.isNotEmpty()) { "master passphrase must not be empty" }
        require(iterations >= Crypto.MIN_ITERATIONS) { "iteration count is too low" }
        val derived: DerivedKeys = KeyDerivation.derive(passphrase, keyFileMaterial, salt, iterations)
        return SessionKeys(
            salt = salt.copyOf(),
            iterations = iterations,
            kdfId = VaultHeaderFormat.KDF_PBKDF2_SHA256,
            cipherId = VaultHeaderFormat.CIPHER_AES256_GCM,
            formatVersion = VaultHeaderFormat.CURRENT_VERSION,
            keyFileUsed = keyFileUsed,
            encryptionKey = derived.encryptionKey,
            macKey = derived.macKey
        )
    }

    /**
     * Seals [vault] (or [payload]) using already-derived [keys].  A fresh random
     * GCM nonce is generated on every call; the salt is reused so that no
     * further PBKDF2 work is needed.
     */
    fun sealWithKeys(
        vault: Vault,
        payload: ByteArray? = null,
        keys: SessionKeys
    ): ByteArray {
        val plaintext = payload ?: ModelSerializer.vaultToJson(vault).toByteArray(Charsets.UTF_8)
        try {
            val iv = Crypto.newIv()
            val payloadHash = Crypto.sha256(plaintext)
            val name = vault.name
            val createdAt = vault.createdAt
            val modifiedAt = vault.modifiedAt

            fun buildHeader(cipherLength: Long): VaultHeader {
                val draft = VaultHeader(
                    formatVersion = keys.formatVersion,
                    kdfId = keys.kdfId,
                    cipherId = keys.cipherId,
                    iterations = keys.iterations,
                    salt = keys.salt,
                    iv = iv,
                    ciphertextLength = cipherLength,
                    payloadSha256 = payloadHash,
                    vaultName = name,
                    createdAt = createdAt,
                    modifiedAt = modifiedAt,
                    headerChecksum = 0,
                    headerHmac = ByteArray(32)
                )
                val prefix = VaultHeaderFormat.encodePrefix(draft)
                val checksum = VaultHeaderFormat.checksum(prefix)
                val hmac = Crypto.hmacSha256(keys.macKey, prefix)
                return draft.copy(headerChecksum = checksum, headerHmac = hmac)
            }

            // The AAD covers the header, which contains the ciphertext length,
            // so encryption is performed twice: once to learn the length and
            // once over the final header.  The IV is fixed for this call, so
            // both passes are deterministic and produce the same tag input.
            val probeHeader = buildHeader(0L)
            val probeCipher = Crypto.aesGcmEncrypt(
                keys.encryptionKey, iv, plaintext, aadBytes(probeHeader, keys.keyFileUsed)
            )

            val finalHeader = buildHeader(probeCipher.size.toLong())
            val ciphertext = Crypto.aesGcmEncrypt(
                keys.encryptionKey, iv, plaintext, aadBytes(finalHeader, keys.keyFileUsed)
            )

            val headerBytes = VaultHeaderFormat.encode(finalHeader)
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { d ->
                d.write(VaultHeaderFormat.MAGIC_BYTES)
                d.writeShort(finalHeader.formatVersion)
                d.writeShort(if (keys.keyFileUsed) 1 else 0)
                d.writeInt(headerBytes.size)
                d.write(headerBytes)
                d.write(ciphertext)
            }
            return out.toByteArray()
        } finally {
            Bytes.wipe(plaintext)
        }
    }

    private fun aadBytes(header: VaultHeader, keyFileUsed: Boolean): ByteArray {
        val headerBytes = VaultHeaderFormat.encode(header)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.write(VaultHeaderFormat.MAGIC_BYTES)
            d.writeShort(header.formatVersion)
            d.writeShort(if (keyFileUsed) 1 else 0)
            d.writeInt(headerBytes.size)
            d.write(headerBytes)
        }
        return out.toByteArray()
    }

    // -------------------------------------------------------------------- open

    fun open(bytes: ByteArray, passphrase: CharArray, keyFileMaterial: ByteArray?): OpenResult {
        val result = openPayload(bytes, passphrase, keyFileMaterial)
        return try {
            when (result) {
                is PayloadResult.Success -> {
                    val vault = try {
                        ModelSerializer.vaultFromJson(String(result.payload, Charsets.UTF_8))
                    } catch (t: Throwable) {
                        return OpenResult.Corrupt(CorruptReason.PAYLOAD_HASH, "payload is not valid JSON: ${t.message}")
                    }
                    OpenResult.Success(vault, result.header)
                }
                is PayloadResult.WrongPassphrase -> OpenResult.WrongPassphrase(result.detail)
                is PayloadResult.Corrupt -> OpenResult.Corrupt(result.reason, result.detail)
                is PayloadResult.Unsupported -> OpenResult.Unsupported(result.detail)
            }
        } finally {
            (result as? PayloadResult.Success)?.keys?.wipe()
        }
    }

    /**
     * Opens a container and returns the vault together with the session keys
     * the caller can reuse to save subsequent edits without re-running PBKDF2.
     * The caller owns the returned [SessionKeys] and must wipe them on lock.
     */
    fun openWithKeys(bytes: ByteArray, passphrase: CharArray, keyFileMaterial: ByteArray?): OpenKeysResult {
        val result = openPayload(bytes, passphrase, keyFileMaterial)
        return when (result) {
            is PayloadResult.Success -> {
                val vault = try {
                    ModelSerializer.vaultFromJson(String(result.payload, Charsets.UTF_8))
                } catch (t: Throwable) {
                    result.keys.wipe()
                    return OpenKeysResult.Corrupt(CorruptReason.PAYLOAD_HASH, "payload is not valid JSON: ${t.message}")
                }
                OpenKeysResult.Success(vault, result.header, result.keys)
            }
            is PayloadResult.WrongPassphrase -> OpenKeysResult.WrongPassphrase(result.detail)
            is PayloadResult.Corrupt -> OpenKeysResult.Corrupt(result.reason, result.detail)
            is PayloadResult.Unsupported -> OpenKeysResult.Unsupported(result.detail)
        }
    }

    /**
     * Opens a container using already-derived [keys].  Verification is
     * complete (header checksum, header HMAC, GCM tag, payload hash), so a
     * caller that has just sealed a container can prove it opens before
     * committing it to disk.
     */
    fun openPayloadWithKeys(bytes: ByteArray, keys: SessionKeys): PayloadResult {
        if (bytes.size < 12) {
            return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "file is smaller than a container header")
        }
        return try {
            val d = DataInputStream(ByteArrayInputStream(bytes))
            val magic = ByteArray(4).also { d.readFully(it) }
            if (!Bytes.constantTimeEquals(magic, VaultHeaderFormat.MAGIC_BYTES)) {
                return PayloadResult.Corrupt(CorruptReason.MAGIC, "bad magic bytes")
            }
            val version = d.readUnsignedShort()
            if (version != VaultHeaderFormat.CURRENT_VERSION) {
                return PayloadResult.Unsupported("unsupported container version $version")
            }
            val flags = d.readUnsignedShort()
            val headerLength = d.readInt()
            if (headerLength <= 0 || headerLength > bytes.size - 12) {
                return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "invalid header length $headerLength")
            }
            val headerBytes = ByteArray(headerLength).also { d.readFully(it) }
            val ciphertext = ByteArray(bytes.size - 12 - headerLength)
            d.readFully(ciphertext)
            val prefix = VaultHeaderFormat.decodePrefix(headerBytes)
            val header = VaultHeaderFormat.decode(headerBytes)
            if (header.headerChecksum != VaultHeaderFormat.checksum(prefix)) {
                return PayloadResult.Corrupt(CorruptReason.HEADER_CHECKSUM, "header checksum mismatch")
            }
            if (!Bytes.constantTimeEquals(Crypto.hmacSha256(keys.macKey, prefix), header.headerHmac)) {
                return PayloadResult.WrongPassphrase("header authentication failed")
            }
            if (ciphertext.size.toLong() != header.ciphertextLength) {
                return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "ciphertext length mismatch")
            }
            val plaintext = Crypto.aesGcmDecrypt(keys.encryptionKey, header.iv, ciphertext, aadBytes(header, flags and 1 != 0))
                ?: return PayloadResult.WrongPassphrase("payload authentication failed")
            if (!Bytes.constantTimeEquals(Crypto.sha256(plaintext), header.payloadSha256)) {
                return PayloadResult.Corrupt(CorruptReason.PAYLOAD_HASH, "decrypted payload hash mismatch")
            }
            PayloadResult.Success(plaintext, header, keys)
        } catch (t: Throwable) {
            PayloadResult.Corrupt(CorruptReason.TRUNCATED, "container could not be opened with the session keys: ${t.message}")
        }
    }

    /** Opens any container and returns the decrypted payload bytes. */
    fun openPayload(bytes: ByteArray, passphrase: CharArray, keyFileMaterial: ByteArray?): PayloadResult {
        if (bytes.size < 12) {
            return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "file is smaller than a container header")
        }
        val d = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(4).also { d.readFully(it) }
        if (!Bytes.constantTimeEquals(magic, VaultHeaderFormat.MAGIC_BYTES)) {
            return PayloadResult.Corrupt(CorruptReason.MAGIC, "bad magic bytes")
        }
        val version = d.readUnsignedShort()
        if (version != VaultHeaderFormat.CURRENT_VERSION) {
            return PayloadResult.Unsupported("unsupported container version $version")
        }
        val flags = d.readUnsignedShort()
        val headerLength = d.readInt()
        if (headerLength <= 0 || headerLength > bytes.size) {
            return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "invalid header length $headerLength")
        }
        val headerBytes = ByteArray(headerLength).also { d.readFully(it) }
        val ciphertext = ByteArray(bytes.size - 12 - headerLength)
        d.readFully(ciphertext)

        val headerPrefix = VaultHeaderFormat.decodePrefix(headerBytes)
        val header = try {
            VaultHeaderFormat.decode(headerBytes)
        } catch (t: Throwable) {
            return PayloadResult.Corrupt(CorruptReason.TRUNCATED, "header could not be decoded: ${t.message}")
        }

        if (header.kdfId != VaultHeaderFormat.KDF_PBKDF2_SHA256) {
            return PayloadResult.Unsupported("unsupported KDF ${header.kdfId}")
        }
        if (header.cipherId != VaultHeaderFormat.CIPHER_AES256_GCM) {
            return PayloadResult.Unsupported("unsupported cipher ${header.cipherId}")
        }

        val expectedChecksum = VaultHeaderFormat.checksum(headerPrefix)
        if (header.headerChecksum != expectedChecksum) {
            return PayloadResult.Corrupt(
                CorruptReason.HEADER_CHECKSUM,
                "header checksum mismatch (expected $expectedChecksum, found ${header.headerChecksum})"
            )
        }

        val keyFileUsed = flags and 1 != 0
        val keys: SessionKeys = try {
            deriveKeys(passphrase, keyFileMaterial, header.salt, header.iterations, keyFileUsed)
        } catch (t: Throwable) {
            return PayloadResult.Corrupt(CorruptReason.HEADER_HMAC, "key derivation failed: ${t.message}")
        }
        var success = false
        try {
            if (!Bytes.constantTimeEquals(Crypto.hmacSha256(keys.macKey, headerPrefix), header.headerHmac)) {
                return PayloadResult.WrongPassphrase("header authentication failed")
            }

            // Length is authenticated in the header, so a truncated or padded
            // container is a structural fault rather than a bad passphrase.
            if (ciphertext.size.toLong() != header.ciphertextLength) {
                return PayloadResult.Corrupt(
                    CorruptReason.TRUNCATED,
                    "ciphertext is ${ciphertext.size} bytes but the header declares ${header.ciphertextLength}"
                )
            }

            val aad = aadBytes(header, keyFileUsed)
            val plaintext = Crypto.aesGcmDecrypt(keys.encryptionKey, header.iv, ciphertext, aad)
                ?: return PayloadResult.WrongPassphrase("payload authentication failed (wrong passphrase?)")

            if (!Bytes.constantTimeEquals(Crypto.sha256(plaintext), header.payloadSha256)) {
                return PayloadResult.Corrupt(CorruptReason.PAYLOAD_HASH, "decrypted payload hash mismatch")
            }
            success = true
            return PayloadResult.Success(plaintext, header, keys)
        } finally {
            if (!success) keys.wipe()
        }
    }

    // ---------------------------------------------------------------- inspect

    /** Structural inspection only; no passphrase required. */
    fun inspectStructure(bytes: ByteArray): StructureInfo {
        if (bytes.isEmpty()) {
            return StructureInfo(false, CorruptReason.TRUNCATED, "file is empty", null, null, null, null, null, null, null, false, 0)
        }
        if (bytes.size < 12) {
            return StructureInfo(false, CorruptReason.TRUNCATED, "file is smaller than a container header", null, null, null, null, null, null, null, false, bytes.size.toLong())
        }
        val d = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(4).also { runCatching { d.readFully(it) } }
        if (!Bytes.constantTimeEquals(magic, VaultHeaderFormat.MAGIC_BYTES)) {
            return StructureInfo(false, CorruptReason.MAGIC, "bad magic bytes", null, null, null, null, null, null, null, false, bytes.size.toLong())
        }
        val version = d.readUnsignedShort()
        val flags = d.readUnsignedShort()
        val headerLength = d.readInt()
        if (headerLength <= 0 || headerLength > bytes.size - 12) {
            return StructureInfo(false, CorruptReason.TRUNCATED, "invalid header length $headerLength", version, null, null, null, null, null, null, flags and 1 != 0, bytes.size.toLong())
        }
        val headerBytes = ByteArray(headerLength).also { d.readFully(it) }
        return try {
            val header = VaultHeaderFormat.decode(headerBytes)
            val prefix = VaultHeaderFormat.decodePrefix(headerBytes)
            val checksumOk = header.headerChecksum == VaultHeaderFormat.checksum(prefix)
            if (!checksumOk) {
                StructureInfo(false, CorruptReason.HEADER_CHECKSUM, "header checksum mismatch", version, header.vaultName, header.createdAt, header.modifiedAt, header.iterations, header.kdfId, header.cipherId, flags and 1 != 0, bytes.size.toLong())
            } else {
                StructureInfo(true, null, "structure valid", version, header.vaultName, header.createdAt, header.modifiedAt, header.iterations, header.kdfId, header.cipherId, flags and 1 != 0, bytes.size.toLong())
            }
        } catch (t: Throwable) {
            StructureInfo(false, CorruptReason.TRUNCATED, "header decode failed: ${t.message}", version, null, null, null, null, null, null, flags and 1 != 0, bytes.size.toLong())
        }
    }

    /** Verification with the passphrase. */
    fun verify(bytes: ByteArray, passphrase: CharArray, keyFileMaterial: ByteArray?): VerifyResult =
        when (val r = open(bytes, passphrase, keyFileMaterial)) {
            is OpenResult.Success -> VerifyResult.Ok(r.vault, r.header)
            is OpenResult.WrongPassphrase -> VerifyResult.WrongPassphrase(r.detail)
            is OpenResult.Corrupt -> VerifyResult.Corrupt(r.reason, r.detail)
            is OpenResult.Unsupported -> VerifyResult.Corrupt(CorruptReason.VERSION, r.detail)
        }
}
