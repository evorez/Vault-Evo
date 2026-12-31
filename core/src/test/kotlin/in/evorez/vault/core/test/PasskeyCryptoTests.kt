package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.webauthn.PasskeyCrypto
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec

/**
 * WebAuthn / passkey cryptography (Phase 3B).
 *
 * These checks prove that our assertion signatures verify under the same P-256
 * verification a relying party performs, and that the COSE_Key export is the
 * exact EC2/P-256/ES256 map WebAuthn expects.
 */
object PasskeyCryptoTests {

    fun register() {

        Check.test("a generated credential uses an ES256 P-256 key that round-trips") {
            val c = PasskeyCrypto.generateCredential()
            Check.eq(16, c.credentialId.size)
            Check.eq(32, c.userHandle.size)
            Check.truth(c.privateKeyPkcs8.isNotEmpty())
            val cose = c.publicKeyCose
            // map(5), then keys 1,3,0x20,0x21,0x22 — we check the fixed header.
            Check.eq(0xA5, cose[0].toInt() and 0xFF)
            Check.eq(0x01, cose[1].toInt() and 0xFF)
            Check.eq(0x02, cose[2].toInt() and 0xFF) // kty = EC2
            Check.eq(0x03, cose[3].toInt() and 0xFF)
            Check.eq(0x26, cose[4].toInt() and 0xFF) // alg = -7 (ES256)
            checkParsed(cose)
        }

        Check.test("the COSE_Key carries 32-byte x and y and rebuilds a valid public key") {
            val c = PasskeyCrypto.generateCredential()
            val (x, y) = PasskeyCrypto.parseCoseEs256(c.publicKeyCose)
            Check.eq(32, x.size)
            Check.eq(32, y.size)
            val pub = PasskeyCrypto.publicKeyFromCose(c.publicKeyCose)
            Check.truth(pub.w.affineX.signum() > 0)
            Check.truth(pub.w.affineY.signum() > 0)
        }

        Check.test("an assertion signature verifies under standard SHA256withECDSA") {
            val c = PasskeyCrypto.generateCredential()
            val clientData = """{"type":"webauthn.get","challenge":"abc","origin":"https://example.com"}""".toByteArray()
            val authData = PasskeyCrypto.authenticatorDataForAssertion("example.com", 1)
            val sig = PasskeyCrypto.signAssertion(c.privateKeyPkcs8, authData, clientData)
            Check.truth(PasskeyCrypto.verifyAssertion(c.publicKeyCose, authData, clientData, sig))

            // Verify independently against the raw JDK public key, not our helper.
            val signed = authData + `in`.evorez.vault.core.crypto.Crypto.sha256(clientData)
            val verifier = Signature.getInstance("SHA256withECDSA")
            verifier.initVerify(PasskeyCrypto.publicKeyFromCose(c.publicKeyCose))
            verifier.update(signed)
            Check.truth(verifier.verify(sig))
        }

        Check.test("a tampered assertion or wrong key fails verification") {
            val c = PasskeyCrypto.generateCredential()
            val clientData = """{"type":"webauthn.get","challenge":"abc"}""".toByteArray()
            val authData = PasskeyCrypto.authenticatorDataForAssertion("example.com", 5)
            val sig = PasskeyCrypto.signAssertion(c.privateKeyPkcs8, authData, clientData)
            Check.truth(!PasskeyCrypto.verifyAssertion(c.publicKeyCose, authData,
                """{"type":"webauthn.get","challenge":"xyz"}""".toByteArray(), sig))
            val other = PasskeyCrypto.generateCredential()
            Check.truth(!PasskeyCrypto.verifyAssertion(other.publicKeyCose, authData, clientData, sig))
        }

        Check.test("authenticator data encodes the rpId hash, flags and counter") {
            val data = PasskeyCrypto.authenticatorDataForAssertion("github.com", 0x01020304)
            Check.eq(37, data.size)
            val expectedHash = `in`.evorez.vault.core.crypto.Crypto.sha256("github.com".toByteArray())
            Check.truth(data.copyOfRange(0, 32).contentEquals(expectedHash))
            Check.eq(0x05, data[32].toInt()) // UP | UV
            Check.eq(1, data[33].toInt())
            Check.eq(2, data[34].toInt())
            Check.eq(3, data[35].toInt())
            Check.eq(4, data[36].toInt())
        }

        Check.test("fixedLength left-pads and trims big-endian integers") {
            Check.eq(4, PasskeyCrypto.fixedLength(byteArrayOf(1), 4).size)
            val padded = PasskeyCrypto.fixedLength(byteArrayOf(0x7F), 4)
            Check.eq(0, padded[0].toInt())
            Check.eq(0x7F, padded[3].toInt())
            val trimmed = PasskeyCrypto.fixedLength(byteArrayOf(9, 8, 7, 6, 5), 4)
            Check.truth(trimmed.contentEquals(byteArrayOf(8, 7, 6, 5)))
        }
    }

    /** Confirms the exported COSE key is a real EC point on P-256. */
    private fun checkParsed(cose: ByteArray) {
        val (x, y) = PasskeyCrypto.parseCoseEs256(cose)
        val params = java.security.AlgorithmParameters.getInstance("EC").apply {
            init(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.getParameterSpec(java.security.spec.ECParameterSpec::class.java)
        val spec = ECPublicKeySpec(ECPoint(java.math.BigInteger(1, x), java.math.BigInteger(1, y)), params)
        val key = KeyFactory.getInstance("EC").generatePublic(spec)
        Check.truth(key != null)
    }
}
