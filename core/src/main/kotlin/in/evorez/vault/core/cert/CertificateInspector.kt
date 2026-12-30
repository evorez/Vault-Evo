package `in`.evorez.vault.core.cert

import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.model.CertificateMeta
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Read-only inspection of certificate files and Android keystores.
 *
 * Everything here runs locally on bytes the user supplied.  Nothing is
 * uploaded, nothing is executed, and no private key is ever extracted: only
 * public metadata (owner, issuer, fingerprints, validity) is produced.
 */
object CertificateInspector {

    /** Parses a PEM/DER X.509 certificate. */
    fun inspectCertificate(bytes: ByteArray): CertificateMeta? {
        val direct = runCatching {
            val factory = CertificateFactory.getInstance("X.509")
            factory.generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
        }.getOrNull()
        if (direct != null) return metaOf(direct)

        // Fall back to extracting the first PEM block out of surrounding text.
        val pem = String(bytes, Charsets.US_ASCII)
        val start = pem.indexOf("-----BEGIN CERTIFICATE-----")
        val end = pem.indexOf("-----END CERTIFICATE-----")
        if (start < 0 || end <= start) return null
        val block = pem.substring(start, end + "-----END CERTIFICATE-----".length).toByteArray(Charsets.US_ASCII)
        return runCatching {
            val cert = CertificateFactory.getInstance("X.509")
                .generateCertificate(ByteArrayInputStream(block)) as X509Certificate
            metaOf(cert)
        }.getOrNull()
    }

    /**
     * Reads public certificate metadata from a PKCS12 or JKS keystore.
     *
     * The password is used only to open the store in memory; neither the
     * keystore bytes nor the password are persisted by this function.  The
     * caller stores the keystore itself as an encrypted attachment.
     */
    fun inspectKeystore(
        bytes: ByteArray,
        password: CharArray,
        preferredAlias: String? = null
    ): List<KeystoreEntry> {
        for (type in listOf("PKCS12", "JKS")) {
            val store = runCatching {
                KeyStore.getInstance(type).apply { load(ByteArrayInputStream(bytes), password) }
            }.getOrNull() ?: continue
            val entries = ArrayList<KeystoreEntry>()
            for (alias in store.aliases().toList()) {
                val cert = runCatching { store.getCertificate(alias) as? X509Certificate }.getOrNull() ?: continue
                val isKeyEntry = runCatching { store.isKeyEntry(alias) }.getOrDefault(false)
                entries += KeystoreEntry(
                    alias = alias,
                    meta = metaOf(cert, keystoreFormat = type),
                    hasPrivateKey = isKeyEntry,
                    preferred = alias == preferredAlias
                )
            }
            if (entries.isNotEmpty()) return entries.sortedByDescending { it.preferred }
        }
        return emptyList()
    }

    private fun metaOf(cert: X509Certificate, keystoreFormat: String? = null): CertificateMeta = CertificateMeta(
        owner = cert.subjectX500Principal.name,
        issuer = cert.issuerX500Principal.name,
        sha1 = hex(MessageDigest.getInstance("SHA-1").digest(cert.encoded)),
        sha256 = hex(MessageDigest.getInstance("SHA-256").digest(cert.encoded)),
        validFrom = cert.notBefore.time,
        validUntil = cert.notAfter.time,
        keystoreFormat = keystoreFormat
    )

    private fun hex(bytes: ByteArray): String = bytes.joinToString(":") { "%02X".format(it) }

    data class KeystoreEntry(
        val alias: String,
        val meta: CertificateMeta,
        val hasPrivateKey: Boolean,
        val preferred: Boolean
    )

    /**
     * Compares a stored certificate fingerprint with the one that signed an
     * APK (or any other certificate).  Colon- and case-insensitive.
     */
    fun fingerprintsMatch(a: String, b: String): Boolean {
        val na = a.replace(":", "").replace(" ", "").lowercase()
        val nb = b.replace(":", "").replace(" ", "").lowercase()
        return na.isNotEmpty() && na == nb
    }

    /** Normalises a fingerprint to uppercase colon-separated pairs. */
    fun normaliseFingerprint(text: String): String {
        val clean = text.replace(":", "").replace(" ", "").uppercase()
        return clean.chunked(2).joinToString(":")
    }

    /** True when the certificate is expired at [nowMillis]. */
    fun isExpired(meta: CertificateMeta, nowMillis: Long = System.currentTimeMillis()): Boolean =
        meta.validUntil < nowMillis

    /** Days until expiry (negative when already expired). */
    fun daysUntilExpiry(meta: CertificateMeta, nowMillis: Long = System.currentTimeMillis()): Int =
        ((meta.validUntil - nowMillis) / (24L * 3600L * 1000L)).toInt()

    /** Heuristic used by the developer-vault picker to offer keystore parsing. */
    fun looksLikeKeystore(bytes: ByteArray, fileName: String): Boolean {
        val name = fileName.lowercase()
        if (name.endsWith(".p12") || name.endsWith(".pfx") || name.endsWith(".jks") || name.endsWith(".keystore")) return true
        if (bytes.size > 4 && bytes[0] == 0x30.toByte()) return true
        return bytes.size >= 4 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xED.toByte()
    }

    fun sha256Hex(bytes: ByteArray): String = `in`.evorez.vault.core.util.Bytes.toHex(Crypto.sha256(bytes))
}
