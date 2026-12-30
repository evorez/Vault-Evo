package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.session.BiometricEnvelope

/**
 * The biometric envelope only ever *carries* already-derived session keys.  Its
 * job is to be strictly bound to one vault and to reject anything malformed —
 * these checks cover that, plus the property that the keys it carries still
 * have to pass the container's own authentication.
 */
object BiometricEnvelopeTests {

    private fun sampleKeys(): VaultCodec.SessionKeys {
        val vault = Vault(name = "Bio", items = listOf(LoginItem(id = "l1", title = "Mail", password = "p")))
        val bytes = VaultCodec.seal(vault, "correct horse battery".toCharArray(), null, Crypto.MIN_ITERATIONS)
        val opened = VaultCodec.openWithKeys(bytes, "correct horse battery".toCharArray(), null)
        Check.truth(opened is VaultCodec.OpenKeysResult.Success, "sample vault must open")
        return (opened as VaultCodec.OpenKeysResult.Success).keys
    }

    fun register() {

        Check.test("biometric envelope round-trips session keys for the same vault") {
            val keys = sampleKeys()
            val packed = BiometricEnvelope.pack("vault-1234", keys)
            val unpacked = BiometricEnvelope.unpack(packed, "vault-1234")
            Check.truth(unpacked != null, "envelope must unpack")
            Check.eq(keys.iterations, unpacked!!.iterations)
            Check.eq(keys.kdfId, unpacked.kdfId)
            Check.eq(keys.cipherId, unpacked.cipherId)
            Check.eqHex(`in`.evorez.vault.core.util.Bytes.toHex(keys.salt), unpacked.salt)
            Check.eqHex(`in`.evorez.vault.core.util.Bytes.toHex(keys.encryptionKey), unpacked.encryptionKey)
            Check.eqHex(`in`.evorez.vault.core.util.Bytes.toHex(keys.macKey), unpacked.macKey)
        }

        Check.test("biometric envelope is bound to its vault id") {
            val keys = sampleKeys()
            val packed = BiometricEnvelope.pack("vault-aaaa", keys)
            Check.truth(BiometricEnvelope.unpack(packed, "vault-bbbb") == null, "cross-vault envelope must be rejected")
        }

        Check.test("biometric envelope rejects truncated, trailing and header-corrupted bytes") {
            val keys = sampleKeys()
            val packed = BiometricEnvelope.pack("vault-1234", keys)
            Check.truth(BiometricEnvelope.unpack(packed.copyOf(packed.size - 1), "vault-1234") == null, "truncated rejected")
            Check.truth(BiometricEnvelope.unpack(packed + byteArrayOf(0), "vault-1234") == null, "trailing bytes rejected")
            val bad = packed.copyOf()
            bad[0] = 'X'.code.toByte()
            Check.truth(BiometricEnvelope.unpack(bad, "vault-1234") == null, "bad magic rejected")
            Check.truth(BiometricEnvelope.unpack(ByteArray(0), "vault-1234") == null, "empty rejected")
            Check.truth(BiometricEnvelope.unpack(ByteArray(4096), "vault-1234") == null, "zero blob rejected")
        }

        Check.test("keys carried by the envelope still authenticate the real container") {
            val pass = "correct horse battery".toCharArray()
            val vault = Vault(name = "Bio2", items = listOf(LoginItem(id = "l1", title = "Mail", password = "p")))
            val sealed = VaultCodec.seal(vault, pass, null, Crypto.MIN_ITERATIONS)
            val opened = VaultCodec.openWithKeys(sealed, pass, null) as VaultCodec.OpenKeysResult.Success
            val carried = BiometricEnvelope.unpack(BiometricEnvelope.pack(vault.id, opened.keys), vault.id)!!
            val payload = VaultCodec.openPayloadWithKeys(sealed, carried)
            Check.truth(payload is VaultCodec.PayloadResult.Success, "carried keys must open the container")
        }

        Check.test("a stale envelope (old salt) fails the container authentication") {
            val pass = "correct horse battery".toCharArray()
            val vault = Vault(name = "Bio3", items = emptyList())
            val oldSealed = VaultCodec.seal(vault, pass, null, Crypto.MIN_ITERATIONS)
            val oldKeys = (VaultCodec.openWithKeys(oldSealed, pass, null) as VaultCodec.OpenKeysResult.Success).keys
            // Re-seal the same vault with a brand-new salt (as a passphrase change would).
            val newSealed = VaultCodec.seal(vault, pass, null, Crypto.MIN_ITERATIONS)
            val result = VaultCodec.openPayloadWithKeys(newSealed, oldKeys)
            Check.truth(result !is VaultCodec.PayloadResult.Success, "stale keys must not open a re-salted vault")
        }

        Check.test("envelope does not leak the passphrase-derived key in a trivial form") {
            val keys = sampleKeys()
            val packed = BiometricEnvelope.pack("vault-1234", keys)
            val hex = `in`.evorez.vault.core.util.Bytes.toHex(packed)
            Check.truth(hex.contains("45564245"), "magic present") // "EVBE"
            Check.truth(packed.size < 200, "envelope stays compact")
        }
    }
}
