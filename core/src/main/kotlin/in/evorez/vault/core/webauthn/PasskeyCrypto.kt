package `in`.evorez.vault.core.webauthn

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.util.Bytes
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec

/**
 * WebAuthn / passkey cryptography for Vault Evo.
 *
 * Every primitive is standard and platform-provided — no algorithm is invented
 * here:
 *  - Credential key pairs are ECDSA over P-256 (`secp256r1`), i.e. the COSE
 *    algorithm `ES256` (-7) required by WebAuthn for passkeys.
 *  - Signatures are ASN.1 DER ECDSA-SHA256 over
 *    `authenticatorData || SHA-256(clientDataJSON)` (WebAuthn §6.3.3), exactly
 *    as a relying party verifies them.
 *  - The public key is exported in the COSE_Key CBOR map WebAuthn requires for
 *    `attestationObject` (EC2, curve P-256, x/y as 32-byte big-endian).
 *  - Credential ids are 16 random bytes; user handles are opaque random bytes.
 *
 * The private key never leaves the encrypted vault: it is stored as PKCS#8 and
 * is only decrypted in memory while the vault is unlocked.
 */
object PasskeyCrypto {

    const val COSE_ALG_ES256: Int = -7
    const val COSE_KTY_EC2: Int = 2
    const val COSE_CRV_P256: Int = 1

    /** A fresh passkey credential: opaque id, P-256 key pair, user handle. */
    class Credential(
        val credentialId: ByteArray,
        val privateKeyPkcs8: ByteArray,
        val publicKeyCose: ByteArray,
        val userHandle: ByteArray
    )

    private val ecParams: ECParameterSpec by lazy {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        params.getParameterSpec(ECParameterSpec::class.java)
    }

    /** Generates a new ES256 passkey credential. */
    fun generateCredential(): Credential {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec("secp256r1"))
        val pair = generator.generateKeyPair()
        val publicKey = pair.public as ECPublicKey
        return Credential(
            credentialId = Bytes.random(16),
            privateKeyPkcs8 = pair.private.encoded,
            publicKeyCose = coseFromPublicKey(publicKey),
            userHandle = Bytes.random(32)
        )
    }

    /**
     * COSE_Key CBOR for an ES256 public key (`attestationObject` format):
     * `{1: 2, 3: -7, -1: 1, -2: x, -3: y}` with 32-byte x and y.
     */
    fun coseFromPublicKey(key: ECPublicKey): ByteArray {
        val x = fixedLength(key.w.affineX.toByteArray(), 32)
        val y = fixedLength(key.w.affineY.toByteArray(), 32)
        // CBOR map of 5 pairs, integers and byte strings only.
        val out = ArrayList<Byte>()
        out.add(0xA5.toByte())                    // map(5)
        out.add(0x01); out.add(0x02)              // 1: kty = EC2 (2)
        out.add(0x03); out.add(0x26)              // 3: alg = ES256 (-7)
        out.add(0x20); out.add(0x01)              // -1: crv = P-256 (1)
        out.add(0x21); out.add(0x58); out.add(0x20.toByte()); x.forEach { out.add(it) } // -2: x
        out.add(0x22); out.add(0x58); out.add(0x20.toByte()); y.forEach { out.add(it) } // -3: y
        return out.toByteArray()
    }

    /** Rebuilds the public key from stored COSE bytes (for assertion signing). */
    fun publicKeyFromCose(cose: ByteArray): ECPublicKey {
        val (x, y) = parseCoseEs256(cose)
        val point = ECPoint(BigInteger(1, x), BigInteger(1, y))
        val spec = ECPublicKeySpec(point, ecParams)
        return KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
    }

    /** Parses x/y out of the COSE map produced by [coseFromPublicKey]. */
    fun parseCoseEs256(cose: ByteArray): Pair<ByteArray, ByteArray> {
        var x: ByteArray? = null
        var y: ByteArray? = null
        var i = 0
        fun rb(): Int = cose[i++].toInt() and 0xFF
        if (cose.isEmpty() || (rb() and 0xF0) != 0xA0) throw IllegalArgumentException("not a COSE map")
        val count = cose[0].toInt() and 0x0F
        i = 1
        repeat(count) {
            val key = rb() // 1, 3, 0x20(-1), 0x21(-2), 0x22(-3)
            val isByteString = (cose[i].toInt() and 0xE0) == 0x40
            if (isByteString) {
                i++
                val len = rb()
                if (len and 0x80 != 0) {
                    // We only ever write 0x58 0x20; reject anything else.
                    throw IllegalArgumentException("unexpected CBOR byte-string length")
                }
                val value = cose.copyOfRange(i, i + len)
                i += len
                when (key) {
                    0x21 -> x = value
                    0x22 -> y = value
                }
            } else {
                // Small integer value (one byte).
                i++
                when (key) {
                    0x20 -> { /* crv */ }
                    else -> { /* kty / alg */ }
                }
            }
        }
        val xx = x ?: throw IllegalArgumentException("missing x")
        val yy = y ?: throw IllegalArgumentException("missing y")
        if (xx.size != 32 || yy.size != 32) throw IllegalArgumentException("P-256 coordinates must be 32 bytes")
        return xx to yy
    }

    /**
     * Signs the WebAuthn assertion:
     * `signature = ECDSA(privateKey, SHA-256(authenticatorData || SHA-256(clientDataJSON)))`.
     */
    fun signAssertion(privateKeyPkcs8: ByteArray, authenticatorData: ByteArray, clientDataJson: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("EC")
            .generatePrivate(PKCS8EncodedKeySpec(privateKeyPkcs8))
        val signedData = authenticatorData + Crypto.sha256(clientDataJson)
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(key)
        signer.update(signedData)
        return signer.sign()
    }

    /** Verifies an assertion signature (used by tests and the self-check). */
    fun verifyAssertion(publicKeyCose: ByteArray, authenticatorData: ByteArray, clientDataJson: ByteArray, signature: ByteArray): Boolean {
        return try {
            val key = publicKeyFromCose(publicKeyCose)
            val signedData = authenticatorData + Crypto.sha256(clientDataJson)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(key)
            verifier.update(signedData)
            verifier.verify(signature)
        } catch (t: Throwable) {
            false
        }
    }

    /** Authentication data for an assertion: rpIdHash(32) || flags(1) || signCount(4). */
    fun authenticatorDataForAssertion(rpId: String, signCount: Int, userPresent: Boolean = true, userVerified: Boolean = true): ByteArray {
        val out = ByteArray(37)
        System.arraycopy(Crypto.sha256(rpId.toByteArray(Charsets.UTF_8)), 0, out, 0, 32)
        out[32] = ((if (userPresent) 0x01 else 0) or (if (userVerified) 0x04 else 0)).toByte()
        out[33] = ((signCount ushr 24) and 0xFF).toByte()
        out[34] = ((signCount ushr 16) and 0xFF).toByte()
        out[35] = ((signCount ushr 8) and 0xFF).toByte()
        out[36] = (signCount and 0xFF).toByte()
        return out
    }

    /** Left-pads (or trims) a big-endian integer to [size] bytes. */
    fun fixedLength(value: ByteArray, size: Int): ByteArray {
        if (value.size == size) return value
        val out = ByteArray(size)
        if (value.size > size) {
            System.arraycopy(value, value.size - size, out, 0, size)
        } else {
            System.arraycopy(value, 0, out, size - value.size, value.size)
        }
        return out
    }
}
