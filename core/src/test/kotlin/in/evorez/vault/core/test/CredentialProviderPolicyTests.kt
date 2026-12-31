package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.webauthn.CredentialProviderPolicy
import `in`.evorez.vault.core.webauthn.PasskeyOps

/**
 * Credential Manager provider policy (Phase 3B): which passkeys and passwords
 * a relying party may be shown, and whether registration is allowed, always
 * gated on a verified https origin.
 */
object CredentialProviderPolicyTests {

    private fun vaultWithPasskey(rp: String = "github.com", user: String = "alice"): Vault {
        val reg = PasskeyOps.register(Vault(id = "v", name = "V"), rp, "https://$rp", user, "Alice")!!
        return reg.vault
    }

    fun register() {

        Check.test("passkey entries are offered only for a trusted origin at the RP") {
            val v = vaultWithPasskey("github.com")
            val ok = CredentialProviderPolicy.passkeyEntries(v, "github.com", "https://github.com")
            Check.eq(1, ok.size)
            Check.eq(CredentialProviderPolicy.Kind.PASSKEY, ok[0].kind)
            Check.truth(ok[0].usable)
            Check.eq("alice", ok[0].title)
            // Wrong or missing origin yields nothing.
            Check.truth(CredentialProviderPolicy.passkeyEntries(v, "github.com", "https://evil.com").isEmpty())
            Check.truth(CredentialProviderPolicy.passkeyEntries(v, "github.com", "http://github.com").isEmpty())
            Check.truth(CredentialProviderPolicy.passkeyEntries(v, "github.com", null).isEmpty())
            Check.truth(CredentialProviderPolicy.passkeyEntries(v, "other.org", "https://other.org").isEmpty())
        }

        Check.test("password entries match the RP host and honour the allowlist") {
            val login = LoginItem(title = "GitHub", username = "bob", password = "pw", urls = listOf("https://github.com/login"))
            val other = LoginItem(title = "Other", username = "eve", password = "pw2", urls = listOf("https://other.org"))
            val v = Vault(id = "v", name = "V", items = listOf(login, other))
            val all = CredentialProviderPolicy.passwordEntries(v, "github.com", "https://github.com")
            Check.eq(1, all.size)
            Check.eq("bob", all[0].title)
            Check.eq(CredentialProviderPolicy.Kind.PASSWORD, all[0].kind)
            Check.truth(CredentialProviderPolicy.passwordEntries(v, "github.com", "https://github.com", setOf("no-id")).isEmpty())
            Check.truth(CredentialProviderPolicy.passwordEntries(v, "github.com", null).isEmpty())
        }

        Check.test("registration is allowed only for a trusted origin at the RP") {
            Check.truth(CredentialProviderPolicy.canCreatePasskey("github.com", "https://github.com"))
            Check.truth(CredentialProviderPolicy.canCreatePasskey("github.com", "https://accounts.github.com"))
            Check.truth(!CredentialProviderPolicy.canCreatePasskey("github.com", "https://evil.com"))
            Check.truth(!CredentialProviderPolicy.canCreatePasskey("github.com", "http://github.com"))
            Check.truth(!CredentialProviderPolicy.canCreatePasskey("co.uk", "https://co.uk"))
            Check.truth(!CredentialProviderPolicy.canCreatePasskey("10.0.0.1", "https://10.0.0.1"))
        }

        Check.test("rpFor derives the canonical RP from an origin") {
            Check.eq("github.com", CredentialProviderPolicy.rpFor("https://github.com/login"))
            Check.eq("example.com", CredentialProviderPolicy.rpFor("https://example.com:8443/x"))
            Check.truth(CredentialProviderPolicy.rpFor(null) == null)
            Check.truth(CredentialProviderPolicy.rpFor("co.uk") == null)
        }

        Check.test("multiple accounts at one RP are supported") {
            Check.truth(CredentialProviderPolicy.supportsMultipleAccounts())
            var v = vaultWithPasskey("github.com", "alice")
            val reg2 = PasskeyOps.register(v, "github.com", "https://github.com", "bob", "Bob")!!
            v = reg2.vault
            val entries = CredentialProviderPolicy.passkeyEntries(v, "github.com", "https://github.com")
            Check.eq(2, entries.size)
            Check.truth(entries.any { it.title == "alice" } && entries.any { it.title == "bob" })
        }

        Check.test("lookup helpers return the typed item or null") {
            val v = vaultWithPasskey("github.com")
            val item = CredentialProviderPolicy.passkeyEntries(v, "github.com", "https://github.com")[0]
            Check.truth(CredentialProviderPolicy.passkeyFor(v, item.itemId) != null)
            Check.truth(CredentialProviderPolicy.loginFor(v, item.itemId) == null)
            Check.truth(CredentialProviderPolicy.passkeyFor(v, "nope") == null)
        }
    }
}
