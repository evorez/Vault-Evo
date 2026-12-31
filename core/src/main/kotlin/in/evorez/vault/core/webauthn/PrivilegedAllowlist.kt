package `in`.evorez.vault.core.webauthn

import java.util.Base64

/**
 * Builds the privileged-caller allowlist JSON that Android's Credential Manager
 * passes to `CallingAppInfo.getOrigin(privilegedAllowlist)`, and the
 * `android:apk-key-hash:` origin used for non-privileged callers (Phase 3B).
 *
 * Pure logic, kept in `:core` so it is exercised by the host-side test suite.
 * The document shape is the documented one: a top-level `apps` array of
 * `{type: "android", info: {package_name, signatures: [{build, cert_fingerprint_sha256}]}}`.
 */
object PrivilegedAllowlist {

    /** A certificate-pinned browser: package name plus SHA-256 cert fingerprints. */
    data class Browser(val packageName: String, val certificateSha256: Set<String>)

    /**
     * Returns the allowlist JSON, or null when there is nothing to pin (the
     * provider then treats every caller as non-privileged).
     */
    fun json(browsers: List<Browser>): String? {
        val sb = StringBuilder("{\"apps\":[")
        var first = true
        for (browser in browsers) {
            for (cert in browser.certificateSha256) {
                val fingerprint = normalise(cert)
                if (fingerprint.isEmpty()) continue
                if (!first) sb.append(',')
                first = false
                sb.append("{\"type\":\"android\",\"info\":{\"package_name\":\"")
                    .append(escape(browser.packageName))
                    .append("\",\"signatures\":[{\"build\":\"release\",\"cert_fingerprint_sha256\":\"")
                    .append(escape(colonise(fingerprint)))
                    .append("\"}]}}")
            }
        }
        sb.append("]}")
        return if (first) null else sb.toString()
    }

    /** `android:apk-key-hash:<b64url(sha256(certDer))>` for a non-privileged caller. */
    fun apkKeyHashOrigin(certDer: ByteArray): String {
        val digest = `in`.evorez.vault.core.crypto.Crypto.sha256(certDer)
        return "android:apk-key-hash:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    /** Lower-cased hex of a fingerprint with colons and whitespace removed. */
    fun normalise(hex: String): String =
        hex.lowercase().replace(":", "").replace(" ", "").filter { it in "0123456789abcdef" }

    /** Inserts colons into a 64-hex fingerprint the way the allowlist wants it. */
    fun colonise(hex: String): String {
        val clean = normalise(hex)
        if (clean.length != 64) return hex.uppercase()
        return clean.chunked(2).joinToString(":") { it.uppercase() }
    }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")
}
