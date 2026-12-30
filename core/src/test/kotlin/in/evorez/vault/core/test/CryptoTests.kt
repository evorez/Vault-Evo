package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.crypto.KeyDerivation
import `in`.evorez.vault.core.util.Bytes
import java.nio.charset.StandardCharsets

/** Primitives are checked against published test vectors, not just round-trips. */
object CryptoTests {

    fun register() {

        Check.test("sha256 matches FIPS 180-4 vector for \"abc\"") {
            Check.eqHex(
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Crypto.sha256("abc".toByteArray(StandardCharsets.UTF_8))
            )
        }

        Check.test("hmac-sha256 matches RFC 4231 test case 2") {
            val key = "Jefe".toByteArray(StandardCharsets.UTF_8)
            val data = "what do ya want for nothing?".toByteArray(StandardCharsets.UTF_8)
            Check.eqHex(
                "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843",
                Crypto.hmacSha256(key, data)
            )
        }

        Check.test("pbkdf2-hmac-sha256 vector c=1") {
            Check.eqHex(
                "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
                Crypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 1, 32)
            )
        }

        Check.test("pbkdf2-hmac-sha256 vector c=2") {
            Check.eqHex(
                "ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43",
                Crypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 2, 32)
            )
        }

        Check.test("pbkdf2-hmac-sha256 vector c=4096") {
            Check.eqHex(
                "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
                Crypto.pbkdf2("password".toByteArray(), "salt".toByteArray(), 4096, 32)
            )
        }

        Check.test("pbkdf2 output blocks are independent (32-byte prefix of 64-byte output)") {
            val password = "correct horse battery staple".toByteArray()
            val salt = Bytes.fromHex("00112233445566778899aabbccddeeff")
            val full = Crypto.pbkdf2(password, salt, 10, 64)
            val first = Crypto.pbkdf2(password, salt, 10, 32)
            Check.eqHex(Bytes.toHex(first), full.copyOf(32))
        }

        Check.test("pbkdf2 rejects non-positive iteration counts") {
            Check.truth(Check.fails { Crypto.pbkdf2("p".toByteArray(), "s".toByteArray(), 0, 32) } != null)
        }

        Check.test("aes-256-gcm matches NIST zero-key/zero-iv tag for empty input") {
            val key = ByteArray(32)
            val iv = ByteArray(12)
            val out = Crypto.aesGcmEncrypt(key, iv, ByteArray(0), ByteArray(0))
            // Empty plaintext => output is exactly the 16-byte tag.
            Check.eqHex("530f8afbc74536b9a963b4f1c4cb738b", out)
        }

        Check.test("aes-256-gcm round-trips binary data") {
            val key = Bytes.random(32)
            val iv = Bytes.random(12)
            val aad = "associated".toByteArray()
            val plain = Bytes.random(2048)
            val cipher = Crypto.aesGcmEncrypt(key, iv, plain, aad)
            val back = Crypto.aesGcmDecrypt(key, iv, cipher, aad)
            Check.eq(Bytes.toHex(plain), back?.let { Bytes.toHex(it) } ?: "")
        }

        Check.test("aes-256-gcm rejects a flipped ciphertext byte") {
            val key = Bytes.random(32)
            val iv = Bytes.random(12)
            val plain = "secret".toByteArray()
            val cipher = Crypto.aesGcmEncrypt(key, iv, plain, ByteArray(0))
            cipher[cipher.size - 1] = (cipher[cipher.size - 1].toInt() xor 1).toByte()
            Check.eq(null, Crypto.aesGcmDecrypt(key, iv, cipher, ByteArray(0)))
        }

        Check.test("aes-256-gcm rejects a flipped AAD byte") {
            val key = Bytes.random(32)
            val iv = Bytes.random(12)
            val aad = "header".toByteArray()
            val cipher = Crypto.aesGcmEncrypt(key, iv, "secret".toByteArray(), aad)
            aad[0] = (aad[0].toInt() xor 1).toByte()
            Check.eq(null, Crypto.aesGcmDecrypt(key, iv, cipher, aad))
        }

        Check.test("aes-256-gcm rejects a wrong key") {
            val key = Bytes.random(32)
            val wrong = Bytes.random(32)
            val iv = Bytes.random(12)
            val cipher = Crypto.aesGcmEncrypt(key, iv, "secret".toByteArray(), ByteArray(0))
            Check.eq(null, Crypto.aesGcmDecrypt(wrong, iv, cipher, ByteArray(0)))
        }

        Check.test("constantTimeEquals detects differences without early exit") {
            val a = ByteArray(64) { it.toByte() }
            val b = ByteArray(64) { it.toByte() }
            Check.truth(Bytes.constantTimeEquals(a, b))
            b[63] = (b[63].toInt() xor 1).toByte()
            Check.truth(!Bytes.constantTimeEquals(a, b))
        }

        Check.test("key file composite differs when a key file is supplied") {
            val pass = "hunter2".toCharArray()
            val noFile = KeyDerivation.compositeKey(pass, null)
            val withFile = KeyDerivation.compositeKey(pass, "keyfile".toByteArray())
            Check.truth(!Bytes.constantTimeEquals(noFile, withFile))
            Bytes.wipe(noFile); Bytes.wipe(withFile)
        }

        Check.test("derived keys are deterministic for identical inputs") {
            val pass = "hunter2".toCharArray()
            val salt = Bytes.random(32)
            val a = KeyDerivation.derive(pass, null, salt, 10)
            val b = KeyDerivation.derive(pass, null, salt, 10)
            Check.eqHex(Bytes.toHex(a.encryptionKey), b.encryptionKey)
            Check.eqHex(Bytes.toHex(a.macKey), b.macKey)
            a.wipe(); b.wipe()
            Bytes.wipe(salt)
        }

        Check.test("derived keys change with the salt") {
            val pass = "hunter2".toCharArray()
            val a = KeyDerivation.derive(pass, null, Bytes.random(32), 10)
            val b = KeyDerivation.derive(pass, null, Bytes.random(32), 10)
            Check.truth(!Bytes.constantTimeEquals(a.encryptionKey, b.encryptionKey))
            a.wipe(); b.wipe()
        }
    }
}
