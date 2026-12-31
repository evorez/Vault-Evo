package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.autofill.PasswordAutosave
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * Password autosave engine (Phase 3C).
 *
 * Pins the guarantees of the save/update flow: a proposal is only ever built
 * from a non-empty password, an unchanged password never produces a proposal,
 * the previous password always lands in encrypted history, duplicate/reuse
 * detection is reported, and the destination vault is respected.
 */
object PasswordAutosaveTests {

    private fun vault(id: String, name: String, vararg items: LoginItem) =
        Vault(id = id, name = name, items = items.toList())

    private fun obs(
        password: String,
        username: String = "alice",
        url: String? = "https://github.com/login",
        packageName: String? = null,
        title: String = "",
        at: Long = 1_700_000_000_000
    ) = PasswordAutosave.Observation(
        password = password, username = username, url = url,
        packageName = packageName, titleHint = title, observedAt = at
    )

    fun register() {

        Check.test("a brand-new site becomes a CREATE proposal") {
            val v = vault("v1", "Personal")
            val p = PasswordAutosave.propose(listOf(v), obs("s3cret-new-pass"))!!
            Check.eq(PasswordAutosave.Action.CREATE, p.action)
            Check.eq("s3cret-new-pass", p.updated.password)
            Check.eq("alice", p.updated.username)
            Check.truth(p.existing == null)
            Check.eq(ItemType.LOGIN, p.updated.type)
            Check.truth(p.updated.urls.contains("https://github.com/login"))
            Check.truth(p.message.contains("Save a new login"), p.message)
            Check.truth(!p.historyEntryAdded, "no history on first save")
        }

        Check.test("an empty password never produces a proposal") {
            Check.truth(PasswordAutosave.propose(listOf(vault("v1", "A")), obs("")) == null)
        }

        Check.test("the same password as the stored one yields no proposal") {
            val existing = LoginItem(title = "GitHub", username = "alice", password = "same-pass",
                urls = listOf("https://github.com"))
            val v = vault("v1", "A", existing)
            Check.truth(PasswordAutosave.propose(listOf(v), obs("same-pass")) == null)
        }

        Check.test("a changed password produces an UPDATE with encrypted history") {
            val existing = LoginItem(title = "GitHub", username = "alice", password = "old-pass",
                urls = listOf("https://github.com/login"))
            val v = vault("v1", "A", existing)
            val p = PasswordAutosave.propose(listOf(v), obs("new-pass", at = 1_700_000_000_123L))!!
            Check.eq(PasswordAutosave.Action.UPDATE, p.action)
            Check.eq(existing.id, p.updated.id)
            Check.eq("new-pass", p.updated.password)
            Check.truth(p.historyEntryAdded, "previous password recorded")
            Check.truth(p.updated.passwordHistory.any { it.password == "old-pass" })
            Check.eq(1_700_000_000_123L, p.updated.passwordHistory.last().changedAt)
            Check.truth(p.message.contains("Update the saved password"), p.message)
            Check.truth(p.message.contains("encrypted history"), p.message)
            // The applied vault has exactly one item (updated in place, not duplicated).
            val applied = PasswordAutosave.apply(p)
            Check.eq(1, applied.items.size)
            Check.eq("new-pass", (applied.items[0] as LoginItem).password)
        }

        Check.test("duplicate detection reports other entries sharing the password") {
            val other = LoginItem(title = "Old forum", username = "alice", password = "shared-pass",
                urls = listOf("https://forum.example"))
            val v = vault("v1", "A", other)
            val p = PasswordAutosave.propose(listOf(v), obs("shared-pass"))!!
            Check.eq(1, p.duplicates.size)
            Check.eq("Old forum", p.duplicates[0].title)
            Check.truth(p.message.contains("already used by another entry"), p.message)
        }

        Check.test("credential reuse across vaults is detected but excludes the updated item") {
            val other = LoginItem(title = "Other", username = "bob", password = "reused-pass",
                urls = listOf("https://elsewhere.example"))
            val target = LoginItem(title = "GitHub", username = "alice", password = "old",
                urls = listOf("https://github.com"))
            val v1 = vault("v1", "A", target)
            val v2 = vault("v2", "B", other)
            val p = PasswordAutosave.propose(listOf(v1, v2), obs("reused-pass"))!!
            Check.eq(1, p.reusedPasswordElsewhere.size)
            Check.eq("Other", p.reusedPasswordElsewhere[0].title)
            Check.truth(p.reusedPasswordElsewhere.none { it.id == target.id })
        }

        Check.test("reusing a previously-retired password is flagged as history reuse") {
            val existing = LoginItem(title = "GitHub", username = "alice", password = "current",
                urls = listOf("https://github.com/login"),
                passwordHistory = listOf(`in`.evorez.vault.core.model.PasswordRecord("ancient", 1L)))
            val v = vault("v1", "A", existing)
            Check.truth(PasswordAutosave.isHistoryReuse(existing, "ancient"))
            Check.truth(!PasswordAutosave.isHistoryReuse(existing, "brand-new"))
            val p = PasswordAutosave.propose(listOf(v), obs("ancient"))!!
            Check.eq(PasswordAutosave.Action.UPDATE, p.action)
            Check.truth(p.updated.passwordHistory.any { it.password == "ancient" }, "history already had it")
        }

        Check.test("destination vault selection moves the proposal") {
            val v1 = vault("v1", "Personal")
            val v2 = vault("v2", "Work")
            val p = PasswordAutosave.propose(listOf(v1, v2), obs("dest-pass"))!!
            Check.eq("v1", p.destination.vaultId)
            Check.eq(2, p.destinationOptions.size)
            Check.truth(p.destinationOptions.any { it.vaultId == "v2" })
            val moved = PasswordAutosave.moveTo(p, listOf(v1, v2), "v2")!!
            Check.eq("v2", moved.destination.vaultId)
            val applied = PasswordAutosave.apply(moved)
            Check.eq("v2", applied.id)
            Check.eq(1, applied.items.size)
        }

        Check.test("preferred destination is honoured") {
            val v1 = vault("v1", "Personal")
            val v2 = vault("v2", "Work")
            val p = PasswordAutosave.propose(listOf(v1, v2), obs("x-pass-123"), preferredVaultId = "v2")!!
            Check.eq("v2", p.destination.vaultId)
            Check.eq("v2", PasswordAutosave.apply(p).id)
        }

        Check.test("matching prefers the exact username at the same host") {
            val a = LoginItem(title = "GitHub A", username = "alice", password = "pa",
                urls = listOf("https://github.com"))
            val b = LoginItem(title = "GitHub B", username = "bob", password = "pb",
                urls = listOf("https://github.com"))
            val v = vault("v1", "A", a, b)
            val m = PasswordAutosave.findMatch(v, obs("pc", username = "bob"))!!
            Check.eq("GitHub B", m.item.title)
        }

        Check.test("package match files the credential for an app login") {
            val app = LoginItem(title = "Bank App", username = "alice", password = "old",
                packageName = "com.bank.app")
            val v = vault("v1", "A", app)
            val p = PasswordAutosave.propose(listOf(v), obs("new-bank-pass", url = null,
                packageName = "com.bank.app"))!!
            Check.eq(PasswordAutosave.Action.UPDATE, p.action)
            Check.eq(app.id, p.updated.id)
            Check.eq("com.bank.app", p.updated.packageName)
        }

        Check.test("hostOf extracts a lower-case host, or null for non-web input") {
            Check.eq("github.com", PasswordAutosave.hostOf("https://GitHub.com/login?x=1"))
            Check.eq("example.org", PasswordAutosave.hostOf("http://user:pass@example.org:8080/a"))
            Check.truth(PasswordAutosave.hostOf(null) == null)
            Check.truth(PasswordAutosave.hostOf("not a url") == null)
            Check.truth(PasswordAutosave.hostOf("") == null)
        }

        Check.test("URLs merge without duplicating an already-saved URL") {
            val existing = LoginItem(title = "GitHub", username = "alice", password = "old",
                urls = listOf("https://github.com/login"))
            val v = vault("v1", "A", existing)
            val p = PasswordAutosave.propose(listOf(v), obs("new-pass", url = "https://github.com/login"))!!
            Check.eq(1, p.updated.urls.size)
        }
    }
}
