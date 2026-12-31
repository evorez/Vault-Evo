package `in`.evorez.vault.app.autofill

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.os.Build
import `in`.evorez.vault.core.autofill.DigitalAssetLinks
import `in`.evorez.vault.core.autofill.RequestContext
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.util.Bytes

/**
 * Gathers the platform facts [RequestContext] needs for one fill request:
 * the requesting package's signing certificates, whether the system considers
 * it the default browser, and whether the system's domain verification says
 * this package owns the requested web domain.
 *
 * Everything here fails closed:
 *  - a package whose certificates cannot be read yields an EMPTY list, which
 *    makes [AutofillPolicy] refuse any app match for it;
 *  - an unknown browser role or missing domain-verification answer yields
 *    `false`, never a guess.
 */
internal object TrustEvidence {

    /**
     * SHA-256 fingerprints (lower-case hex, no separators) of every signing
     * certificate the package currently has.  Returns an empty list when the
     * package is not visible or not installed.
     */
    fun signingCertificateFingerprints(context: Context, packageName: String?): List<String> {
        if (packageName.isNullOrBlank()) return emptyList()
        return try {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
            }
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo: SigningInfo? = info.signingInfo
                when {
                    signingInfo == null -> emptyArray()
                    signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners ?: emptyArray()
                    else -> signingInfo.signingCertificateHistory ?: emptyArray()
                }
            } else {
                @Suppress("DEPRECATION")
                info.signatures ?: emptyArray()
            }
            signatures.map { sig -> Bytes.toHex(Crypto.sha256(sig.toByteArray())) }.distinct()
        } catch (t: Throwable) {
            emptyList()
        }
    }

    /**
     * The package the system resolves as the user's default browser.
     *
     * Uses only documented public API: an `ACTION_VIEW` https+BROWSABLE intent
     * resolved with `MATCH_DEFAULT_ONLY`.  There is no public way to enumerate
     * role holders (`RoleManager.getRoleHolders` is a system API that requires
     * MANAGE_ROLE_HOLDERS), so the default-browser resolution is the supported
     * equivalent.  When no default browser is set the resolver returns the
     * system chooser (`android`), which is explicitly rejected instead of
     * being trusted.  Fails closed to an empty set on any error.
     */
    fun browserRoleHolders(context: Context): Set<String> {
        return try {
            val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://example.com")
            )
            intent.addCategory(android.content.Intent.CATEGORY_BROWSABLE)
            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?: return emptySet()
            val info = resolved.activityInfo ?: return emptySet()
            val pkg = info.packageName
            if (pkg.isNullOrBlank()) return emptySet()
            // No default browser set: the resolver hands back the system chooser.
            if (pkg == "android") return emptySet()
            setOf(pkg)
        } catch (t: Throwable) {
            emptySet()
        }
    }

    /**
     * Asks the system's domain-verification service whether [packageName] is
     * the verified owner of [domain] (the OS performed the Digital Asset Links
     * fetch and check).  Falls back to `false` on every error.
     */
    fun domainVerifiedForPackage(context: Context, packageName: String?, domain: String?): Boolean {
        if (packageName.isNullOrBlank() || domain.isNullOrBlank()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            val dvm = context.getSystemService(android.content.pm.verify.domain.DomainVerificationManager::class.java)
                ?: return false
            val userState = dvm.getDomainVerificationUserState(packageName) ?: return false
            val state = userState.hostToStateMap[domain]
            state == android.content.pm.verify.domain.DomainVerificationUserState.DOMAIN_STATE_VERIFIED
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Builds the full context for a request, including the in-app settings
     * (switch + strict hardware mode) and the live session flag.
     */
    fun buildContext(
        context: Context,
        requestPackage: String?,
        webDomains: Set<String>,
        enabled: Boolean,
        sessionValid: Boolean,
        hardwareBacked: Boolean,
        requireHardwareBacked: Boolean
    ): RequestContext {
        val certs = signingCertificateFingerprints(context, requestPackage)
        val browsers = browserRoleHolders(context)
        val roleTrusted = requestPackage != null && browsers.any { it.equals(requestPackage, ignoreCase = true) }
        val userTrusted = DigitalAssetLinks.isTrustedBrowser(
            TrustedBrowsers.list(context), requestPackage, certs
        )
        val singleDomain = webDomains.singleOrNull()
        val verified = singleDomain != null && domainVerifiedForPackage(context, requestPackage, singleDomain)
        return RequestContext(
            requestPackage = requestPackage,
            requestSigningCertificates = certs,
            webDomains = webDomains,
            browserTrusted = roleTrusted || userTrusted,
            domainVerifiedForPackage = verified,
            requireHardwareBacked = requireHardwareBacked,
            hardwareBacked = hardwareBacked,
            enabled = enabled,
            sessionValid = sessionValid
        )
    }
}
