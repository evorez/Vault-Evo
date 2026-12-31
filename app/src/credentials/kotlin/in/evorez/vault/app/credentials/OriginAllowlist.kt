package `in`.evorez.vault.app.credentials

import android.content.Context
import `in`.evorez.vault.app.autofill.TrustedBrowsers
import `in`.evorez.vault.core.autofill.DigitalAssetLinks
import androidx.credentials.provider.CallingAppInfo
import java.security.MessageDigest

/**
 * Builds the privileged-caller allowlist that the Credential Manager provider
 * passes to `CallingAppInfo.getOrigin()`.
 *
 * Only browsers the user has explicitly certificate-pinned (the same
 * [TrustedBrowsers] list the Autofill policy uses) are trusted to speak for a
 * web origin. If the list is empty we return null, and the provider treats the
 * request as a non-privileged one (the only origin it will then accept is an
 * `android:apk-key-hash:` origin, which cannot match a domain-bound passkey).
 */
object OriginAllowlist {

    /** JSON allowlist for [CallingAppInfo.getOrigin], or null when none pinned. */
    fun privilegedAllowlistJson(context: Context): String? {
        val browsers = TrustedBrowsers.list(context)
        if (browsers.isEmpty()) return null
        val sb = StringBuilder("{\"apps\":[")
        var first = true
        for (browser in browsers) {
            for (cert in browser.certificateSha256) {
                val fingerprint = DigitalAssetLinks.normaliseFingerprint(cert)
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

    /** `android:apk-key-hash:<b64url(sha256(cert))>` for a non-privileged caller. */
    fun apkKeyHashOrigin(appInfo: CallingAppInfo): String? {
        val certs = appInfo.signingInfoCompat.apkContentsSigners
        if (certs.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(certs[0].toByteArray())
        val b64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        return "android:apk-key-hash:$b64"
    }

    /** Inserts colons into a hex fingerprint the way the allowlist format wants. */
    fun colonise(hex: String): String {
        val clean = hex.lowercase().replace(":", "")
        if (clean.length != 64) return hex.uppercase()
        return clean.chunked(2).joinToString(":") { it.uppercase() }
    }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"")
}
