package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.model.PasskeyItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.util.Bytes
import `in`.evorez.vault.core.webauthn.PasskeyCrypto
import `in`.evorez.vault.core.webauthn.PasskeyOps

/**
 * Passkey vault operations (Phase 3B): registration, authentication, RP
 * matching, origin verification, multiple accounts, deletion.
 */
object PasskeyOpsTests {

    private fun emptyVault() = Vault(id = "v-passkey", name = "Passkeys")

    private val clientData = """{"type":"webauthn.get","challenge":"Y2hhbGxlbmdl","origin":"https://github.com"}"""
        .toByteArray()

    fun register() {

        Check.test("registration creates an ES256 passkey that can assert for its RP") {
            val reg = PasskeyOps.register(
                emptyVault(), rp = "github.com", origin = "https://github.com",
                userName = "alice@example.com", userDisplayName = "Alice", at = 1000L
            )!!
            val item = reg.item
            Check.eq(1, reg.vault.items.size)
            Check.truth(PasskeyOps.isPasskey(item))
            Check.eq("github.com", item.passkey!!.relyingParty)
            Check.truth(item.passkey!!.privateKeyPkcs8 != null)
            Check.truth(item.passkey!!.publicKeyCose != null)
            Check.eq(0, item.passkey!!.signCount)
            Check.eq("github.com — alice@example.com", item.title)

            val asserted = PasskeyOps.assert(reg.vault, item.id, "github.com", clientData, at = 2000L)!!
            Check.truth(PasskeyCrypto.verifyAssertion(
                Bytes.base64Decode(item.passkey!!.publicKeyCose!!),
                asserted.assertion.authenticatorData, clientData, asserted.assertion.signature
            ))
            Check.eq(1, asserted.assertion.signCount)
            Check.eq(item.passkey!!.credentialId, asserted.assertion.credentialId)
            val stored = asserted.vault.items.first() as PasskeyItem
            Check.eq(1, stored.passkey!!.signCount)
            Check.eq(2000L, stored.lastUsedAt)
        }

        Check.test("signature counter increments on each assertion") {
            val reg = PasskeyOps.register(emptyVault(), "example.com", "https://example.com", "u", "U")!!
            var v = reg.vault
            val id = reg.item.id
            for (expected in 1..3) {
                val a = PasskeyOps.assert(v, id, "example.com", clientData)!!
                Check.eq(expected, a.assertion.signCount)
                v = a.vault
            }
        }


        Check.test("assertion UV flag follows the userVerified argument") {
            val reg = PasskeyOps.register(emptyVault(), "example.com", "https://example.com", "u", "U")!!
            val verified = PasskeyOps.assert(reg.vault, reg.item.id, "example.com", clientData, userVerified = true)!!
            val plain = PasskeyOps.assert(reg.vault, reg.item.id, "example.com", clientData, userVerified = false)!!
            Check.eq(0x05, verified.assertion.authenticatorData[32].toInt() and 0xFF, "UP|UV when verified")
            Check.eq(0x01, plain.assertion.authenticatorData[32].toInt() and 0xFF, "UP only when not verified")
        }

        Check.test("a sub-domain origin may register for the registrable RP, and vice versa") {
            // A registrable-domain RP accepts its own host and its sub-domains.
            Check.truth(PasskeyOps.originAllowed("https://accounts.example.com", "example.com"))
            Check.truth(PasskeyOps.originAllowed("https://example.com", "example.com"))
            // A passkey scoped to a sub-domain answers only that exact host,
            // never the bare parent: the narrowing must not widen.
            Check.truth(PasskeyOps.originAllowed("https://www.example.com", "www.example.com"))
            Check.truth(!PasskeyOps.originAllowed("https://example.com", "www.example.com"))
            Check.truth(!PasskeyOps.originAllowed("http://example.com", "example.com"))
            Check.truth(!PasskeyOps.originAllowed("https://evil.com", "example.com"))
            Check.truth(!PasskeyOps.originAllowed(null, "example.com"))
            Check.truth(!PasskeyOps.originAllowed("https://example.com", "co.uk"))
            Check.truth(!PasskeyOps.originAllowed("https://other.example.org", "example.com"))
        }

        Check.test("registration refuses an invalid RP or mismatched origin") {
            Check.truth(PasskeyOps.register(emptyVault(), "co.uk", "https://co.uk", "u", "U") == null)
            Check.truth(PasskeyOps.register(emptyVault(), "127.0.0.1", "https://127.0.0.1", "u", "U") == null)
            Check.truth(PasskeyOps.register(emptyVault(), "github.com", "https://evil.com", "u", "U") == null)
            Check.truth(PasskeyOps.register(emptyVault(), "github.com", "http://github.com", "u", "U") == null)
        }

        Check.test("listing for an RP returns only matching passkeys, and none for a stranger") {
            var v = emptyVault()
            val gh = PasskeyOps.register(v, "github.com", "https://github.com", "alice", "Alice")!!
            v = gh.vault
            val ex = PasskeyOps.register(v, "example.com", "https://example.com", "bob", "Bob")!!
            v = ex.vault

            val ghList = PasskeyOps.listForRp(v, "github.com")
            Check.truth(ghList.serve)
            Check.eq(1, ghList.items.size)
            Check.eq("github.com", ghList.items[0].passkey!!.relyingParty)

            // www.github.com is a host under the same registrable domain.
            Check.truth(PasskeyOps.listForRp(v, "www.github.com").serve)
            // A sub-domain-scoped passkey answers only its own host.
            val sub = PasskeyOps.register(v, "accounts.other.com", "https://accounts.other.com", "carol", "Carol")!!
            Check.truth(PasskeyOps.listForRp(sub.vault, "accounts.other.com").serve)
            Check.truth(!PasskeyOps.listForRp(sub.vault, "other.com").serve)

            val none = PasskeyOps.listForRp(v, "notregistered.org")
            Check.truth(!none.serve)
            Check.eq(PasskeyOps.Refusal.NO_MATCH, none.refusal)
        }

        Check.test("multiple accounts at the same website are separate passkeys") {
            var v = emptyVault()
            val a = PasskeyOps.register(v, "github.com", "https://github.com", "alice", "Alice")!!
            v = a.vault
            val b = PasskeyOps.register(v, "github.com", "https://github.com", "bob", "Bob")!!
            v = b.vault
            val list = PasskeyOps.listForRp(v, "github.com")
            Check.eq(2, list.items.size)
            Check.eq(PasskeyOps.Refusal.INVALID_RP, PasskeyOps.listForRp(v, "co.uk").refusal)
            Check.truth(PasskeyOps.supportsMultipleAccounts())
        }

        Check.test("an assertion for the wrong RP or wrong item is refused") {
            val reg = PasskeyOps.register(emptyVault(), "github.com", "https://github.com", "alice", "Alice")!!
            Check.truth(PasskeyOps.assert(reg.vault, reg.item.id, "evil.com", clientData) == null)
            Check.truth(PasskeyOps.assert(reg.vault, "no-such-id", "github.com", clientData) == null)
        }

        Check.test("deleting a passkey removes it by item id or credential id") {
            var v = emptyVault()
            val a = PasskeyOps.register(v, "github.com", "https://github.com", "alice", "Alice")!!
            v = a.vault
            val b = PasskeyOps.register(v, "example.com", "https://example.com", "bob", "Bob")!!
            v = b.vault
            Check.eq(2, PasskeyOps.all(v).size)
            val afterCred = PasskeyOps.deleteByCredentialId(v, a.item.passkey!!.credentialId)
            Check.eq(1, PasskeyOps.all(afterCred).size)
            Check.truth(PasskeyOps.findByCredentialId(afterCred, a.item.passkey!!.credentialId) == null)
            Check.truth(PasskeyOps.findByCredentialId(afterCred, b.item.passkey!!.credentialId) != null)
            val afterItem = PasskeyOps.delete(afterCred, b.item.id)
            Check.eq(0, PasskeyOps.all(afterItem).size)
            Check.eq(listOf("example.com", "github.com"), PasskeyOps.relyingParties(v))
        }

        Check.test("canAssert is false for a passkey without key material") {
            val stub = PasskeyItem(
                title = "stub",
                passkey = `in`.evorez.vault.core.model.PasskeyRef(relyingParty = "github.com", credentialId = "x")
            )
            Check.truth(!PasskeyOps.canAssert(stub))
            val good = PasskeyOps.register(emptyVault(), "github.com", "https://github.com", "a", "A")!!
            Check.truth(PasskeyOps.canAssert(good.item))
        }

        Check.test("canonicalRp normalises and validates relying parties") {
            Check.eq("github.com", PasskeyOps.canonicalRp("https://GitHub.com/login"))
            Check.eq("github.com", PasskeyOps.canonicalRp("github.com"))
            Check.truth(PasskeyOps.canonicalRp("co.uk") == null)
            Check.truth(PasskeyOps.canonicalRp("10.0.0.1") == null)
            Check.truth(PasskeyOps.canonicalRp("") == null)
            Check.truth(PasskeyOps.canonicalRp(null) == null)
        }
    }
}
