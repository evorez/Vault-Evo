package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.cert.CertificateInspector
import `in`.evorez.vault.core.model.CertificateMeta

/**
 * Certificate inspection tests use a *synthetic* self-signed certificate
 * generated for the test suite (CN=Evorez Synthetic Test).  It is not a real
 * developer credential and carries no private-key material that matters.
 */
object CertificateTests {

    private fun resource(name: String): ByteArray =
        CertificateTests::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes() }
            ?: throw AssertionError("missing test resource $name")

    fun register() {

        Check.test("a PEM certificate yields owner, issuer and validity") {
            val meta = CertificateInspector.inspectCertificate(resource("synthetic-cert.pem"))
            Check.truth(meta != null, "PEM should parse")
            Check.truth(meta!!.owner.contains("Evorez Synthetic Test"), "owner was ${meta.owner}")
            Check.truth(meta.issuer.contains("Evorez Labs"), "issuer was ${meta.issuer}")
            Check.truth(meta.validUntil > meta.validFrom)
        }

        Check.test("a PEM with surrounding text still parses") {
            val pem = String(resource("synthetic-cert.pem"))
            val messy = ("Bag Attributes\n   friendlyName: test\n" + pem + "\n# trailing\n").toByteArray()
            Check.truth(CertificateInspector.inspectCertificate(messy) != null)
        }

        Check.test("fingerprints are colon-separated uppercase hex of the right length") {
            val meta = CertificateInspector.inspectCertificate(resource("synthetic-cert.pem"))!!
            val sha1Parts = meta.sha1.split(":")
            Check.eq(20, sha1Parts.size)
            Check.truth(sha1Parts.all { it.length == 2 && it == it.uppercase() })
            Check.eq(32, meta.sha256.split(":").size)
            Check.truth(meta.sha256.matches(Regex("[0-9A-F:]+")))
        }

        Check.test("garbage and empty input are refused rather than throwing") {
            Check.truth(CertificateInspector.inspectCertificate(ByteArray(0)) == null)
            Check.truth(CertificateInspector.inspectCertificate("not a cert".toByteArray()) == null)
            Check.truth(CertificateInspector.inspectCertificate(ByteArray(64) { 7 }) == null)
        }

        Check.test("a PKCS12 keystore exposes public metadata and key-entry flag") {
            val entries = CertificateInspector.inspectKeystore(
                resource("synthetic-keystore.p12"),
                "testpass".toCharArray(),
                preferredAlias = "evorez-test"
            )
            Check.eq(1, entries.size)
            Check.eq("evorez-test", entries[0].alias)
            Check.truth(entries[0].hasPrivateKey)
            Check.truth(entries[0].preferred)
            Check.truth(entries[0].meta.owner.contains("Evorez Synthetic Test"))
            Check.eq("PKCS12", entries[0].meta.keystoreFormat)
        }

        Check.test("a keystore with the wrong password is refused") {
            val entries = CertificateInspector.inspectKeystore(
                resource("synthetic-keystore.p12"),
                "wrong-password".toCharArray()
            )
            Check.truth(entries.isEmpty(), "wrong password must not yield metadata")
        }

        Check.test("keystore metadata never includes private key bytes") {
            val entries = CertificateInspector.inspectKeystore(resource("synthetic-keystore.p12"), "testpass".toCharArray())
            val meta = entries[0].meta
            // CertificateMeta has no field that can carry key material; assert
            // the reference stays limited to public values.
            Check.truth(meta.sha256.isNotEmpty() && meta.owner.isNotEmpty())
            Check.truth(!meta.owner.contains("PRIVATE"))
        }

        Check.test("fingerprint comparison ignores case, colons and spaces") {
            Check.truth(CertificateInspector.fingerprintsMatch("AA:BB:CC", "aa bb cc"))
            Check.truth(CertificateInspector.fingerprintsMatch("aabbcc", "AA:BB:CC"))
            Check.truth(!CertificateInspector.fingerprintsMatch("AA:BB:CC", "AA:BB:CD"))
            Check.truth(!CertificateInspector.fingerprintsMatch("", ""))
        }

        Check.test("fingerprints can be normalised for display") {
            Check.eq("AA:BB:CC", CertificateInspector.normaliseFingerprint("aa bb cc"))
            Check.eq("AA:BB:CC", CertificateInspector.normaliseFingerprint("AA:BB:CC"))
        }

        Check.test("expiry helpers report expired and remaining days") {
            val now = 1_700_000_000_000L
            val expired = CertificateMeta("o", "i", "AA", "BB", now - 10_000_000_000L, now - 3L * 24 * 3600 * 1000, null)
            Check.truth(CertificateInspector.isExpired(expired, now))
            Check.truth(CertificateInspector.daysUntilExpiry(expired, now) < 0)
            val valid = CertificateMeta("o", "i", "AA", "BB", now, now + 5L * 24 * 3600 * 1000, null)
            Check.truth(!CertificateInspector.isExpired(valid, now))
            Check.truth(CertificateInspector.daysUntilExpiry(valid, now) in 4..5, "got ${CertificateInspector.daysUntilExpiry(valid, now)}")
        }

        Check.test("keystore detection recognises p12/jks by name and header") {
            Check.truth(CertificateInspector.looksLikeKeystore(ByteArray(4), "release.p12"))
            Check.truth(CertificateInspector.looksLikeKeystore(ByteArray(4), "release.keystore"))
            Check.truth(CertificateInspector.looksLikeKeystore(byteArrayOf(0x30, 0, 0, 0, 0), "blob.bin"))
            Check.truth(!CertificateInspector.looksLikeKeystore("plain".toByteArray(), "notes.txt"))
        }

        Check.test("certificate bytes can be hashed for attachment integrity") {
            val bytes = resource("synthetic-cert.pem")
            Check.eq(64, CertificateInspector.sha256Hex(bytes).length)
            Check.eq(CertificateInspector.sha256Hex(bytes), CertificateInspector.sha256Hex(bytes.copyOf()))
        }
    }
}
