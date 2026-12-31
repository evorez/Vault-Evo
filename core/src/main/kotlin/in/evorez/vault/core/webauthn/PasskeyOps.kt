package `in`.evorez.vault.core.webauthn

import `in`.evorez.vault.core.autofill.PublicSuffix
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.model.PasskeyRef
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import `in`.evorez.vault.core.model.now
import `in`.evorez.vault.core.util.Bytes

/**
 * Passkey vault operations (Phase 3B).
 *
 * This is the pure logic behind the Android CredentialProviderService: it
 * decides which passkeys a relying party may be offered, creates a new passkey
 * for a verified origin (registration), and produces an assertion for an
 * existing passkey (authentication). The Android service adds the WebAuthn
 * protocol framing (clientDataJSON, PendingIntent, account selector); the
 * trust and key rules live here so they are host-tested.
 *
 * Security rules, mirroring the Autofill policy:
 *  - A relying party must be a canonical, non-IP web origin. A bare public
 *    suffix (`co.uk`), an IP literal or an empty value is refused.
 *  - Passkeys are matched to a relying party by the registrable domain: a
 *    passkey for `example.com` answers `example.com` and `www.example.com`,
 *    never a sibling or a parent it does not own (matching WebAuthn's RP ID
 *    rules is the platform's job; we never broaden a match here).
 *  - The private key is only ever read from a decrypted, in-memory vault.
 */
object PasskeyOps {

    /** Why a passkey request was refused. */
    enum class Refusal { INVALID_RP, NO_MATCH, UNSAFE_ORIGIN }

    data class Decision(val serve: Boolean, val refusal: Refusal?, val items: List<PasskeyItem>)

    /** Canonical relying party id (lower-case host) or null when invalid. */
    fun canonicalRp(rp: String?): String? {
        val host = PublicSuffix.canonicalHost(rp) ?: return null
        if (host.isBlank() || PublicSuffix.isIpLiteral(host)) return null
        if (PublicSuffix.registrableDomain(host) == null) return null
        return host
    }

    /** True when a passkey registered for [storedRp] may answer [requestRp]. */
    fun rpMatches(storedRp: String, requestRp: String): Boolean {
        val s = canonicalRp(storedRp) ?: return false
        val r = canonicalRp(requestRp) ?: return false
        if (s == r) return true
        val sReg = PublicSuffix.registrableDomain(s) ?: return false
        val rReg = PublicSuffix.registrableDomain(r) ?: return false
        // The stored passkey must be for the registrable domain, and the
        // request may be any host under it; a sub-domain-scoped passkey never
        // widens to the parent.
        return s == sReg && sReg == rReg
    }

    /** Passkeys that may be offered for [rp], newest first. */
    fun listForRp(vault: Vault, rp: String): Decision {
        val host = canonicalRp(rp) ?: return Decision(false, Refusal.INVALID_RP, emptyList())
        val items = vault.items.filterIsInstance<PasskeyItem>()
            .filter { !it.trashed && !it.archived }
            .filter { it.passkey != null && rpMatches(it.passkey!!.relyingParty, host) }
            .sortedByDescending { it.passkey?.createdAt ?: 0L }
        return if (items.isEmpty()) Decision(false, Refusal.NO_MATCH, emptyList())
        else Decision(true, null, items)
    }

    /** Every passkey in the vault (for the management screen). */
    fun all(vault: Vault): List<PasskeyItem> =
        vault.items.filterIsInstance<PasskeyItem>().filter { !it.trashed }

    /**
     * Registers a new passkey for [rp]. Returns the updated vault and the new
     * item. Refuses an invalid relying party or a non-https origin.
     */
    data class Registered(val vault: Vault, val item: PasskeyItem, val userVerified: Boolean = true)

    fun register(
        vault: Vault,
        rp: String,
        origin: String?,
        userName: String,
        userDisplayName: String,
        at: Long = now(),
        userVerified: Boolean = true
    ): Registered? {
        val host = canonicalRp(rp) ?: return null
        if (!originAllowed(origin, host)) return null
        val cred = PasskeyCrypto.generateCredential()
        val credentialId = Bytes.base64Encode(cred.credentialId)
        val ref = PasskeyRef(
            relyingParty = host,
            credentialId = credentialId,
            userHandle = Bytes.base64Encode(cred.userHandle),
            provider = "evorez",
            createdAt = at,
            privateKeyPkcs8 = Bytes.base64Encode(cred.privateKeyPkcs8),
            publicKeyCose = Bytes.base64Encode(cred.publicKeyCose),
            userId = Bytes.base64Encode(cred.userHandle),
            userName = userName,
            userDisplayName = userDisplayName.ifBlank { userName },
            signCount = 0
        )
        val title = buildString {
            append(host)
            if (userName.isNotBlank()) append(" — ").append(userName)
        }
        val item = PasskeyItem(
            title = title,
            passkey = ref,
            createdAt = at,
            modifiedAt = at
        )
        return Registered(vault.copy(items = vault.items + item, modifiedAt = at), item, userVerified)
    }

    /**
     * The origin carried in clientDataJSON must be an https origin for the
     * relying party's host (or one of its sub-domains). A non-https origin or a
     * different host is refused.
     */
    fun originAllowed(origin: String?, rpHost: String): Boolean {
        val o = origin?.trim()?.lowercase() ?: return false
        if (!o.startsWith("https://")) return false
        val host = o.removePrefix("https://").substringBefore('/').substringBefore(':')
        if (host.isEmpty() || PublicSuffix.isIpLiteral(host)) return false
        val r = canonicalRp(rpHost) ?: return false
        if (host == r) return true
        val rReg = PublicSuffix.registrableDomain(r) ?: return false
        val hReg = PublicSuffix.registrableDomain(host) ?: return false
        return r == rReg && rReg == hReg
    }

    /** A signed assertion for a passkey. */
    data class Assertion(
        val credentialId: String,
        val authenticatorData: ByteArray,
        val signature: ByteArray,
        val userHandle: String?,
        val signCount: Int
    )

    /**
     * Produces an assertion for [item] given the challenge in [clientDataJson]
     * and the requesting [rp]. Increments the stored signature counter.
     */
    data class Asserted(val vault: Vault, val assertion: Assertion)

    fun assert(
        vault: Vault,
        itemId: String,
        rp: String,
        clientDataJson: ByteArray,
        at: Long = now(),
        userVerified: Boolean = true
    ): Asserted? {
        val host = canonicalRp(rp) ?: return null
        val item = vault.items.firstOrNull { it.id == itemId } as? PasskeyItem ?: return null
        val ref = item.passkey ?: return null
        if (!rpMatches(ref.relyingParty, host)) return null
        if (ref.privateKeyPkcs8 == null || ref.publicKeyCose == null) return null
        val pkcs8 = Bytes.base64Decode(ref.privateKeyPkcs8)
        val nextCount = ref.signCount + 1
        val authData = PasskeyCrypto.authenticatorDataForAssertion(
            ref.relyingParty, nextCount, userPresent = true, userVerified = userVerified
        )
        val signature = PasskeyCrypto.signAssertion(pkcs8, authData, clientDataJson)
        val updatedRef = ref.copy(signCount = nextCount)
        val updatedItem = item.copy(passkey = updatedRef, lastUsedAt = at, modifiedAt = at)
        val updatedVault = vault.copy(
            items = vault.items.map { if (it.id == itemId) updatedItem else it },
            modifiedAt = at
        )
        return Asserted(
            updatedVault,
            Assertion(
                credentialId = ref.credentialId,
                authenticatorData = authData,
                signature = signature,
                userHandle = ref.userHandle,
                signCount = nextCount
            )
        )
    }

    /** Deletes a passkey by credential id (credential deletion). */
    fun deleteByCredentialId(vault: Vault, credentialId: String): Vault {
        val victims = vault.items.filterIsInstance<PasskeyItem>()
            .filter { it.passkey?.credentialId == credentialId }
            .map { it.id }
            .toSet()
        if (victims.isEmpty()) return vault
        return vault.copy(
            items = vault.items.filterNot { it.id in victims },
            modifiedAt = now()
        )
    }

    /** Deletes a passkey by item id. */
    fun delete(vault: Vault, itemId: String): Vault {
        val item = vault.items.firstOrNull { it.id == itemId } as? PasskeyItem ?: return vault
        return vault.copy(items = vault.items.filterNot { it.id == itemId }, modifiedAt = now())
    }

    /** Find the passkey item for a credential id, or null. */
    fun findByCredentialId(vault: Vault, credentialId: String): PasskeyItem? =
        vault.items.filterIsInstance<PasskeyItem>().firstOrNull { it.passkey?.credentialId == credentialId }

    /** Distinct relying parties with at least one passkey, for the UI. */
    fun relyingParties(vault: Vault): List<String> =
        all(vault).mapNotNull { it.passkey?.relyingParty }.distinct().sorted()

    /** True when the item is a passkey we can actually sign with (has a key). */
    fun canAssert(item: VaultItem): Boolean {
        val p = (item as? PasskeyItem)?.passkey ?: return false
        return p.privateKeyPkcs8 != null && p.publicKeyCose != null
    }

    /**
     * True when a second account at the same relying party is permitted
     * (multiple accounts per website are supported by design — every passkey
     * is its own item with its own user handle).
     */
    fun supportsMultipleAccounts(): Boolean = true

    /** What a credential-provider query should offer: create-entry allowed? */
    fun canRegisterFor(vault: Vault, rp: String, origin: String?): Boolean {
        val host = canonicalRp(rp) ?: return false
        return originAllowed(origin, host)
    }

    /** Item type sanity check used by the UI and provider. */
    fun isPasskey(item: VaultItem): Boolean = item is PasskeyItem && item.type == ItemType.PASSKEY
}
