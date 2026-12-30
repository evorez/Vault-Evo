package `in`.evorez.vault.core.crypto

import `in`.evorez.vault.core.util.Bytes
import java.nio.charset.StandardCharsets

/** The two sub-keys derived from the master secret. */
class DerivedKeys(
    val encryptionKey: ByteArray,
    val macKey: ByteArray
) {
    fun wipe() {
        Bytes.wipe(encryptionKey)
        Bytes.wipe(macKey)
    }
}

/**
 * Turns the user's master passphrase (and optional key file) into the two
 * 256-bit keys that protect a vault.
 *
 * Composite key construction (KeePass-compatible in spirit):
 *   passphraseHash = SHA-256(UTF-8 passphrase)
 *   keyFileHash    = SHA-256(key file material)      // only when a key file is used
 *   composite      = SHA-256(passphraseHash || keyFileHash)
 *
 * Then:
 *   derived  = PBKDF2-HMAC-SHA-256(composite, salt, iterations, 64 bytes)
 *   encKey   = derived[0..32]
 *   macKey   = derived[32..64]
 */
object KeyDerivation {

    const val DERIVED_BYTES = 64

    fun compositeKey(passphrase: CharArray, keyFileMaterial: ByteArray?): ByteArray {
        val ph = Crypto.sha256(String(passphrase).toByteArray(StandardCharsets.UTF_8))
        return try {
            if (keyFileMaterial != null) {
                val kfh = Crypto.sha256(keyFileMaterial)
                try {
                    // Domain-separated fold of the two secrets.
                    Crypto.sha256(ph, kfh)
                } finally {
                    Bytes.wipe(kfh)
                }
            } else {
                // Own copy: the caller wipes the returned array.
                ph.copyOf()
            }
        } finally {
            // Never wipe the array we hand back.
            Bytes.wipe(ph)
        }
    }

    fun derive(
        passphrase: CharArray,
        keyFileMaterial: ByteArray?,
        salt: ByteArray,
        iterations: Int
    ): DerivedKeys {
        val composite = compositeKey(passphrase, keyFileMaterial)
        return try {
            deriveFromComposite(composite, salt, iterations)
        } finally {
            Bytes.wipe(composite)
        }
    }

    fun deriveFromComposite(composite: ByteArray, salt: ByteArray, iterations: Int): DerivedKeys {
        val raw = Crypto.pbkdf2(composite, salt, iterations, DERIVED_BYTES)
        val enc = raw.copyOf(32)
        val mac = raw.copyOfRange(32, 64)
        Bytes.wipe(raw)
        return DerivedKeys(enc, mac)
    }
}
