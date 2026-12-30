package `in`.evorez.vault.core.session

import `in`.evorez.vault.core.format.VaultCodec
import java.nio.charset.StandardCharsets

/**
 * Biometric convenience unlock — the *envelope* layer.
 *
 * Design constraints that shaped this file:
 *
 *  1. **The passphrase still owns the data.**  The vault payload stays sealed
 *     with keys derived from the master passphrase (PBKDF2).  Nothing here
 *     changes the container format or weakens it.
 *  2. **What is stored on the device is a copy of the derived session keys**,
 *     wrapped with an Android Keystore AES-256-GCM key that is created with
 *     `setUserAuthenticationRequired(true)`.  The wrapped blob lives in app
 *     private storage; the Keystore key never leaves the TEE/StrongBox and only
 *     releases the wrapped keys after the platform has confirmed the user's
 *     biometric (or device credential).
 *  3. **The envelope is a cache, never an authority.**  Deleting it, a Keystore
 *     reset, an enrolment change or a failed biometric check all end in "type
 *     your passphrase", never in data loss.
 *  4. **Nothing is written here in plaintext**, and the envelope is bound to
 *     the vault id (AAD) so it cannot be lifted to another vault.
 *
 * Lifecycle:
 *   - after a successful passphrase unlock, the UI offers *Enable biometric
 *     unlock*; enabling wraps the live session keys (vault id, salt,
 *     iterations, kdf/cipher ids, key-file flag, enc key, mac key);
 *   - on the lock screen, if the envelope exists and the platform says the user
 *     can authenticate, *Unlock with biometrics* asks the system, then the
 *     wrapper returns the keys to the caller which re-opens the vault **with
 *     its own cryptographic checks** ([`in`.evorez.vault.core.format.VaultCodec.openPayloadWithKeys]);
 *   - locking does not delete the envelope (it is useless without the Keystore
 *     key); disabling biometrics, changing the passphrase or deleting the
 *     vault does.
 */
object BiometricEnvelope {

    /** Rebuilds the session keys from the packed envelope payload. */
    fun unpack(payload: ByteArray, boundVaultId: String): VaultCodec.SessionKeys? {
        return try {
            var off = 0
            fun byte(): Int = payload[off++].toInt() and 0xFF
            fun int(): Int {
                val v = (byte()) or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)
                return v
            }
            fun bytes(n: Int): ByteArray {
                val out = payload.copyOfRange(off, off + n)
                off += n
                return out
            }
            val magic = bytes(4).toString(StandardCharsets.US_ASCII)
            if (magic != MAGIC) return null
            val version = byte()
            if (version != VERSION) return null
            val idLen = int()
            if (idLen < 0 || idLen > 256 || off + idLen > payload.size) return null
            val vaultId = bytes(idLen).toString(StandardCharsets.UTF_8)
            if (vaultId != boundVaultId) return null
            val formatVersion = int()
            val kdfId = int()
            val cipherId = int()
            val iterations = int()
            val keyFileUsed = byte() != 0
            val saltLen = int()
            if (saltLen != 32) return null
            val salt = bytes(saltLen)
            val encLen = int()
            if (encLen != 32) return null
            val enc = bytes(encLen)
            val macLen = int()
            if (macLen != 32) return null
            val mac = bytes(macLen)
            if (off != payload.size) return null
            VaultCodec.SessionKeys(salt, iterations, kdfId, cipherId, formatVersion, keyFileUsed, enc, mac)
        } catch (t: Throwable) {
            null
        }
    }

    fun pack(vaultId: String, keys: VaultCodec.SessionKeys): ByteArray {
        val id = vaultId.toByteArray(StandardCharsets.UTF_8)
        val out = ArrayList<Byte>(4 + 1 + 4 + id.size + 4 * 4 + 1 + 4 + 32 + 4 + 32 + 4 + 32)
        fun putInt(v: Int) {
            out.add((v and 0xFF).toByte()); out.add(((v ushr 8) and 0xFF).toByte())
            out.add(((v ushr 16) and 0xFF).toByte()); out.add(((v ushr 24) and 0xFF).toByte())
        }
        fun putBytes(b: ByteArray) { for (x in b) out.add(x) }
        putBytes(MAGIC.toByteArray(StandardCharsets.US_ASCII))
        out.add(VERSION.toByte())
        putInt(id.size); putBytes(id)
        putInt(keys.formatVersion); putInt(keys.kdfId); putInt(keys.cipherId); putInt(keys.iterations)
        out.add((if (keys.keyFileUsed) 1 else 0).toByte())
        putInt(keys.salt.size); putBytes(keys.salt)
        putInt(keys.encryptionKey.size); putBytes(keys.encryptionKey)
        putInt(keys.macKey.size); putBytes(keys.macKey)
        return out.toByteArray()
    }

    const val MAGIC = "EVBE"
    const val VERSION = 1
}
