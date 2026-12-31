package `in`.evorez.vault.app.credentials

import android.content.Context
import `in`.evorez.vault.app.autofill.TrustedBrowsers
import androidx.credentials.provider.CallingAppInfo
import `in`.evorez.vault.core.webauthn.PrivilegedAllowlist

/**
 * Builds the privileged-caller allowlist that the Credential Manager provider
 * passes to `CallingAppInfo.getOrigin()` (Phase 3B).
 *
 * Only browsers the user has explicitly certificate-pinned (the same
 * [TrustedBrowsers] list the Autofill policy uses) are trusted to speak for a
 * web origin. If the list is empty we return null, and the provider treats the
 * request as a non-privileged one (the only origin it will then accept is an
 * `android:apk-key-hash:` origin, which cannot match a domain-bound passkey).
 *
 * The JSON shape and fingerprint formatting live in
 * `core/.../webauthn/PrivilegedAllowlist.kt`, which the host suite tests.
 */
object OriginAllowlist {

    /** JSON allowlist for [CallingAppInfo.getOrigin], or null when none pinned. */
    fun privilegedAllowlistJson(context: Context): String? {
        val browsers = TrustedBrowsers.list(context).map {
            PrivilegedAllowlist.Browser(it.packageName, it.certificateSha256)
        }
        return PrivilegedAllowlist.json(browsers)
    }

    /** `android:apk-key-hash:<b64url(sha256(cert))>` for a non-privileged caller. */
    fun apkKeyHashOrigin(appInfo: CallingAppInfo): String? {
        val certs = appInfo.signingInfoCompat.apkContentsSigners
        if (certs.isEmpty()) return null
        return PrivilegedAllowlist.apkKeyHashOrigin(certs[0].toByteArray())
    }
}
