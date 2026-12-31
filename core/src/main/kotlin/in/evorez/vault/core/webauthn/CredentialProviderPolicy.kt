package `in`.evorez.vault.core.webauthn

import `in`.evorez.vault.core.autofill.PublicSuffix
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.model.Vault

/**
 * Policy for the Android Credential Manager provider (Phase 3B).
 *
 * The Android CredentialProviderService receives WebAuthn requests from
 * relying parties. This object answers the two questions it must ask, in pure
 * Kotlin so they are host-tested independently of the Android plumbing:
 *
 *  - **Get (sign-in):** which passkeys or passwords may be offered for a
 *    relying party, given the request's verified origin.
 *  - **Create (registration):** may a new passkey or password be saved for a
 *    relying party, given the verified origin?
 *
 * Origin trust reuses the same rules as the Autofill policy: the origin must
 * be `https://` and match the relying party (or a sub-domain of its registrable
 * domain). Anything ambiguous or cross-origin is refused.
 */
object CredentialProviderPolicy {

    /** A selectable entry for the account chooser. Never carries a secret. */
    data class Entry(
        val itemId: String,
        val kind: Kind,
        val title: String,
        val subtitle: String,
        /** True when a passkey credential can actually sign (key material present). */
        val usable: Boolean
    )

    enum class Kind { PASSKEY, PASSWORD }

    /** True when [origin] is a verified https origin allowed for [rp]. */
    fun originTrusted(origin: String?, rp: String): Boolean =
        PasskeyOps.originAllowed(origin, rp)

    /** Passkey entries the chooser may show for [rp] and [origin]. */
    fun passkeyEntries(vault: Vault, rp: String, origin: String?): List<Entry> {
        val host = PasskeyOps.canonicalRp(rp) ?: return emptyList()
        if (!originTrusted(origin, host)) return emptyList()
        return PasskeyOps.listForRp(vault, host).items.map { item ->
            Entry(
                itemId = item.id,
                kind = Kind.PASSKEY,
                title = item.passkey?.userName?.ifBlank { item.title } ?: item.title,
                subtitle = item.passkey?.relyingParty ?: host,
                usable = PasskeyOps.canAssert(item)
            )
        }
    }

    /** Password entries the chooser may show for [rp] and [origin]. */
    fun passwordEntries(vault: Vault, rp: String, origin: String?, allowlistIds: Set<String>? = null): List<Entry> {
        val host = PasskeyOps.canonicalRp(rp) ?: return emptyList()
        if (!originTrusted(origin, host)) return emptyList()
        return vault.items.filterIsInstance<LoginItem>()
            .filter { !it.trashed && !it.archived && it.password.isNotEmpty() }
            .filter { login ->
                login.urls.any { url ->
                    val saved = PublicSuffix.canonicalHost(url) ?: return@any false
                    saved == host || saved.endsWith("." + host) ||
                        (PublicSuffix.registrableDomain(saved) == PublicSuffix.registrableDomain(host) &&
                            saved.removePrefix("www.") == PublicSuffix.registrableDomain(host))
                }
            }
            .filter { allowlistIds == null || it.id in allowlistIds }
            .map { login ->
                Entry(
                    itemId = login.id,
                    kind = Kind.PASSWORD,
                    title = login.username.ifEmpty { login.email }.ifEmpty { login.title },
                    subtitle = host,
                    usable = login.password.isNotEmpty()
                )
            }
    }

    /** May the provider create a passkey for [rp] from [origin]? */
    fun canCreatePasskey(rp: String, origin: String?): Boolean {
        val host = PasskeyOps.canonicalRp(rp) ?: return false
        return originTrusted(origin, host)
    }

    /** May the provider create a password credential for [rp] from [origin]? */
    fun canCreatePassword(rp: String, origin: String?): Boolean = canCreatePasskey(rp, origin)

    /** Relying-party id inferred from an origin or an android package name. */
    fun rpFor(origin: String?): String? {
        val o = origin?.trim()?.lowercase() ?: return null
        val withoutScheme = o.substringAfter("://", missingDelimiterValue = o)
        val host = withoutScheme.substringBefore('/').substringBefore(':')
        return PasskeyOps.canonicalRp(host)
    }

    /** Multiple accounts per relying party are supported. */
    fun supportsMultipleAccounts(): Boolean = true

    /** The item that best matches a chosen entry, and its passkey or password. */
    fun passkeyFor(vault: Vault, itemId: String): PasskeyItem? =
        vault.items.firstOrNull { it.id == itemId } as? PasskeyItem

    fun loginFor(vault: Vault, itemId: String): LoginItem? =
        vault.items.firstOrNull { it.id == itemId } as? LoginItem
}
