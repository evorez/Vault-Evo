package `in`.evorez.vault.core.format

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.util.Bytes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/**
 * The container header of a `.evorez` file.
 *
 * The header is stored in clear so that a vault can be inspected (name, KDF
 * parameters, timestamps) without the passphrase, but it is *authenticated*:
 * a checksum detects structural damage and an HMAC under the derived MAC key
 * detects both tampering and a wrong passphrase.
 */
data class VaultHeader(
    val formatVersion: Int,
    val kdfId: Int,
    val cipherId: Int,
    val iterations: Int,
    val salt: ByteArray,
    val iv: ByteArray,
    val ciphertextLength: Long,
    val payloadSha256: ByteArray,
    val vaultName: String,
    val createdAt: Long,
    val modifiedAt: Long,
    val headerChecksum: Long,
    val headerHmac: ByteArray
) {
    override fun equals(other: Any?): Boolean = other is VaultHeader && other.formatVersion == formatVersion
    override fun hashCode(): Int = formatVersion
}

object VaultHeaderFormat {

    const val MAGIC = "EVRX"
    const val CURRENT_VERSION = 1
    const val KDF_PBKDF2_SHA256 = 1
    const val CIPHER_AES256_GCM = 1

    val MAGIC_BYTES = MAGIC.toByteArray(Charsets.US_ASCII)

    // -------------------------------------------------------------- encode

    fun encode(header: VaultHeader, includeMac: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d ->
            d.writeByte(header.kdfId)
            d.writeByte(header.cipherId)
            d.writeInt(header.iterations)
            d.write(header.salt)
            d.write(header.iv)
            d.writeLong(header.ciphertextLength)
            d.write(header.payloadSha256)
            d.writeInt(header.vaultName.toByteArray(Charsets.UTF_8).size)
            d.write(header.vaultName.toByteArray(Charsets.UTF_8))
            d.writeLong(header.createdAt)
            d.writeLong(header.modifiedAt)
            d.writeLong(header.headerChecksum)
            if (includeMac) d.write(header.headerHmac)
        }
        return out.toByteArray()
    }

    /** Serialises the prefix that the checksum and HMAC are computed over. */
    fun encodePrefix(header: VaultHeader): ByteArray = encode(header, includeMac = false)

    fun checksum(prefix: ByteArray): Long {
        val digest = Crypto.sha256(prefix)
        return ((digest[0].toLong() and 0xFF) shl 24) or
            ((digest[1].toLong() and 0xFF) shl 16) or
            ((digest[2].toLong() and 0xFF) shl 8) or
            (digest[3].toLong() and 0xFF)
    }

    // -------------------------------------------------------------- decode

    fun decode(bytes: ByteArray): VaultHeader {
        require(bytes.size >= 4) { "header too short" }
        val d = DataInputStream(ByteArrayInputStream(bytes))
        val kdfId = d.readUnsignedByte()
        val cipherId = d.readUnsignedByte()
        val iterations = d.readInt()
        val salt = ByteArray(Crypto.SALT_BYTES).also { d.readFully(it) }
        val iv = ByteArray(Crypto.IV_BYTES).also { d.readFully(it) }
        val ciphertextLength = d.readLong()
        val payloadSha256 = ByteArray(32).also { d.readFully(it) }
        val nameLen = d.readInt()
        require(nameLen in 0..1024) { "implausible vault name length" }
        val nameBytes = ByteArray(nameLen).also { d.readFully(it) }
        val createdAt = d.readLong()
        val modifiedAt = d.readLong()
        val headerChecksum = d.readLong()
        val headerHmac = ByteArray(32).also { d.readFully(it) }
        return VaultHeader(
            formatVersion = CURRENT_VERSION,
            kdfId = kdfId,
            cipherId = cipherId,
            iterations = iterations,
            salt = salt,
            iv = iv,
            ciphertextLength = ciphertextLength,
            payloadSha256 = payloadSha256,
            vaultName = String(nameBytes, Charsets.UTF_8),
            createdAt = createdAt,
            modifiedAt = modifiedAt,
            headerChecksum = headerChecksum,
            headerHmac = headerHmac
        )
    }

    /**
     * Extracts the authenticated prefix (everything except the trailing
     * HMAC) with the checksum field zeroed, exactly as [encodePrefix]
     * produces it.  The checksum cannot cover itself, so the field is
     * normalised to zero on both the sealing and the opening path.
     */
    fun decodePrefix(bytes: ByteArray): ByteArray {
        if (bytes.size < 32) return bytes
        val prefix = bytes.copyOf(bytes.size - 32)
        // The 8-byte checksum field is the last field of the prefix.
        for (i in prefix.size - 8 until prefix.size) prefix[i] = 0
        return prefix
    }

    fun hex(bytes: ByteArray): String = Bytes.toHex(bytes)
}
