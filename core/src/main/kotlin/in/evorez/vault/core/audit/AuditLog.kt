package `in`.evorez.vault.core.audit

import `in`.evorez.vault.core.json.Json
import `in`.evorez.vault.core.json.int
import `in`.evorez.vault.core.json.list
import `in`.evorez.vault.core.json.str

/**
 * Local, encrypted-at-rest activity log.
 *
 * Design constraints that matter for privacy:
 *  - Events carry a *category and a non-sensitive subject label*, never a
 *    password, secret, note body or master credential.
 *  - The log lives inside the same encrypted container as the vault; there is
 *    no separate plaintext file and nothing is ever sent anywhere.
 *  - Entries are capped; the oldest are dropped first.
 */
object AuditLog {

    enum class Event(val code: String, val title: String) {
        VAULT_CREATED("vault_created", "Vault created"),
        VAULT_OPENED("vault_opened", "Vault unlocked"),
        VAULT_OPEN_FAILED("vault_open_failed", "Unlock failed"),
        VAULT_LOCKED("vault_locked", "Vault locked"),
        VAULT_AUTO_LOCKED("vault_auto_locked", "Locked after inactivity"),
        ITEM_CREATED("item_created", "Item created"),
        ITEM_UPDATED("item_updated", "Item updated"),
        ITEM_DELETED("item_deleted", "Item deleted"),
        ITEM_RESTORED("item_restored", "Item restored"),
        BACKUP_EXPORTED("backup_exported", "Encrypted backup exported"),
        BACKUP_VERIFIED("backup_verified", "Backup verified"),
        BACKUP_FAILED("backup_failed", "Backup verification failed"),
        IMPORT_APPLIED("import_applied", "Import applied"),
        RESTORE_APPLIED("restore_applied", "Restore applied"),
        PASSWORD_COPIED("password_copied", "Secret copied to clipboard"),
        AUTOFILL_SERVED("autofill_served", "Credential offered to autofill"),
        OTP_COPIED("otp_copied", "One-time code copied")
    }

    data class Entry(
        val timestamp: Long,
        val event: Event,
        val subject: String,
        val detail: String = ""
    )

    const val MAX_ENTRIES = 500

    fun record(entries: List<Entry>, event: Event, subject: String, at: Long = System.currentTimeMillis(), detail: String = ""): List<Entry> {
        // The subject is a display label only; strip anything that looks like a
        // secret so the log can never become a leak surface.
        val safeSubject = scrub(subject).take(120)
        val next = entries + Entry(at, event, safeSubject, scrub(detail).take(200))
        return if (next.size > MAX_ENTRIES) next.takeLast(MAX_ENTRIES) else next
    }

    private val SECRETISH = Regex("""(?i)(password|passwd|secret|token|passphrase)\s*[:=]\s*\S+""")

    /** Removes `key=value` fragments that could carry a credential. */
    fun scrub(text: String): String = SECRETISH.replace(text, "$1=[redacted]")

    fun toJson(entries: List<Entry>): String = Json.write(
        entries.map {
            linkedMapOf(
                "t" to it.timestamp,
                "e" to it.event.code,
                "s" to it.subject,
                "d" to it.detail
            )
        }
    )

    fun fromJson(text: String): List<Entry> {
        val arr = runCatching { `in`.evorez.vault.core.json.Json.parse(text) as? List<Any?> }.getOrNull() ?: return emptyList()
        val out = ArrayList<Entry>()
        for (raw in arr) {
            val o = raw as? Map<String, Any?> ?: continue
            val code = o.str("e") ?: continue
            val event = Event.entries.firstOrNull { it.code == code } ?: continue
            out += Entry(
                timestamp = o.int("t") ?: 0L,
                event = event,
                subject = o.str("s") ?: "",
                detail = o.str("d") ?: ""
            )
        }
        return out
    }

    fun encode(entries: List<Entry>): ByteArray = toJson(entries).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): List<Entry> =
        if (bytes.isEmpty()) emptyList() else fromJson(String(bytes, Charsets.UTF_8))

    /** Newest first, for display. */
    fun recent(entries: List<Entry>, limit: Int = 50): List<Entry> =
        entries.sortedByDescending { it.timestamp }.take(limit)
}
