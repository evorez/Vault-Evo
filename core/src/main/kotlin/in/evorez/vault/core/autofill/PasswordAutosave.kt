package `in`.evorez.vault.core.autofill

import `in`.evorez.vault.core.audit.PasswordHealth
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.PasswordRecord
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.VaultItem
import `in`.evorez.vault.core.model.newId
import `in`.evorez.vault.core.model.now

/**
 * Password autosave engine (Phase 3C).
 *
 * Turns a "the user typed a password into a login form" observation into a
 * *proposal* the UI can confirm. Nothing here writes to the vault by itself:
 * the caller must obtain explicit user confirmation and then call [apply].  All
 * history entries live inside the encrypted `LoginItem.passwordHistory` list,
 * so past passwords are protected by the same vault key as everything else.
 *
 * There is no network access anywhere in this file.
 */
object PasswordAutosave {

    /** The password observed in a credential form, with enough context to file it. */
    data class Observation(
        val password: String,
        val username: String = "",
        val url: String? = null,
        val packageName: String? = null,
        val titleHint: String = "",
        val observedAt: Long = now(),
        val vaultId: String? = null
    )

    /** Why a proposal is being made, so the confirmation copy can be specific. */
    enum class Action { CREATE, UPDATE }

    /** A stored credential that matches the observation. */
    data class Match(val item: LoginItem, val samePassword: Boolean)

    /** A selectable destination vault (only vaults the user owns are offered). */
    data class Destination(val vaultId: String, val name: String, val selected: Boolean)

    /**
     * A proposal awaiting explicit user confirmation. [record] already contains
     * the updated item list for the destination vault and history; [apply]
     * simply returns that vault, so a confirmation can never be forged by
     * editing the proposal.
     */
    data class Proposal(
        val action: Action,
        val observation: Observation,
        val existing: LoginItem?,
        val updated: LoginItem,
        val historyEntryAdded: Boolean,
        val duplicates: List<LoginItem>,
        val reusedPasswordElsewhere: List<LoginItem>,
        val destination: Destination,
        val destinationOptions: List<Destination>,
        val title: String,
        val message: String,
        internal val vaultAfterConfirm: Vault
    ) {
        /** True when the user has not typed any password — never propose an empty save. */
        val isValidUpdate: Boolean get() = existing != null && existing.password == updated.password
    }

    /**
     * Finds an existing login that corresponds to the observation: same
     * package binding, or a URL whose host matches one of the item's URLs, or
     * the same non-blank username at the same destination.
     */
    fun findMatch(vault: Vault, obs: Observation): Match? {
        val host = hostOf(obs.url)
        val candidates = vault.items.filterIsInstance<LoginItem>().filter { l ->
            val pkgMatch = !obs.packageName.isNullOrBlank() &&
                l.packageName != null && l.packageName == obs.packageName
            val hostMatch = host != null && l.urls.any { hostOf(it) == host }
            pkgMatch || hostMatch
        }
        if (candidates.isEmpty()) return null
        val user = obs.username.trim().lowercase()
        // Prefer the exact username at the same site, then any username match,
        // then the same site alone.
        val best = candidates.firstOrNull {
            user.isNotEmpty() && (it.username.trim().lowercase() == user || it.email.trim().lowercase() == user)
        } ?: candidates.firstOrNull() ?: return null
        return Match(best, samePassword = best.password == obs.password)
    }

    /** All other logins in every vault that share the observed password (reuse). */
    fun reusedElsewhere(vaults: List<Vault>, obs: Observation, excludeId: String?): List<LoginItem> {
        if (obs.password.isEmpty()) return emptyList()
        return vaults.flatMap { v -> v.items.filterIsInstance<LoginItem>() }
            .filter { it.id != excludeId && it.password == obs.password }
    }

    /** The password equals one the matched entry already retired (history reuse). */
    fun isHistoryReuse(item: LoginItem?, password: String): Boolean =
        item != null && password.isNotEmpty() && item.passwordHistory.any { it.password == password }

    /**
     * Builds a proposal for explicit confirmation. Returns null for an empty
     * password, or when an existing entry already holds the very same password
     * (there is nothing to change).
     */
    fun propose(
        vaults: List<Vault>,
        obs: Observation,
        preferredVaultId: String? = null
    ): Proposal? {
        if (obs.password.isEmpty()) return null
        val match = findMatch(vaults.firstOrNull { it.id == obs.vaultId } ?: vaults.firstOrNull() ?: return null, obs)
            ?: findMatchAcross(vaults, obs)

        val destId = preferredVaultId
            ?: match?.let { m -> vaults.firstOrNull { v -> v.items.any { it.id == m.item.id } }?.id }
            ?: obs.vaultId
            ?: vaults.firstOrNull()?.id
            ?: return null
        val destVault = vaults.firstOrNull { it.id == destId } ?: vaults.firstOrNull() ?: return null

        val options = vaults.map { Destination(it.id, it.name.ifBlank { "Vault" }, it.id == destVault.id) }

        if (match != null && match.samePassword) return null // nothing to save

        val existing = match?.item
        val username = obs.username.trim().ifEmpty { existing?.username ?: "" }
        val title = existing?.title?.ifBlank { null }
            ?: obs.titleHint.ifBlank { hostOf(obs.url) ?: username.ifBlank { "New login" } }

        val previousHistory = existing?.passwordHistory ?: emptyList()
        val historyEntryAdded = existing != null &&
            existing.password.isNotEmpty() && existing.password != obs.password
        val history = if (historyEntryAdded) {
            PasswordHealth.withHistory(previousHistory, existing!!.password, obs.observedAt)
        } else previousHistory

        val updated = (existing ?: LoginItem(id = newId(), createdAt = obs.observedAt))
            .copy(
                title = title,
                username = username,
                password = obs.password,
                urls = mergeUrls(existing?.urls ?: emptyList(), obs.url),
                packageName = existing?.packageName ?: obs.packageName,
                passwordHistory = history,
                modifiedAt = obs.observedAt,
                revision = (existing?.revision ?: 0L) + 1
            )

        val duplicates = vaults.flatMap { it.items.filterIsInstance<LoginItem>() }
            .filter { it.id != existing?.id && it.password == obs.password }
        val reuse = reusedElsewhere(vaults, obs, existing?.id)
        val updatedVault = upsert(destVault, updated)
        val action = if (existing != null) Action.UPDATE else Action.CREATE
        val message = buildMessage(action, title, updated.username, historyEntryAdded = historyEntryAdded,
            duplicatesFound = duplicates.isNotEmpty(), destName = destVault.name)

        return Proposal(
            action = action,
            observation = obs,
            existing = existing,
            updated = updated,
            historyEntryAdded = historyEntryAdded,
            duplicates = duplicates,
            reusedPasswordElsewhere = reuse,
            destination = Destination(destVault.id, destVault.name.ifBlank { "Vault" }, true),
            destinationOptions = options,
            title = title,
            message = message,
            vaultAfterConfirm = updatedVault
        )
    }

    /**
     * Applies a previously built proposal to the destination vault. This is the
     * only mutation path and must be called only after the user confirms.
     */
    fun apply(proposal: Proposal): Vault = proposal.vaultAfterConfirm

    /** Moves a proposal to a different destination vault before confirmation. */
    fun moveTo(proposal: Proposal, vaults: List<Vault>, destinationVaultId: String): Proposal? {
        val dest = vaults.firstOrNull { it.id == destinationVaultId } ?: return null
        val newVault = upsert(dest, proposal.updated)
        val options = vaults.map { Destination(it.id, it.name.ifBlank { "Vault" }, it.id == dest.id) }
        return proposal.copy(
            destination = Destination(dest.id, dest.name.ifBlank { "Vault" }, true),
            destinationOptions = options,
            vaultAfterConfirm = newVault
        )
    }

    // --------------------------------------------------------------- helpers

    private fun findMatchAcross(vaults: List<Vault>, obs: Observation): Match? {
        // Prefer the observing vault, then search every vault for a site match.
        for (v in vaults) findMatch(v, obs)?.let { return it }
        return null
    }

    private fun upsert(vault: Vault, item: LoginItem): Vault {
        val idx = vault.items.indexOfFirst { it.id == item.id }
        val items: List<VaultItem> = if (idx >= 0) {
            vault.items.toMutableList().also { it[idx] = item }
        } else {
            vault.items + item
        }
        return vault.copy(items = items, modifiedAt = now())
    }

    private fun mergeUrls(existing: List<String>, observed: String?): List<String> {
        val clean = observed?.trim()?.takeIf { it.isNotEmpty() } ?: return existing
        if (existing.any { it.trim().equals(clean, ignoreCase = true) }) return existing
        return existing + clean
    }

    /** Lower-case host of an http(s) URL, or null when it is not a web URL. */
    fun hostOf(raw: String?): String? {
        val s = raw?.trim().orEmpty().lowercase()
        if (s.isEmpty()) return null
        val noScheme = s.substringAfter("://", missingDelimiterValue = "")
        if (noScheme.isEmpty()) return null
        val authority = noScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        val host = authority.substringAfterLast('@').substringBefore(':')
        return host.ifEmpty { null }
    }

    private fun buildMessage(
        action: Action,
        title: String,
        username: String,
        historyEntryAdded: Boolean,
        duplicatesFound: Boolean,
        destName: String
    ): String {
        val who = if (username.isBlank()) title else "$title ($username)"
        val head = when (action) {
            Action.CREATE -> "Save a new login for $who to \"$destName\"?"
            Action.UPDATE -> "Update the saved password for $who?"
        }
        val bits = mutableListOf<String>()
        if (historyEntryAdded) bits += "the previous password will be kept in encrypted history"
        if (duplicatesFound) bits += "this password is already used by another entry"
        return if (bits.isEmpty()) head else "$head ${bits.joinToString("; ") { it.replaceFirstChar { c -> c.uppercase() } }}."
    }
}
