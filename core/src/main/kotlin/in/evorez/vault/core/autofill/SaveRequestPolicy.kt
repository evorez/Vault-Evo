package `in`.evorez.vault.core.autofill

import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * Trust gate for save requests (Phase 3C).
 *
 * The AutofillService's `onSaveRequest` is only allowed to queue a credential
 * for the *user to confirm* — never to write it straight into the vault. This
 * policy reuses the exact same origin-trust rules as [AutofillPolicy]: a save
 * is accepted only from a trusted browser (or the domain's verified owner) for
 * a single canonical web domain, or from a native app whose package and signing
 * certificates match an existing [in`.evorez.vault.core.model.AppBinding]. That
 * keeps the "never weaken browser trust" rule intact for the save path too.
 */
object SaveRequestPolicy {

    /** A save observation that passed the origin-trust gate, ready to be queued. */
    data class Accepted(
        val password: String,
        val username: String,
        val url: String?,
        val packageName: String?,
        val titleHint: String
    )

    /**
     * Returns an [Accepted] observation when the save may be proposed to the
     * user, or null when it must be refused. No vault mutation happens here.
     */
    fun evaluate(vault: Vault, ctx: RequestContext, password: String, username: String): Accepted? {
        if (!ctx.enabled || !ctx.sessionValid) return null
        if (password.isEmpty()) return null
        if (ctx.requireHardwareBacked && !ctx.hardwareBacked) return null

        val domains = ctx.webDomains.mapNotNull { PublicSuffix.canonicalHost(it) }
            .filter { it.isNotBlank() }.toSet()
        if (domains.size > 1) return null // ambiguous origin

        if (domains.isNotEmpty()) {
            val host = domains.first()
            // Same trust rule as fill: trusted browser OR OS domain verification.
            if (!ctx.browserTrusted && !ctx.domainVerifiedForPackage) return null
            if (PublicSuffix.registrableDomain(host) == null) return null // IP / bare suffix
            if (PublicSuffix.isIpLiteral(host)) return null
            return Accepted(
                password = password,
                username = username,
                url = "https://$host",
                packageName = null,
                titleHint = PublicSuffix.registrableDomain(host) ?: host
            )
        }

        // Native app save: the caller must already be a pinned, verified binding
        // so a random app can never prompt the user to file a credential for it.
        val pkg = ctx.requestPackage?.trim()?.lowercase()
        if (pkg.isNullOrEmpty()) return null
        val currentCerts = ctx.requestSigningCertificates
            .map { it.lowercase().replace(":", "") }.filter { it.isNotBlank() }.toSet()
        if (currentCerts.isEmpty()) return null
        val bound = vault.items.filterIsInstance<LoginItem>().any { login ->
            login.appBindings.any { AutofillPolicy.bindingVerifies(it, pkg, currentCerts) }
        }
        if (!bound) return null
        return Accepted(
            password = password,
            username = username,
            url = null,
            packageName = pkg,
            titleHint = pkg
        )
    }
}
