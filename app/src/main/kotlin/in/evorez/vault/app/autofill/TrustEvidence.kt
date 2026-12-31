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
     * Package names the system reports as the current default browser.
     *
     * `RoleManager.getRoleHolders` is not public API on every compile SDK, so
     * it is called through reflection and the method may be absent.  If the
     * role service is unavailable the browser intent resolution is used as a
     * fallback.  Fails closed to an empty set on any error.
     */
    fun browserRoleHolders(context: Context): Set<String> {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(Context.ROLE_SERVICE) ?: return emptySet()
                val roleManagerClass = Class.forName("android.app.role.RoleManager")
                val roleBrowser = runCatching {
                    roleManagerClass.getField("ROLE_BROWSER").get(null) as String
                }.getOrNull() ?: "android.app.role.BROWSER"
                val available = runCatching {
                    roleManagerClass.getMethod("isRoleAvailable", String::class.java)
                        .invoke(rm, roleBrowser) as? Boolean
                }.getOrNull() ?: false
                if (!available) return emptySet()
                val holders = runCatching {
                    roleManagerClass.getMethod("getRoleHolders", String::class.java)
                        .invoke(rm, roleBrowser) as? List<*>
                }.getOrNull()
                if (holders != null) return holders.filterIsInstance<String>().toSet()
                // Fall through to the intent-based check when the method is absent.
            }
            val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://example.com")
            )
            val resolved = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            return setOfNotNull(resolved?.activityInfo?.packageName)
        } catch (t: Throwable) {
            return emptySet()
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
