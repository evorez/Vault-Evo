package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.model.AuthenticatorGroup
import `in`.evorez.vault.core.model.ItemType
import `in`.evorez.vault.core.model.TotpAlgorithm
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.otp.AuthenticatorOps

object AuthenticatorOpsTests {

    private fun vaultWith(vararg items: TotpItem, groups: List<AuthenticatorGroup> = emptyList()) = Vault(
        id = "v-otp", name = "OTP", items = items.toList(), authenticatorGroups = groups
    )

    fun register() {

        Check.test("otpauth URI becomes an entry with issuer, digits, period and algorithm") {
            val parsed = AuthenticatorOps.entryFromUri(
                "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub&algorithm=SHA256&digits=8&period=60"
            )
            Check.eq("alice", parsed.label)
            Check.eq("GitHub", parsed.issuer)
            Check.eq("JBSWY3DPEHPK3PXP", parsed.item.secret)
            Check.eq(TotpAlgorithm.SHA256, parsed.item.algorithm)
            Check.eq(8, parsed.item.digits)
            Check.eq(60, parsed.item.period)
            Check.eq("totp", parsed.item.kind)
            Check.eq(ItemType.TOTP, parsed.item.type)
        }

        Check.test("HOTP and Steam URIs set the right kind, counter and digits") {
            val hotp = AuthenticatorOps.entryFromUri(
                "otpauth://hotp/Acme:bob?secret=JBSWY3DPEHPK3PXP&counter=42&digits=6"
            )
            Check.eq("hotp", hotp.item.kind)
            Check.eq(42L, hotp.item.counter)
            Check.truth(hotp.item.isHotp)
            val steam = AuthenticatorOps.entryFromUri("otpauth://steam/Steam:me?secret=JBSWY3DPEHPK3PXP")
            Check.eq("steam", steam.item.kind)
            Check.eq(5, steam.item.digits)
            Check.truth(steam.item.isSteam)
        }

        Check.test("a malformed or non-otpauth URI is rejected, not stored") {
            Check.truth(Check.fails { AuthenticatorOps.entryFromUri("https://example.com") } != null)
            Check.truth(Check.fails { AuthenticatorOps.entryFromUri("otpauth://totp/Acme?issuer=Acme") } != null)
            Check.truth(Check.fails { AuthenticatorOps.entryFromUri("otpauth://totp/Acme?secret=!!!") } != null)
        }

        Check.test("manual entry validates the secret and defaults sensibly") {
            val item = AuthenticatorOps.entryFromManual(
                label = "My VPN", issuer = "Acme", secret = "jbsw y3dp ehpk 3pxp",
                digits = 6, period = 30, algorithm = TotpAlgorithm.SHA1
            )
            Check.eq("JBSWY3DPEHPK3PXP", item.secret, "spaces stripped and upper-cased")
            Check.eq("My VPN", item.title)
            Check.truth(Check.fails {
                AuthenticatorOps.entryFromManual("x", "", "not base32!", 6, 30, TotpAlgorithm.SHA1)
            } != null)
            Check.truth(Check.fails {
                AuthenticatorOps.entryFromManual("x", "", "JBSWY3DPEHPK3PXP", 6, 0, TotpAlgorithm.SHA1)
            } != null)
            Check.truth(Check.fails {
                AuthenticatorOps.entryFromManual("", "", "JBSWY3DPEHPK3PXP", 6, 30, TotpAlgorithm.SHA1)
            } != null)
        }

        Check.test("codes are computed for TOTP, HOTP and Steam entries") {
            val totp = TotpItem(title = "T", secret = "JBSWY3DPEHPK3PXP")
            val c1 = AuthenticatorOps.codeFor(totp, 59)
            Check.truth(c1 != null && c1.length == 6, "totp code: $c1")
            val hotp = TotpItem(title = "H", secret = "JBSWY3DPEHPK3PXP", kind = "hotp", counter = 1)
            Check.eq(
                `in`.evorez.vault.core.auth.Otp.hotp(`in`.evorez.vault.core.auth.Otp.base32Decode("JBSWY3DPEHPK3PXP"), 1),
                AuthenticatorOps.codeFor(hotp, 59)
            )
            val steam = TotpItem(title = "S", secret = "JBSWY3DPEHPK3PXP", kind = "steam")
            val sc = AuthenticatorOps.codeFor(steam, 59)
            Check.truth(sc != null && sc.length == 5, "steam code: $sc")
            Check.truth(AuthenticatorOps.codeFor(TotpItem(title = "bad", secret = "!!!!"), 59) == null)
        }

        Check.test("advancing an HOTP counter only affects HOTP") {
            val hotp = TotpItem(title = "H", secret = "JBSWY3DPEHPK3PXP", kind = "hotp", counter = 5)
            Check.eq(6L, AuthenticatorOps.advanceCounter(hotp).counter)
            val totp = TotpItem(title = "T", secret = "JBSWY3DPEHPK3PXP", kind = "totp")
            Check.eq(totp, AuthenticatorOps.advanceCounter(totp))
        }

        Check.test("groups: add, rename, move, remove, and sections") {
            var v = vaultWith(
                TotpItem(title = "A", secret = "JBSWY3DPEHPK3PXP"),
                TotpItem(title = "B", secret = "KRSXG5CTMVRXEZLU")
            )
            val (next, group) = AuthenticatorOps.addGroup(v, "Work")
            v = next
            Check.eq(1, v.authenticatorGroups.size)
            v = AuthenticatorOps.moveToGroup(v, v.totps()[0].id, group.id)
            val sections = v.authenticatorSections()
            Check.eq(2, sections.size, "one named section and one ungrouped")
            Check.eq("Work", sections[0].first?.name)
            Check.eq(1, sections[0].second.size)
            Check.eq(null, sections[1].first)
            Check.eq(1, sections[1].second.size)
            v = AuthenticatorOps.renameGroup(v, group.id, "Day job")
            Check.eq("Day job", v.authenticatorGroups[0].name)
            v = AuthenticatorOps.removeGroup(v, group.id)
            Check.eq(0, v.authenticatorGroups.size)
            Check.truth(v.totps().all { it.groupId == null }, "entries ungroup rather than orphan")
        }

        Check.test("export -> import round-trips entries and groups, skipping duplicates") {
            var v = vaultWith(TotpItem(title = "GitHub", issuer = "GitHub", secret = "JBSWY3DPEHPK3PXP"))
            val (n1, g) = AuthenticatorOps.addGroup(v, "Work")
            v = AuthenticatorOps.moveToGroup(n1, v.totps()[0].id, g.id)
            val json = AuthenticatorOps.exportJson(v)
            Check.truth(json.contains("evorez-authenticator"))
            Check.truth(json.contains("JBSWY3DPEHPK3PXP"), "secrets are in the document before encryption")

            val target = Vault(id = "v2", name = "Second")
            val imported = AuthenticatorOps.importJson(target, json)
            Check.eq(1, imported.added)
            Check.eq(0, imported.skipped)
            Check.eq(1, imported.groupsAdded)
            Check.eq(1, imported.vault.totps().size)
            Check.eq("Work", imported.vault.authenticatorGroups[0].name)
            Check.eq(imported.vault.authenticatorGroups[0].id, imported.vault.totps()[0].groupId)

            // Importing the same document again adds nothing.
            val again = AuthenticatorOps.importJson(imported.vault, json)
            Check.eq(0, again.added)
            Check.eq(1, again.skipped)
            Check.eq(0, again.groupsAdded)
        }

        Check.test("a corrupted or foreign document is rejected") {
            Check.truth(Check.fails { AuthenticatorOps.importJson(vaultWith(), "{\"format\":\"other\"}") } != null)
            Check.truth(Check.fails { AuthenticatorOps.importJson(vaultWith(), "not json") } != null)
            // An entry with an invalid secret is skipped, not stored.
            val bad = """{"format":"evorez-authenticator","version":1,"groups":[],"entries":[{"title":"x","secret":"!!!"}]}"""
            val r = AuthenticatorOps.importJson(vaultWith(), bad)
            Check.eq(0, r.added)
            Check.eq(1, r.skipped)
        }

        Check.test("the canonical URI for an entry parses back to the same values") {
            val item = TotpItem(
                title = "alice", issuer = "GitHub", secret = "JBSWY3DPEHPK3PXP",
                algorithm = TotpAlgorithm.SHA256, digits = 8, period = 60
            )
            val uri = AuthenticatorOps.uriFor(item)
            val back = AuthenticatorOps.entryFromUri(uri).item
            Check.eq(item.secret, back.secret)
            Check.eq(item.issuer, back.issuer)
            Check.eq(item.title, back.title)
            Check.eq(8, back.digits)
            Check.eq(60, back.period)
            Check.eq(TotpAlgorithm.SHA256, back.algorithm)
        }

        Check.test("duplicate titles get a unique display name") {
            val v = vaultWith(TotpItem(title = "GitHub", secret = "JBSWY3DPEHPK3PXP"))
            Check.eq("GitHub (2)", AuthenticatorOps.uniqueTitle(v, "GitHub"))
            Check.eq("GitLab", AuthenticatorOps.uniqueTitle(v, "GitLab"))
        }
    }
}
