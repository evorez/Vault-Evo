package `in`.evorez.vault.core.format

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.crypto.DerivedKeys
import `in`.evorez.vault.core.crypto.KeyDerivation
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.ModelSerializer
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
 */
object VaultCodec {

    // ------------------------------------------------------------------ result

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

    // ------------------------------------------------------------------- seal

    fun seal(
        vault: Vault,
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        iterations: Int = Crypto.DEFAULT_ITERATIONS
    ): ByteArray {
        require(passphrase.isNotEmpty()) { "master passphrase must not be empty" }
        require(iterations >= Crypto.MIN_ITERATIONS) { "iteration count is too low" }
        val plaintext = ModelSerializer.vaultToJson(vault).toByteArray(Charsets.UTF_8)
        val salt = Crypto.newSalt()
        val iv = Crypto.newIv()
        val keys = KeyDerivation.derive(passphrase, keyFileMaterial, salt, iterations)
        try {
            val payloadHash = Crypto.sha256(plaintext)
            val name = vault.name
            val createdAt = vault.createdAt
            val modifiedAt = vault.modifiedAt

            fun buildHeader(cipherLength: Long): VaultHeader {
                val draft = VaultHeader(
                    formatVersion = VaultHeaderFormat.CURRENT_VERSION,
                    kdfId = VaultHeaderFormat.KDF_PBKDF2_SHA256,
                    cipherId = VaultHeaderFormat.CIPHER_AES256_GCM,
                    iterations = iterations,
                    salt = salt,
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
            // once over the final header.  The IV is fixed, so both passes are
            // deterministic.
            val probeHeader = buildHeader(0L)
            val probeAad = aadBytes(probeHeader, keyFileMaterial != null)
            val probeCipher = Crypto.aesGcmEncrypt(keys.encryptionKey, iv, plaintext, probeAad)

            val finalHeader = buildHeader(probeCipher.size.toLong())
            val aad = aadBytes(finalHeader, keyFileMaterial != null)
            val ciphertext = Crypto.aesGcmEncrypt(keys.encryptionKey, iv, plaintext, aad)

            val headerBytes = VaultHeaderFormat.encode(finalHeader)
            val out = ByteArrayOutputStream()
            DataOutputStream(out).use { d ->
                d.write(VaultHeaderFormat.MAGIC_BYTES)
                d.writeShort(VaultHeaderFormat.CURRENT_VERSION)
                d.writeShort(if (keyFileMaterial != null) 1 else 0)
                d.writeInt(headerBytes.size)
                d.write(headerBytes)
                d.write(ciphertext)
            }
            return out.toByteArray()
        } finally {
            keys.wipe()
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
        if (bytes.size < 12) {
            return OpenResult.Corrupt(CorruptReason.TRUNCATED, "file is smaller than a container header")
        }
        val d = DataInputStream(ByteArrayInputStream(bytes))
        val magic = ByteArray(4).also { d.readFully(it) }
        if (!Bytes.constantTimeEquals(magic, VaultHeaderFormat.MAGIC_BYTES)) {
            return OpenResult.Corrupt(CorruptReason.MAGIC, "bad magic bytes")
        }
        val version = d.readUnsignedShort()
        if (version != VaultHeaderFormat.CURRENT_VERSION) {
            return OpenResult.Unsupported("unsupported container version $version")
        }
        val flags = d.readUnsignedShort()
        val headerLength = d.readInt()
        if (headerLength <= 0 || headerLength > bytes.size) {
            return OpenResult.Corrupt(CorruptReason.TRUNCATED, "invalid header length $headerLength")
        }
        val headerBytes = ByteArray(headerLength).also { d.readFully(it) }
        val ciphertext = ByteArray(bytes.size - 12 - headerLength)
        d.readFully(ciphertext)

        val headerPrefix = VaultHeaderFormat.decodePrefix(headerBytes)
        val header = try {
            VaultHeaderFormat.decode(headerBytes)
        } catch (t: Throwable) {
            return OpenResult.Corrupt(CorruptReason.TRUNCATED, "header could not be decoded: ${t.message}")
        }

        if (header.kdfId != VaultHeaderFormat.KDF_PBKDF2_SHA256) {
            return OpenResult.Unsupported("unsupported KDF ${header.kdfId}")
        }
        if (header.cipherId != VaultHeaderFormat.CIPHER_AES256_GCM) {
            return OpenResult.Unsupported("unsupported cipher ${header.cipherId}")
        }

        val expectedChecksum = VaultHeaderFormat.checksum(headerPrefix)
        if (header.headerChecksum != expectedChecksum) {
            return OpenResult.Corrupt(
                CorruptReason.HEADER_CHECKSUM,
                "header checksum mismatch (expected $expectedChecksum, found ${header.headerChecksum})"
            )
        }

        val keys: DerivedKeys = try {
            KeyDerivation.derive(passphrase, keyFileMaterial, header.salt, header.iterations)
        } catch (t: Throwable) {
            return OpenResult.Corrupt(CorruptReason.HEADER_HMAC, "key derivation failed: ${t.message}")
        }
        try {
            if (!Bytes.constantTimeEquals(
                    Crypto.hmacSha256(keys.macKey, headerPrefix), header.headerHmac
                )
            ) {
                return OpenResult.WrongPassphrase("header authentication failed")
            }

            // Length is authenticated in the header, so a truncated or padded
            // container is a structural fault rather than a bad passphrase.
            if (ciphertext.size.toLong() != header.ciphertextLength) {
                return OpenResult.Corrupt(
                    CorruptReason.TRUNCATED,
                    "ciphertext is ${ciphertext.size} bytes but the header declares ${header.ciphertextLength}"
                )
            }

            val aad = aadBytes(header, flags and 1 != 0)
            val plaintext = Crypto.aesGcmDecrypt(keys.encryptionKey, header.iv, ciphertext, aad)
                ?: return OpenResult.WrongPassphrase("payload authentication failed (wrong passphrase?)")

            if (!Bytes.constantTimeEquals(Crypto.sha256(plaintext), header.payloadSha256)) {
                return OpenResult.Corrupt(CorruptReason.PAYLOAD_HASH, "decrypted payload hash mismatch")
            }

            val vault = try {
                ModelSerializer.vaultFromJson(String(plaintext, Charsets.UTF_8))
            } catch (t: Throwable) {
                return OpenResult.Corrupt(CorruptReason.PAYLOAD_HASH, "payload is not valid JSON: ${t.message}")
            }
            return OpenResult.Success(vault, header)
        } finally {
            keys.wipe()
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
            return StructureInfo(false, CorruptReason.TRUNCATED, "invalid header length $headerLength", version.toInt(), null, null, null, null, null, null, flags and 1 != 0, bytes.size.toLong())
        }
        val headerBytes = ByteArray(headerLength).also { d.readFully(it) }
        return try {
            val header = VaultHeaderFormat.decode(headerBytes)
            val prefix = VaultHeaderFormat.decodePrefix(headerBytes)
            val checksumOk = header.headerChecksum == VaultHeaderFormat.checksum(prefix)
            if (!checksumOk) {
                StructureInfo(false, CorruptReason.HEADER_CHECKSUM, "header checksum mismatch", version.toInt(), header.vaultName, header.createdAt, header.modifiedAt, header.iterations, header.kdfId, header.cipherId, flags and 1 != 0, bytes.size.toLong())
            } else {
                StructureInfo(true, null, "structure valid", version.toInt(), header.vaultName, header.createdAt, header.modifiedAt, header.iterations, header.kdfId, header.cipherId, flags and 1 != 0, bytes.size.toLong())
            }
        } catch (t: Throwable) {
            StructureInfo(false, CorruptReason.TRUNCATED, "header decode failed: ${t.message}", version.toInt(), null, null, null, null, null, null, flags and 1 != 0, bytes.size.toLong())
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
