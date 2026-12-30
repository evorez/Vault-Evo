package `in`.evorez.vault.core.audit

import `in`.evorez.vault.core.gen.PasswordGenerator
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.PasswordRecord
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.now

/**
 * Offline password hygiene analysis.
 *
 * Everything here runs locally on decrypted data and never phones home.  There
 * is no network call anywhere in this file — the optional breach check is an
 * explicit, separate, user-initiated feature and is not part of the default
 * health report.
 */
object PasswordHealth {

    enum class Severity { OK, LOW, MEDIUM, HIGH }

    data class Issue(
        val severity: Severity,
        val kind: Kind,
        val itemId: String,
        val title: String,
        val message: String
    )

    enum class Kind {
        WEAK_PASSWORD,
        REUSED_PASSWORD,
        EMPTY_PASSWORD,
        EXPIRED,
        EXPIRING_SOON,
        OLD_PASSWORD,
        NO_TWO_FACTOR,
        PASSWORD_HISTORY_REUSE
    }

    data class Report(
        val totalLogins: Int,
        val strong: Int,
        val weak: Int,
        val reused: Int,
        val empty: Int,
        val expired: Int,
        val expiringSoon: Int,
        val missingTwoFactor: Int,
        val score: Int,
        val issues: List<Issue>
    ) {
        val severity: Severity
            get() = when {
                score >= 85 -> Severity.OK
                score >= 65 -> Severity.LOW
                score >= 40 -> Severity.MEDIUM
                else -> Severity.HIGH
            }
    }

    const val WEAK_BITS = 45.0
    const val EXPIRY_SOON_MS = 14L * 24 * 3600 * 1000
    const val OLD_PASSWORD_MS = 365L * 24 * 3600 * 1000

    /**
     * @param breachedIds ids the user has explicitly confirmed as breached via
     *        the optional k-anonymity check.  Pass an empty set to stay fully
     *        offline (the default).
     */
    fun analyse(
        vault: Vault,
        nowMillis: Long = now(),
        breachedIds: Set<String> = emptySet()
    ): Report {
        val logins = vault.logins().filter { !it.trashed }
        val issues = ArrayList<Issue>()

        var strong = 0
        var weak = 0
        var reused = 0
        var empty = 0
        var expired = 0
        var expiringSoon = 0
        var missingTwoFactor = 0

        val byPassword = HashMap<String, MutableList<LoginItem>>()
        for (login in logins) {
            val password = login.password
            if (password.isEmpty()) {
                empty++
                issues += Issue(Severity.HIGH, Kind.EMPTY_PASSWORD, login.id, login.title, "This login has no stored password")
            } else {
                byPassword.getOrPut(password) { ArrayList() } += login
                val bits = PasswordGenerator.estimateEntropy(password)
                if (bits < WEAK_BITS) {
                    weak++
                    issues += Issue(
                        Severity.HIGH, Kind.WEAK_PASSWORD, login.id, login.title,
                        "Password entropy is about ${bits.toInt()} bits (${PasswordGenerator.strengthLabel(bits)})"
                    )
                } else {
                    strong++
                }
            }

            if (login.expiresAt != null) {
                when {
                    login.expiresAt <= nowMillis -> {
                        expired++
                        issues += Issue(Severity.HIGH, Kind.EXPIRED, login.id, login.title, "This entry expired on ${formatDate(login.expiresAt)}")
                    }
                    login.expiresAt - nowMillis <= EXPIRY_SOON_MS -> {
                        expiringSoon++
                        issues += Issue(Severity.MEDIUM, Kind.EXPIRING_SOON, login.id, login.title, "Expires on ${formatDate(login.expiresAt)}")
                    }
                }
            }

            if (login.totpSecret.isNullOrBlank() && !login.packageName.isNullOrBlank() || false) {
                // placeholder branch retained for clarity: two-factor presence
                // is reported below from the authenticator link, not guessed.
            }
            val hasTwoFactor = !login.totpSecret.isNullOrBlank() || login.relatedIds.isNotEmpty()
            if (!hasTwoFactor) missingTwoFactor++

            val changed = login.passwordHistory.maxOfOrNull { it.changedAt } ?: login.createdAt
            if (!password.isEmpty() && nowMillis - changed > OLD_PASSWORD_MS) {
                issues += Issue(Severity.LOW, Kind.OLD_PASSWORD, login.id, login.title, "Password has not changed in over a year")
            }

            if (login.passwordHistory.any { it.password == password } && login.passwordHistory.isNotEmpty()) {
                issues += Issue(
                    Severity.MEDIUM, Kind.PASSWORD_HISTORY_REUSE, login.id, login.title,
                    "Current password was already used before"
                )
            }

            if (login.id in breachedIds) {
                issues += Issue(Severity.HIGH, Kind.WEAK_PASSWORD, login.id, login.title, "This password appears in a known breach corpus")
            }
        }

        for ((password, group) in byPassword) {
            if (group.size > 1) {
                reused += group.size
                // One group-level issue per entry so the UI can highlight each.
                for (login in group) {
                    issues += Issue(
                        Severity.HIGH, Kind.REUSED_PASSWORD, login.id, login.title,
                        "The same password is used by ${group.size} entries"
                    )
                }
            }
            if (password.isEmpty()) continue
        }

        val score = computeScore(logins.size, strong, weak, reused, empty, expired, breachedIds.size)
        return Report(
            totalLogins = logins.size,
            strong = strong,
            weak = weak,
            reused = reused,
            empty = empty,
            expired = expired,
            expiringSoon = expiringSoon,
            missingTwoFactor = missingTwoFactor,
            score = score,
            issues = issues.sortedWith(compareBy({ -it.severity.ordinal }, { it.title.lowercase() }))
        )
    }

    private fun computeScore(
        total: Int,
        strong: Int,
        weak: Int,
        reused: Int,
        empty: Int,
        expired: Int,
        breached: Int
    ): Int {
        if (total == 0) return 100
        var score = 100.0
        score -= (weak.toDouble() / total) * 45.0
        score -= (reused.toDouble() / total) * 25.0
        score -= (empty.toDouble() / total) * 30.0
        score -= (expired.toDouble() / total) * 10.0
        score -= (breached.toDouble() / total) * 20.0
        return score.coerceIn(0.0, 100.0).toInt()
    }

    /** Duplicate detection across the whole vault, for bulk cleanup. */
    fun duplicateGroups(vault: Vault): List<List<LoginItem>> {
        val groups = HashMap<String, MutableList<LoginItem>>()
        for (login in vault.logins().filter { !it.trashed && it.password.isNotEmpty() }) {
            groups.getOrPut(login.password) { ArrayList() } += login
        }
        return groups.values.filter { it.size > 1 }
    }

    /** Adds a history record when a password changes, keeping the last 10. */
    fun withHistory(existing: List<PasswordRecord>, previousPassword: String, at: Long = now()): List<PasswordRecord> {
        if (previousPassword.isEmpty()) return existing
        val next = existing + PasswordRecord(previousPassword, at)
        return if (next.size > 10) next.takeLast(10) else next
    }

    private fun formatDate(millis: Long): String {
        val s = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        return s.format(java.util.Date(millis))
    }
}
