package `in`.evorez.vault.core.otp

import `in`.evorez.vault.core.auth.Otp
import `in`.evorez.vault.core.json.int
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.str
import `in`.evorez.vault.core.model.AuthenticatorGroup
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.newId
import `in`.evorez.vault.core.model.now

/**
 * Authenticator operations that are pure enough to test on a bare JVM:
 * building an entry from a scanned/typed `otpauth://` URI or a manual secret,
 * computing codes for every supported kind, organising entries into groups,
 * and exporting/importing them with the vault container.
 */
object AuthenticatorOps {

    /** What a successful [entryFromUri] produced, ready to add to the vault. */
    data class Parsed(val item: TotpItem, val label: String, val issuer: String)

    /**
     * Turns an `otpauth://` URI into a [TotpItem]. HOTP and Steam URIs are
     * recognised; anything else throws IllegalArgumentException (the caller
     * shows the parse error to the user).
     */
    fun entryFromUri(uri: String, groupId: String? = null, folderId: String? = null): Parsed {
        val parsed = Otp.parseUri(uri)
        val kind = when (parsed.type) {
            "hotp" -> "hotp"
            "steam" -> "steam"
            else -> "totp"
        }
        val secret = parsed.secret.replace(" ", "").replace("-", "").uppercase()
        require(Otp.isValidSecret(secret)) { "the otpauth URI secret is not valid base32" }
        val item = TotpItem(
            title = parsed.label.ifEmpty { parsed.issuer.ifEmpty { "Account" } },
            issuer = parsed.issuer,
            secret = secret,
            algorithm = parsed.algorithm,
            digits = if (kind == "steam") 5 else parsed.digits,
            period = parsed.period,
            counter = parsed.counter,
            kind = kind,
            groupId = groupId,
            folderId = folderId
        )
        return Parsed(item, parsed.label, parsed.issuer)
    }

    /**
     * Builds an entry from a manually typed secret. Validates the base32 secret
     * rather than accepting garbage that would only fail at code time.
     */
    fun entryFromManual(
        label: String,
        issuer: String,
        secret: String,
        digits: Int,
        period: Int,
        algorithm: `in`.evorez.vault.core.model.TotpAlgorithm,
        kind: String = "totp",
        counter: Long = 0L,
        groupId: String? = null
    ): TotpItem {
        require(label.isNotBlank() || issuer.isNotBlank()) { "an entry needs a label or issuer" }
        val clean = secret.replace(" ", "").replace("-", "").uppercase()
        require(clean.isNotEmpty()) { "secret is required" }
        require(Otp.isValidSecret(clean)) { "secret is not valid base32" }
        require(digits in Otp.MIN_DIGITS..Otp.MAX_DIGITS || kind == "steam") { "digits out of range" }
        require(period > 0) { "period must be positive" }
        return TotpItem(
            title = label.ifBlank { issuer }.trim(),
            issuer = issuer.trim(),
            secret = clean,
            algorithm = algorithm,
            digits = digits,
            period = period,
            counter = counter,
            kind = kind,
            groupId = groupId
        )
    }

    /** The code for an entry at a given time, or null for an unreadable secret. */
    fun codeFor(item: TotpItem, unixSeconds: Long): String? {
        val secret = try {
            Otp.base32Decode(item.secret)
        } catch (t: Throwable) {
            return null
        }
        if (secret.isEmpty()) return null
        return try {
            when (item.kind) {
                "hotp" -> Otp.hotp(secret, item.counter, item.digits, item.algorithm)
                "steam" -> Otp.steam(secret, unixSeconds, item.period)
                else -> Otp.totp(secret, unixSeconds, item.period, item.digits, item.algorithm)
            }
        } catch (t: Throwable) {
            null
        }
    }

    /** Advances an HOTP entry's counter after a code was used. */
    fun advanceCounter(item: TotpItem): TotpItem =
        if (item.kind == "hotp") item.copy(counter = item.counter + 1, modifiedAt = now()) else item

    // --------------------------------------------------------------- groups

    fun addGroup(vault: Vault, name: String, colorIndex: Int = 0): Pair<Vault, AuthenticatorGroup> {
        val group = AuthenticatorGroup(name = name.trim().ifEmpty { "Group" }, colorIndex = colorIndex)
        return vault.copy(authenticatorGroups = vault.authenticatorGroups + group) to group
    }

    fun renameGroup(vault: Vault, groupId: String, name: String): Vault =
        vault.copy(
            authenticatorGroups = vault.authenticatorGroups.map {
                if (it.id == groupId) it.copy(name = name.trim().ifEmpty { it.name }) else it
            }
        )

    fun removeGroup(vault: Vault, groupId: String): Vault = vault.copy(
        authenticatorGroups = vault.authenticatorGroups.filter { it.id != groupId },
        // Entries in a removed group become ungrouped rather than orphaned.
        items = vault.items.map { item ->
            if (item is TotpItem && item.groupId == groupId) item.copy(groupId = null) else item
        }
    )

    fun moveToGroup(vault: Vault, itemId: String, groupId: String?): Vault = vault.copy(
        items = vault.items.map { item ->
            if (item is TotpItem && item.id == itemId) item.copy(groupId = groupId, modifiedAt = now()) else item
        }
    )

    // ------------------------------------------------------------- export

    /**
     * Produces the plaintext for an encrypted authenticator export: a JSON
     * document of entries (labelled "evorez-authenticator") that the caller
     * seals with [VaultCodec] using a passphrase. Secrets are included in
     * plaintext here — encryption happens at the container layer, never in
     * this function.
     */
    fun exportJson(vault: Vault, groupIds: Set<String>? = null): String {
        val entries = vault.totps().filter { !it.trashed && (groupIds == null || it.groupId in groupIds) }
        val groups = vault.authenticatorGroups.filter { groupIds == null || it.id in groupIds }
        val sb = StringBuilder()
        sb.append("{\"format\":\"evorez-authenticator\",\"version\":1,")
        sb.append("\"groups\":[")
        groups.forEachIndexed { i, g ->
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(quote(g.id)).append(",\"name\":").append(quote(g.name))
                .append(",\"colorIndex\":").append(g.colorIndex).append('}')
        }
        sb.append("],\"entries\":[")
        entries.forEachIndexed { i, t ->
            if (i > 0) sb.append(',')
            sb.append("{\"title\":").append(quote(t.title))
                .append(",\"issuer\":").append(quote(t.issuer))
                .append(",\"secret\":").append(quote(t.secret))
                .append(",\"algorithm\":").append(quote(t.algorithm.wire))
                .append(",\"digits\":").append(t.digits)
                .append(",\"period\":").append(t.period)
                .append(",\"kind\":").append(quote(t.kind))
                .append(",\"counter\":").append(t.counter)
                .append(",\"groupId\":").append(if (t.groupId == null) "null" else quote(t.groupId))
                .append(",\"notes\":").append(quote(t.notes))
                .append('}')
        }
        sb.append("],\"exportedAt\":").append(now()).append('}')
        return sb.toString()
    }

    /** Result of importing an authenticator document. */
    data class ImportResult(val vault: Vault, val added: Int, val skipped: Int, val groupsAdded: Int)

    /**
     * Adds entries from an exported document to [vault], creating any groups
     * it names. A duplicate is an entry with the same issuer+label+secret.
     */
    fun importJson(vault: Vault, json: String): ImportResult {
        val doc = `in`.evorez.vault.core.json.Json.parseObject(json)
        require(doc.str("format") == "evorez-authenticator") { "not an authenticator export" }
        val groupList = (doc.list("groups") ?: emptyList<Any?>())
        val entries = (doc.list("entries") ?: emptyList<Any?>())

        var updated = vault
        val groupMap = HashMap<String, String>()
        var groupsAdded = 0
        for (g0 in groupList) {
            val g = g0 as? Map<String, Any?> ?: continue
            val name = g.str("name") ?: continue
            val existing = updated.authenticatorGroups.firstOrNull { it.name.equals(name, ignoreCase = true) }
            if (existing != null) {
                groupMap[g.str("id") ?: ""] = existing.id
            } else {
                val (next, created) = addGroup(updated, name, (g.int("colorIndex") ?: 0L).toInt())
                updated = next
                groupMap[g.str("id") ?: ""] = created.id
                groupsAdded++
            }
        }

        val existingKeys = updated.totps()
            .map { Triple(it.issuer.lowercase(), it.title.lowercase(), it.secret.uppercase()) }
            .toMutableSet()
        var added = 0
        var skipped = 0
        val newItems = ArrayList<`in`.evorez.vault.core.model.VaultItem>()
        for (e0 in entries) {
            val e = e0 as? Map<String, Any?> ?: continue
            val secret = (e.str("secret") ?: "").replace(" ", "").uppercase()
            if (secret.isEmpty() || !Otp.isValidSecret(secret)) {
                skipped++
                continue
            }
            val issuer = e.str("issuer") ?: ""
            val title = e.str("title") ?: issuer
            val key = Triple(issuer.lowercase(), title.lowercase(), secret)
            if (key in existingKeys) {
                skipped++
                continue
            }
            existingKeys += key
            val digits = (e.int("digits") ?: 6L).toInt().coerceIn(6, 10)
            val period = (e.int("period") ?: 30L).toInt().coerceIn(1, 600)
            newItems += TotpItem(
                title = title.ifEmpty { issuer.ifEmpty { "Account" } },
                issuer = issuer,
                secret = secret,
                algorithm = `in`.evorez.vault.core.model.TotpAlgorithm.fromWire(e.str("algorithm") ?: "SHA1"),
                digits = digits,
                period = period,
                kind = e.str("kind") ?: "totp",
                counter = e.int("counter") ?: 0L,
                groupId = groupMap[e.str("groupId") ?: ""],
                notes = e.str("notes") ?: ""
            )
            added++
        }
        if (newItems.isNotEmpty()) updated = updated.copy(items = updated.items + newItems)
        return ImportResult(updated, added, skipped, groupsAdded)
    }

    private fun quote(s: String): String = `in`.evorez.vault.core.json.Json.write(s)

    /** A unique display name for a copied/duplicated entry. */
    fun uniqueTitle(vault: Vault, base: String): String {
        val taken = vault.totps().map { it.title }.toSet()
        if (base !in taken) return base
        var i = 2
        while ("$base ($i)" in taken) i++
        return "$base ($i)"
    }

    /** The canonical otpauth URI for an entry (used when re-sharing as QR). */
    fun uriFor(item: TotpItem): String = Otp.buildUri(
        type = item.kind.ifEmpty { "totp" },
        label = item.title,
        issuer = item.issuer,
        secret = item.secret,
        algorithm = item.algorithm,
        digits = item.digits,
        period = item.period,
        counter = item.counter
    )
}
