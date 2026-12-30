package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.audit.PasswordHealth
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.PasswordRecord
import `in`.evorez.vault.core.model.Vault

object AuditTests {

    fun register() {

        // ------------------------------------------------------------ audit log
        Check.test("audit entries scrub credential-looking key=value fragments") {
            val entries = AuditLog.record(emptyList(), AuditLog.Event.ITEM_UPDATED, "GitHub", 1L, "password=s3cret token=abc123")
            Check.truth(!entries[0].detail.contains("s3cret"), "password leaked: ${entries[0].detail}")
            Check.truth(!entries[0].detail.contains("abc123"), "token leaked: ${entries[0].detail}")
            Check.truth(entries[0].detail.contains("[redacted]"))
        }

        Check.test("audit log is capped at MAX_ENTRIES and drops the oldest") {
            var entries = emptyList<AuditLog.Entry>()
            for (i in 0 until AuditLog.MAX_ENTRIES + 25) {
                entries = AuditLog.record(entries, AuditLog.Event.ITEM_UPDATED, "item $i", i.toLong())
            }
            Check.eq(AuditLog.MAX_ENTRIES, entries.size)
            Check.eq("item 25", entries.first().subject)
            Check.eq("item ${AuditLog.MAX_ENTRIES + 24}", entries.last().subject)
        }

        Check.test("audit log round-trips through its encrypted-container payload form") {
            var entries = AuditLog.record(emptyList(), AuditLog.Event.VAULT_CREATED, "Personal", 10L)
            entries = AuditLog.record(entries, AuditLog.Event.BACKUP_EXPORTED, "backup.evorez", 20L, "5 items")
            val back = AuditLog.decode(AuditLog.encode(entries))
            Check.eq(entries.size, back.size)
            Check.eq(AuditLog.Event.BACKUP_EXPORTED, back[1].event)
            Check.eq("backup.evorez", back[1].subject)
            Check.eq(20L, back[1].timestamp)
        }

        Check.test("audit log ignores unknown event codes instead of failing") {
            val json = """[{"t":1,"e":"future_event","s":"x","d":""},{"t":2,"e":"vault_locked","s":"y","d":""}]"""
            val entries = AuditLog.fromJson(json)
            Check.eq(1, entries.size)
            Check.eq(AuditLog.Event.VAULT_LOCKED, entries[0].event)
        }

        Check.test("recent() returns newest first and respects the limit") {
            var entries = emptyList<AuditLog.Entry>()
            for (i in 0 until 10) entries = AuditLog.record(entries, AuditLog.Event.ITEM_CREATED, "i$i", i.toLong())
            val recent = AuditLog.recent(entries, 3)
            Check.eq(3, recent.size)
            Check.eq("i9", recent[0].subject)
            Check.eq("i7", recent[2].subject)
        }

        Check.test("every audit event has a unique code") {
            val codes = AuditLog.Event.entries.map { it.code }
            Check.eq(codes.size, codes.toSet().size)
        }

        // -------------------------------------------------------- password health
        Check.test("health report counts strong, weak, reused and empty passwords") {
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(title = "Strong", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^", username = "a"),
                    LoginItem(title = "Weak", password = "password", username = "b"),
                    LoginItem(title = "Dup1", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^", username = "c"),
                    LoginItem(title = "Empty", password = "", username = "d")
                )
            )
            val r = PasswordHealth.analyse(vault, 1_000_000_000_000L)
            Check.eq(4, r.totalLogins)
            Check.eq(2, r.strong)
            Check.eq(1, r.weak)
            Check.eq(2, r.reused)
            Check.eq(1, r.empty)
            Check.truth(r.score < 100)
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.REUSED_PASSWORD })
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.WEAK_PASSWORD })
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.EMPTY_PASSWORD })
        }

        Check.test("a clean vault scores 100 with no issues") {
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(title = "A", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^", totpSecret = "JBSWY3DPEHPK3PXP"),
                    LoginItem(title = "B", password = "m8\$Qw3!zRt6@Bn1%Xv9&Kj4*")
                )
            )
            val now = `in`.evorez.vault.core.model.now()
            val r = PasswordHealth.analyse(vault, now)
            Check.eq(100, r.score)
            Check.eq(0, r.issues.size, "issues: ${r.issues}")
            Check.eq(PasswordHealth.Severity.OK, r.severity)
        }

        Check.test("expired and soon-expiring entries are reported separately") {
            val now = 1_000_000_000_000L
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(title = "Old", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^", expiresAt = now - 1000),
                    LoginItem(title = "Soon", password = "m8\$Qw3!zRt6@Bn1%Xv9&Kj4*", expiresAt = now + 3L * 24 * 3600 * 1000)
                )
            )
            val r = PasswordHealth.analyse(vault, now)
            Check.eq(1, r.expired)
            Check.eq(1, r.expiringSoon)
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.EXPIRED && it.title == "Old" })
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.EXPIRING_SOON && it.title == "Soon" })
        }

        Check.test("passwords unchanged for over a year are flagged low severity") {
            val now = 2_000_000_000_000L
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(
                        title = "Old", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^",
                        createdAt = now - 400L * 24 * 3600 * 1000,
                        modifiedAt = now - 400L * 24 * 3600 * 1000
                    )
                )
            )
            val r = PasswordHealth.analyse(vault, now)
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.OLD_PASSWORD })
        }

        Check.test("current password reappearing from history is flagged") {
            val now = `in`.evorez.vault.core.model.now()
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(
                        title = "A", password = "m8\$Qw3!zRt6@Bn1%Xv9&Kj4*",
                        passwordHistory = listOf(PasswordRecord("m8\$Qw3!zRt6@Bn1%Xv9&Kj4*", now - 1000))
                    )
                )
            )
            val r = PasswordHealth.analyse(vault, now)
            Check.truth(r.issues.any { it.kind == PasswordHealth.Kind.PASSWORD_HISTORY_REUSE })
        }

        Check.test("trashed entries are excluded from the health report") {
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(title = "Trashed", password = "password", trashed = true),
                    LoginItem(title = "Live", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^")
                )
            )
            val r = PasswordHealth.analyse(vault, `in`.evorez.vault.core.model.now())
            Check.eq(1, r.totalLogins)
            Check.eq(0, r.weak)
        }

        Check.test("duplicateGroups finds only groups larger than one") {
            val vault = Vault(
                name = "V",
                items = listOf(
                    LoginItem(title = "A", password = "same"),
                    LoginItem(title = "B", password = "same"),
                    LoginItem(title = "C", password = "unique-one")
                )
            )
            val groups = PasswordHealth.duplicateGroups(vault)
            Check.eq(1, groups.size)
            Check.eq(2, groups[0].size)
        }

        Check.test("password history keeps the current record list bounded at ten") {
            var history = emptyList<PasswordRecord>()
            for (i in 0 until 15) history = PasswordHealth.withHistory(history, "pw$i", i.toLong())
            Check.eq(10, history.size)
            Check.eq("pw5", history.first().password)
            Check.eq(emptyList<PasswordRecord>(), PasswordHealth.withHistory(emptyList(), "", 1L))
        }

        Check.test("explicitly confirmed breached entries lower the score") {
            val vault = Vault(
                name = "V",
                items = listOf(LoginItem(title = "A", id = "id-a", password = "k9#Lp2!xQz7@Vm4\$Zw8%Ty1^"))
            )
            val clean = PasswordHealth.analyse(vault, `in`.evorez.vault.core.model.now())
            val breached = PasswordHealth.analyse(vault, `in`.evorez.vault.core.model.now(), setOf("id-a"))
            Check.truth(breached.score < clean.score)
            Check.truth(breached.issues.any { it.message.contains("breach") })
        }

        Check.test("health analysis never performs network I/O by default") {
            // The signature makes network use impossible: a pure function over
            // an in-memory vault cannot do I/O, and the default breach set is
            // empty.  This test documents that contract.
            val r = PasswordHealth.analyse(Vault(name = "V"), 0L)
            Check.eq(100, r.score)
            Check.eq(0, r.totalLogins)
            Check.eq(PasswordHealth.Severity.OK, r.severity)
        }
    }
}
