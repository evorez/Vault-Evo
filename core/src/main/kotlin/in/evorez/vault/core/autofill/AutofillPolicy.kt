package `in`.evorez.vault.core.autofill

import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/** Minimal description of the unlock signal, used for logic tests. */
data class SessionSignal(val vaultId: String?, val expiresAt: Long, val now: Long) {
    val valid: Boolean get() = vaultId != null && expiresAt > now
}

/** How strongly a saved URL matches the origin a fill request came from. */
enum class UrlMatch { NONE, EXACT_HOST, BASE_DOMAIN }

/** Why a request was refused; useful for the in-app diagnostic copy. */
enum class Refusal {
    DISABLED,           // in-app switch off
    SESSION_LOCKED,     // vault not unlocked in the app
    HARDWARE_REQUIRED,  // strict mode and the device key is not hardware-backed
    NO_ORIGIN,          // no package and no web domain: nothing to verify against
    AMBIGUOUS_ORIGIN,   // more than one distinct web domain in the same request
    INVALID_DOMAIN,     // IP literal, bare public suffix or malformed host
    UNVERIFIED_BROWSER, // webpage request from an app that is not a trusted browser
    NO_MATCH            // verified origin, but no login is bound to it
}

/** What the platform told us about the app making the fill request. */
data class RequestContext(
    /** Requesting activity's package (the app being filled). */
    val requestPackage: String? = null,
    /** SHA-256 fingerprints of every signing certificate the package currently has. */
    val requestSigningCertificates: List<String> = emptyList(),
    /** Distinct `webDomain`s reported by WebView nodes in the request. */
    val webDomains: Set<String> = emptySet(),
    /**
     * True when the requesting app is the system's default browser
     * (`RoleManager.ROLE_BROWSER`) or a browser the user explicitly
     * fingerprinted and trusted.
     */
    val browserTrusted: Boolean = false,
    /**
     * True when the operating system's domain verification reports that this
     * exact package is the verified owner of the requested web domain (the
     * system performed the Digital Asset Links check).
     */
    val domainVerifiedForPackage: Boolean = false,
    /** Strict mode: only serve when the Keystore is hardware-backed. */
    val requireHardwareBacked: Boolean = false,
    val hardwareBacked: Boolean = true,
    /** In-app autofill switch. */
    val enabled: Boolean = true,
    /** The vault is unlocked in the app process right now. */
    val sessionValid: Boolean = true
)

/** A candidate login and how it was matched. Never carries the password. */
data class Candidate(val login: LoginItem, val match: UrlMatch, val verifiedBy: String)

/** The complete decision for one fill request. */
data class Decision(
    val serve: Boolean,
    val refusal: Refusal?,
    val candidates: List<Candidate>,
    /** A short, non-secret explanation for logs/diagnostics. */
    val reason: String
)

/**
 * All autofill exposure rules live here so they can be reviewed and host-tested
 * without an Android device. The Android service only gathers facts
 * ([RequestContext]) and shows the returned datasets.
 *
 * Trust rules, in the order they are applied:
 *
 *  1. **Session**: the in-app switch is on and the vault is unlocked.
 *  2. **Origin**: a request must carry either a web domain (a WebView page) or
 *     the requesting package (a native app). Nothing is offered without one.
 *  3. **Web page requests** are only answered when the requesting app is a
 *     trusted browser (system browser role, or a user-trusted browser
 *     fingerprint) *or* the operating system's Digital Asset Links
 *     verification says this package owns the domain. Exactly one distinct
 *     domain may be present; IP literals and bare public suffixes are refused.
 *  4. **Native app requests** are only answered when the login carries an
 *     explicit [AppBinding] for that package whose recorded signing
 *     certificate fingerprints equal the package's current certificates.
 *  5. **Domain matching** compares with the Public Suffix List. `example.com`
 *     matches its own sub-domains; a login saved for a *sub-domain*
 *     (`accounts.example.com`) is never offered to the parent or a sibling,
 *     because that direction is ambiguous. `www.` is treated as equivalent to
 *     the bare host.
 */
object AutofillPolicy {

    /**
     * Decides which logins (if any) may be offered to a fill request.
     */
    fun decide(vault: Vault, ctx: RequestContext): Decision {
        if (!ctx.enabled) return Decision(false, Refusal.DISABLED, emptyList(), "autofill switch is off")
        if (!ctx.sessionValid) return Decision(false, Refusal.SESSION_LOCKED, emptyList(), "vault is locked")
        if (ctx.requireHardwareBacked && !ctx.hardwareBacked) {
            return Decision(false, Refusal.HARDWARE_REQUIRED, emptyList(), "strict mode needs hardware-backed keys")
        }

        val domains = ctx.webDomains.mapNotNull { PublicSuffix.canonicalHost(it) }.filter { it.isNotBlank() }.toSet()
        if (domains.size > 1) {
            return Decision(false, Refusal.AMBIGUOUS_ORIGIN, emptyList(), "more than one web domain in the request")
        }

        if (domains.isNotEmpty()) return decideWeb(vault, ctx, domains.first())
        return decideApp(vault, ctx)
    }

    private fun active(login: LoginItem): Boolean =
        !login.trashed && !login.archived && login.password.isNotEmpty()

    // --------------------------------------------------------------- web rules

    private fun decideWeb(vault: Vault, ctx: RequestContext, requestHost: String): Decision {
        val requestDomain = PublicSuffix.registrableDomain(requestHost)
            ?: return Decision(false, Refusal.INVALID_DOMAIN, emptyList(), "request domain has no registrable domain")

        if (!ctx.browserTrusted && !ctx.domainVerifiedForPackage) {
            return Decision(
                false, Refusal.UNVERIFIED_BROWSER, emptyList(),
                "requesting app is not a trusted browser and is not the domain's verified owner"
            )
        }

        val verifiedBy = when {
            ctx.domainVerifiedForPackage -> "digital-asset-links"
            else -> "trusted-browser"
        }

        val candidates = vault.items.filterIsInstance<LoginItem>()
            .filter { active(it) }
            .mapNotNull { login ->
                var best = UrlMatch.NONE
                for (url in login.urls) {
                    val m = matchUrlToHost(url, requestHost, requestDomain)
                    if (m > best) best = m
                }
                if (best == UrlMatch.NONE) null else Candidate(login, best, verifiedBy)
            }
            .sortedWith(compareByDescending<Candidate> { it.match }.thenByDescending { it.login.lastUsedAt ?: 0L })
            .take(MAX_DATASETS)

        return if (candidates.isEmpty()) {
            Decision(false, Refusal.NO_MATCH, emptyList(), "no saved login matches $requestDomain")
        } else {
            Decision(true, null, candidates, "matched ${candidates.size} login(s) for $requestDomain via $verifiedBy")
        }
    }

    // --------------------------------------------------------------- app rules

    private fun decideApp(vault: Vault, ctx: RequestContext): Decision {
        val pkg = ctx.requestPackage?.trim()?.lowercase()
        if (pkg.isNullOrEmpty()) {
            return Decision(false, Refusal.NO_ORIGIN, emptyList(), "request has neither a package nor a web domain")
        }
        val currentCerts = ctx.requestSigningCertificates.map { it.lowercase().replace(":", "") }.filter { it.isNotBlank() }.toSet()
        if (currentCerts.isEmpty()) {
            // Without the caller's signing identity an app match cannot be
            // verified; an attacker with the same package name would pass.
            return Decision(false, Refusal.NO_ORIGIN, emptyList(), "signing identity of $pkg is unavailable")
        }

        val candidates = vault.items.filterIsInstance<LoginItem>()
            .filter { active(it) }
            .filter { login ->
                login.appBindings.any { binding -> bindingVerifies(binding, pkg, currentCerts) }
            }
            .sortedByDescending { it.lastUsedAt ?: 0L }
            .map { Candidate(it, UrlMatch.EXACT_HOST, "app-signing-binding") }
            .take(MAX_DATASETS)

        return if (candidates.isEmpty()) {
            Decision(false, Refusal.NO_MATCH, emptyList(), "no saved login is bound to $pkg")
        } else {
            Decision(true, null, candidates, "matched ${candidates.size} login(s) bound to $pkg")
        }
    }

    /** True when [binding] names [packageName] and its recorded certs equal the package's current certs. */
    fun bindingVerifies(binding: `in`.evorez.vault.core.model.AppBinding, packageName: String, currentCerts: Set<String>): Boolean {
        if (!binding.packageName.equals(packageName, ignoreCase = true)) return false
        val recorded = binding.certificateSha256.map { it.lowercase().replace(":", "") }.filter { it.isNotBlank() }.toSet()
        if (recorded.isEmpty()) return false // an unverified binding never serves
        return recorded == currentCerts
    }

    // ---------------------------------------------------------- URL matching

    /**
     * Matches a saved URL against the requested host.
     *
     *  - same host → [UrlMatch.EXACT_HOST] (with `www.` treated as the bare host)
     *  - saved URL is the bare registrable domain and the request is one of
     *    its sub-domains → [UrlMatch.BASE_DOMAIN]
     *  - a saved sub-domain is **never** matched to its parent or a sibling,
     *    because a credential scoped to `accounts.example.com` must not be
     *    offered to `example.com` or `other.example.com`.
     */
    fun matchUrlToHost(savedUrl: String, requestHost: String, requestRegistrable: String? = null): UrlMatch {
        val savedHost = PublicSuffix.canonicalHost(savedUrl) ?: return UrlMatch.NONE
        val request = PublicSuffix.canonicalHost(requestHost) ?: return UrlMatch.NONE
        if (PublicSuffix.isIpLiteral(savedHost) || PublicSuffix.isIpLiteral(request)) return UrlMatch.NONE
        val savedBare = savedHost.removePrefix("www.")
        val requestBare = request.removePrefix("www.")
        if (savedBare == requestBare) return UrlMatch.EXACT_HOST
        val savedReg = PublicSuffix.registrableDomain(savedHost) ?: return UrlMatch.NONE
        val requestReg = requestRegistrable ?: PublicSuffix.registrableDomain(request) ?: return UrlMatch.NONE
        if (savedReg != requestReg) return UrlMatch.NONE
        // Only the bare registrable domain may cover its sub-domains.
        if (savedBare == savedReg && requestBare.endsWith("." + requestReg)) return UrlMatch.BASE_DOMAIN
        return UrlMatch.NONE
    }

    /**
     * Backwards-compatible boolean summary of [matchUrlToHost] over all saved
     * URLs. The `requestPackage` and `loginPackage` arguments are ignored for
     * matching: an app match must be an explicit, certificate-pinned
     * [AppBinding], never a bare package-name string.
     */
    fun matchesOrigin(
        loginUrls: List<String>,
        @Suppress("UNUSED_PARAMETER") loginPackage: String?,
        @Suppress("UNUSED_PARAMETER") loginTitle: String,
        requestDomain: String?,
        @Suppress("UNUSED_PARAMETER") requestPackage: String?
    ): Boolean {
        val host = PublicSuffix.canonicalHost(requestDomain) ?: return false
        return loginUrls.any { matchUrlToHost(it, host) != UrlMatch.NONE }
    }

    /** Kept for diagnostics and old call sites: host normalisation. */
    fun normaliseHost(raw: String?): String? = PublicSuffix.canonicalHost(raw)?.removePrefix("www.")

    /** Session-level gate (kept separate so it can be reasoned about alone). */
    fun canServe(
        autofillEnabledByUser: Boolean,
        sessionValid: Boolean,
        hardwareBacked: Boolean,
        requireHardwareBacked: Boolean
    ): Boolean = autofillEnabledByUser && sessionValid && (!requireHardwareBacked || hardwareBacked)

    const val MAX_DATASETS = 8
}
