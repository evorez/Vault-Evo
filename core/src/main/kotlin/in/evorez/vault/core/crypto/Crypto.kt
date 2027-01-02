package `in`.evorez.vault.core.crypto

import `in`.evorez.vault.core.util.Bytes
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic primitives used by the vault container.
 *
 * Design rules (see docs/SECURITY.md):
 *  - No algorithm is invented here.  Every primitive is a published standard
 *    (FIPS / RFC) provided by the platform security provider.
 *  - AES-256-GCM supplies confidentiality *and* authentication of the payload.
 *  - HMAC-SHA-256 authenticates the container header.
 *  - PBKDF2-HMAC-SHA-256 (RFC 8018) derives the keys from the master
 *    passphrase with a high iteration count and a per-vault random salt.
 *
 * PBKDF2 is implemented directly on top of the platform HMAC-SHA-256 rather
 * than through `SecretKeyFactory`, because the composite key is 32 raw bytes
 * and the `PBEKeySpec` char-array API would force a lossy byte->char mapping.
 * The construction follows RFC 8018 section 5.2 exactly and is verified against
 * published test vectors in [Pbkdf2Test].
 */
object Crypto {

    const val KEY_BITS = 256
    const val KEY_BYTES = KEY_BITS / 8            // 32
    const val SALT_BYTES = 32
    const val IV_BYTES = 12                       // GCM standard nonce length
    const val GCM_TAG_BITS = 128
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_ITERATIONS = 100_000

    /** SHA-256 digest of [input]. */
    fun sha256(input: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input)

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    /** HMAC-SHA-256 of [data] under [key]. */
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * PBKDF2-HMAC-SHA-256 (RFC 8018). `password` is treated as raw bytes.
     *
     * The inner loop reuses one initialised [Mac]: `Mac.doFinal` resets the
     * instance back to its post-`init` state, so each iteration is exactly one
     * HMAC pass over 32 bytes.  Calling `Mac.getInstance` + `init` +
     * `hmacSha256` per iteration (as this used to) allocated two objects and
     * re-expanded the key 600 000 times per block; measured on the host JVM
     * that was ~1.6 s per derivation instead of ~0.15 s, and because vault
     * creation ran three derivations on the UI thread the tap on "Create
     * vault" looked like a crash.  The output is unchanged: the RFC test
     * vectors in the host suite pin it byte-for-byte.
     */
    fun pbkdf2(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        outputBytes: Int
    ): ByteArray {
        require(iterations > 0) { "iteration count must be positive" }
        require(outputBytes > 0) { "outputBytes must be positive" }
        val hLen = 32
        val blocks = (outputBytes + hLen - 1) / hLen
        val out = ByteArray(blocks * hLen)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        for (block in 1..blocks) {
            val saltBlock = salt + byteArrayOf(
                (block ushr 24).toByte(),
                (block ushr 16).toByte(),
                (block ushr 8).toByte(),
                block.toByte()
            )
            var u = mac.doFinal(saltBlock)
            val t = u.copyOf()
            for (i in 1 until iterations) {
                u = mac.doFinal(u)
                for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            System.arraycopy(t, 0, out, (block - 1) * hLen, hLen)
        }
        return out.copyOf(outputBytes)
    }

    /** AES-256-GCM encryption. [aad] is authenticated but not encrypted. */
    fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == KEY_BYTES) { "AES key must be 32 bytes" }
        require(iv.size == IV_BYTES) { "GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    /** AES-256-GCM decryption. Returns null when the tag does not verify. */
    fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray? {
        require(key.size == KEY_BYTES) { "AES key must be 32 bytes" }
        require(iv.size == IV_BYTES) { "GCM nonce must be 12 bytes" }
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            if (aad.isNotEmpty()) cipher.updateAAD(aad)
            cipher.doFinal(ciphertext)
        } catch (t: Throwable) {
            // AEADBadTagException => wrong key or tampered ciphertext.
            null
        }
    }

    fun newSalt(): ByteArray = Bytes.random(SALT_BYTES)

    fun newIv(): ByteArray = Bytes.random(IV_BYTES)
}
