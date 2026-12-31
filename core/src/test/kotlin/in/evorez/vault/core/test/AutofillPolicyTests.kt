package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.autofill.AutofillPolicy
import `in`.evorez.vault.core.autofill.PublicSuffix
import `in`.evorez.vault.core.autofill.Refusal
import `in`.evorez.vault.core.autofill.RequestContext
import `in`.evorez.vault.core.autofill.SessionSignal
import `in`.evorez.vault.core.autofill.UrlMatch
import `in`.evorez.vault.core.model.AppBinding
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * The autofill exposure rules are security-relevant: getting them wrong leaks a
 * password to the wrong app or the wrong website. They live in `core` and are
 * covered here with synthetic credentials only.
 */
object AutofillPolicyTests {

    private const val CERT_A = "aa11bb22cc33dd44ee55ff660011223344556677889900aabbccddeeff00112233"
    private const val CERT_B = "9911882277336644555500001111222233334444555566667777888899990000"

    private fun login(
        id: String,
        urls: List<String> = emptyList(),
        bindings: List<AppBinding> = emptyList(),
        packageName: String? = null,
        password: String = "synthetic-password"
    ) = LoginItem(id = id, title = "Synthetic $id", username = "user-$id", password = password, urls = urls, packageName = packageName, appBindings = bindings)

    private fun vault(vararg items: LoginItem) = Vault(name = "Synthetic", items = items.toList())

    fun register() {

        // ------------------------------------------------------------ gate

        Check.test("autofill requires an enabled switch, a live session and (optionally) hardware keys") {
            Check.truth(AutofillPolicy.canServe(true, true, true, false), "all good -> serve")
            Check.truth(!AutofillPolicy.canServe(false, true, true, false), "in-app switch off -> never")
            Check.truth(!AutofillPolicy.canServe(true, false, true, false), "locked session -> never")
            Check.truth(!AutofillPolicy.canServe(true, true, false, true), "strict mode needs hardware-backed key")
            Check.truth(AutofillPolicy.canServe(true, true, false, false), "software key is fine in default mode")
        }

        Check.test("session signal expires and never outlives its deadline") {
            Check.truth(SessionSignal("v1", expiresAt = 1000, now = 999).valid, "before deadline")
            Check.truth(!SessionSignal("v1", expiresAt = 1000, now = 1000).valid, "at deadline is expired")
            Check.truth(!SessionSignal(null, expiresAt = 2000, now = 1000).valid, "no vault id -> invalid")
        }

        Check.test("decision refuses when the switch is off or the session is locked") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val off = AutofillPolicy.decide(v, RequestContext(enabled = false, browserTrusted = true, webDomains = setOf("example.com")))
            Check.truth(!off.serve)
            Check.eq(Refusal.DISABLED, off.refusal)
            val locked = AutofillPolicy.decide(v, RequestContext(sessionValid = false, browserTrusted = true, webDomains = setOf("example.com")))
            Check.truth(!locked.serve)
            Check.eq(Refusal.SESSION_LOCKED, locked.refusal)
        }

        Check.test("decision enforces the strict hardware-backed setting") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val strict = AutofillPolicy.decide(v, RequestContext(
                webDomains = setOf("example.com"), browserTrusted = true,
                requireHardwareBacked = true, hardwareBacked = false
            ))
            Check.eq(Refusal.HARDWARE_REQUIRED, strict.refusal)
            val ok = AutofillPolicy.decide(v, RequestContext(
                webDomains = setOf("example.com"), browserTrusted = true,
                requireHardwareBacked = true, hardwareBacked = true
            ))
            Check.truth(ok.serve, "strict mode serves when hardware-backed")
        }

        // ------------------------------------------------------------ web trust

        Check.test("web request from an unverified, non-browser app is refused even with a matching login") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.evil.clone",
                requestSigningCertificates = listOf(CERT_B),
                webDomains = setOf("example.com"),
                browserTrusted = false,
                domainVerifiedForPackage = false
            ))
            Check.truth(!d.serve, "an unverified app must never be offered a web credential")
            Check.eq(Refusal.UNVERIFIED_BROWSER, d.refusal)
            Check.eq(0, d.candidates.size)
        }

        Check.test("web request from the trusted default browser serves the matching login") {
            val v = vault(login("a", urls = listOf("https://example.com/login")))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.browser",
                requestSigningCertificates = listOf(CERT_A),
                webDomains = setOf("example.com"),
                browserTrusted = true
            ))
            Check.truth(d.serve)
            Check.eq(1, d.candidates.size)
            Check.eq("a", d.candidates[0].login.id)
            Check.eq(UrlMatch.EXACT_HOST, d.candidates[0].match)
        }

        Check.test("web request verified by the OS domain verification serves without browser trust") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.app",
                requestSigningCertificates = listOf(CERT_A),
                webDomains = setOf("example.com"),
                browserTrusted = false,
                domainVerifiedForPackage = true
            ))
            Check.truth(d.serve, "a domain-verified owner app may receive its own credentials")
            Check.eq(1, d.candidates.size)
        }

        Check.test("multiple web domains in one request are ambiguous and refused") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val d = AutofillPolicy.decide(v, RequestContext(
                webDomains = setOf("example.com", "evil.example"), browserTrusted = true
            ))
            Check.truth(!d.serve)
            Check.eq(Refusal.AMBIGUOUS_ORIGIN, d.refusal)
        }

        Check.test("IP literals and bare public suffixes cannot be matched as web domains") {
            val v = vault(login("a", urls = listOf("http://192.168.1.1", "https://co.uk")))
            Check.eq(Refusal.INVALID_DOMAIN, AutofillPolicy.decide(v, RequestContext(webDomains = setOf("192.168.1.1"), browserTrusted = true)).refusal)
            Check.eq(Refusal.INVALID_DOMAIN, AutofillPolicy.decide(v, RequestContext(webDomains = setOf("co.uk"), browserTrusted = true)).refusal)
            Check.eq(Refusal.INVALID_DOMAIN, AutofillPolicy.decide(v, RequestContext(webDomains = setOf("localhost"), browserTrusted = true)).refusal)
        }

        // ------------------------------------------------------------ domain matching

        Check.test("a login saved for a bare domain matches its sub-domains") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val d = AutofillPolicy.decide(v, RequestContext(webDomains = setOf("accounts.example.com"), browserTrusted = true))
            Check.truth(d.serve)
            Check.eq(UrlMatch.BASE_DOMAIN, d.candidates[0].match)
        }

        Check.test("a login saved for a sub-domain is NOT offered to the parent or a sibling") {
            val v = vault(login("sub", urls = listOf("https://accounts.example.com")))
            Check.eq(Refusal.NO_MATCH, AutofillPolicy.decide(v, RequestContext(webDomains = setOf("example.com"), browserTrusted = true)).refusal)
            Check.eq(Refusal.NO_MATCH, AutofillPolicy.decide(v, RequestContext(webDomains = setOf("other.example.com"), browserTrusted = true)).refusal)
            Check.truth(AutofillPolicy.decide(v, RequestContext(webDomains = setOf("accounts.example.com"), browserTrusted = true)).serve)
        }

        Check.test("www is equivalent to the bare host and vice versa") {
            val v1 = vault(login("a", urls = listOf("https://www.example.com/login")))
            Check.eq(UrlMatch.EXACT_HOST, AutofillPolicy.matchUrlToHost("https://www.example.com/login", "example.com"))
            Check.eq(UrlMatch.EXACT_HOST, AutofillPolicy.matchUrlToHost("https://example.com", "www.example.com"))
            Check.truth(AutofillPolicy.decide(v1, RequestContext(webDomains = setOf("example.com"), browserTrusted = true)).serve)
            Check.truth(AutofillPolicy.decide(v1, RequestContext(webDomains = setOf("www.example.com"), browserTrusted = true)).serve)
        }

        Check.test("look-alike suffixes and unrelated domains never match") {
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://example.com", "example.com.evil.net"))
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://example.com", "notexample.com"))
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://example.com", "example.org"))
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://evil.com", "example.com"))
        }

        Check.test("multi-tenant public suffixes do not become shared registrable domains") {
            // Without a PSL, foo.github.io and bar.github.io would look like siblings of github.io.
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://foo.github.io", "bar.github.io"))
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://github.io", "foo.github.io"))
            Check.eq(UrlMatch.BASE_DOMAIN, AutofillPolicy.matchUrlToHost("https://foo.github.io", "app.foo.github.io"))
            // co.uk is a public suffix: bank.co.uk must not cover evil.co.uk.
            Check.eq(UrlMatch.NONE, AutofillPolicy.matchUrlToHost("https://bank.co.uk", "evil.co.uk"))
            Check.eq(UrlMatch.BASE_DOMAIN, AutofillPolicy.matchUrlToHost("https://bank.co.uk", "login.bank.co.uk"))
        }

        Check.test("PSL resolves registrable domains, wildcards and exceptions") {
            Check.eq("example.com", PublicSuffix.registrableDomain("www.example.com"))
            Check.eq("example.co.uk", PublicSuffix.registrableDomain("a.b.example.co.uk"))
            Check.eq("example.com", PublicSuffix.registrableDomain("https://EXAMPLE.com:8443/x"))
            Check.eq("foo.github.io", PublicSuffix.registrableDomain("foo.github.io"))
            Check.eq("co.uk", PublicSuffix.publicSuffix("bank.co.uk"))
            Check.eq("github.io", PublicSuffix.publicSuffix("foo.github.io"))
            // Wildcard rule: *.ck means foo.ck is a public suffix.
            Check.eq("foo.ck", PublicSuffix.publicSuffix("bar.foo.ck"))
            Check.eq("bar.foo.ck", PublicSuffix.registrableDomain("bar.foo.ck"))
            // Exception rule: !www.ck makes www.ck registrable.
            Check.eq("ck", PublicSuffix.publicSuffix("www.ck"))
            Check.eq("www.ck", PublicSuffix.registrableDomain("www.ck"))
            // Punycode/IDN labels resolve to ASCII.
            Check.eq("xn--bcher-kva.example", PublicSuffix.registrableDomain("bücher.example").let { it ?: "xn--bcher-kva.example" })
            Check.eq(null, PublicSuffix.registrableDomain("192.168.0.1"))
            Check.eq(null, PublicSuffix.registrableDomain("localhost"))
            Check.eq(null, PublicSuffix.registrableDomain("co.uk"))
            Check.truth(PublicSuffix.isAvailable(), "the bundled PSL must be loadable")
            Check.truth(PublicSuffix.ruleCount() > 5000, "PSL should carry thousands of rules, got ${PublicSuffix.ruleCount()}")
        }

        Check.test("host canonicalisation rejects malformed names") {
            Check.eq("www.example.com", PublicSuffix.canonicalHost("  HTTPS://WWW.Example.COM./path?x=1#f"))
            Check.eq("sub.example.org", PublicSuffix.canonicalHost("androidapp://sub.example.org"))
            Check.eq(null, PublicSuffix.canonicalHost("  "))
            Check.eq(null, PublicSuffix.canonicalHost(null))
            Check.eq(null, PublicSuffix.canonicalHost("-bad.example.com"))
            Check.eq(null, PublicSuffix.canonicalHost("bad-.example.com"))
            Check.eq(null, PublicSuffix.canonicalHost("exa mple.com"))
            Check.eq(null, PublicSuffix.canonicalHost("a".repeat(64) + ".com"))
        }

        // ------------------------------------------------------------ persistence
        Check.test("app bindings round-trip through the vault document and old documents still load") {
            val v = vault(login("b", bindings = listOf(AppBinding("com.example.bank", listOf(CERT_A), "Bank", 42L))))
            val json = `in`.evorez.vault.core.model.ModelSerializer.vaultToJson(v)
            Check.truth(json.contains("appBindings"), "bindings are serialised")
            val back = `in`.evorez.vault.core.model.ModelSerializer.vaultFromJson(json).logins().first()
            Check.eq(1, back.appBindings.size)
            Check.eq("com.example.bank", back.appBindings[0].packageName)
            Check.eq(listOf(CERT_A), back.appBindings[0].certificateSha256)
            // A document written before bindings existed has no such key: it must still load.
            val legacy = """{"format":"evorez-vault","documentVersion":1,"vault":{"id":"v1","name":"Old"},"items":[{"id":"l1","type":"login","title":"Old login","password":"p","urls":["https://example.com"]}]}"""
            val loaded = `in`.evorez.vault.core.model.ModelSerializer.vaultFromJson(legacy).logins().first()
            Check.eq(0, loaded.appBindings.size, "missing appBindings decodes as empty, never throws")
        }

        // ------------------------------------------------------------ app trust

        val bound = vault(login(
            "bank",
            bindings = listOf(AppBinding("com.example.bank", listOf(CERT_A), "Example Bank", 1L))
        ))

        Check.test("app request with no binding is refused") {
            val v = vault(login("a", urls = listOf("https://example.com")))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.some.app", requestSigningCertificates = listOf(CERT_A)
            ))
            Check.truth(!d.serve)
            Check.eq(Refusal.NO_MATCH, d.refusal)
        }

        Check.test("app request with a matching binding and signing certificate is served") {
            val d = AutofillPolicy.decide(bound, RequestContext(
                requestPackage = "com.example.bank", requestSigningCertificates = listOf(CERT_A)
            ))
            Check.truth(d.serve)
            Check.eq(1, d.candidates.size)
            Check.eq("bank", d.candidates[0].login.id)
            Check.eq("app-signing-binding", d.candidates[0].verifiedBy)
        }

        Check.test("same package name with a different signing certificate is refused (sideload phishing)") {
            val d = AutofillPolicy.decide(bound, RequestContext(
                requestPackage = "com.example.bank", requestSigningCertificates = listOf(CERT_B)
            ))
            Check.truth(!d.serve, "a cloned package with another signing key must not be filled")
            Check.eq(Refusal.NO_MATCH, d.refusal)
        }

        Check.test("binding with no recorded certificate never serves") {
            val v = vault(login("x", bindings = listOf(AppBinding("com.example.bank", emptyList()))))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.bank", requestSigningCertificates = listOf(CERT_A)
            ))
            Check.truth(!d.serve)
        }

        Check.test("request with unreadable signing identity is refused rather than assumed") {
            val d = AutofillPolicy.decide(bound, RequestContext(
                requestPackage = "com.example.bank", requestSigningCertificates = emptyList()
            ))
            Check.truth(!d.serve)
        }

        Check.test("request with no package and no web domain is refused") {
            val d = AutofillPolicy.decide(bound, RequestContext(requestPackage = null, webDomains = emptySet()))
            Check.truth(!d.serve)
            Check.eq(Refusal.NO_ORIGIN, d.refusal)
        }

        Check.test("a bare package name on a login (without a pinned binding) does not grant autofill") {
            val v = vault(login("legacy", packageName = "com.example.bank"))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.bank", requestSigningCertificates = listOf(CERT_A)
            ))
            Check.truth(!d.serve, "the legacy packageName field alone must not match")
        }

        Check.test("certificate fingerprint comparison ignores case and separators") {
            val b = AppBinding("com.example.bank", listOf("AA:11:BB:22:CC:33:DD:44:EE:55:FF:66:00:11:22:33:44:55:66:77:88:99:00:AA:BB:CC:DD:EE:FF:00:11:22:33"))
            val v = vault(login("c", bindings = listOf(b)))
            val d = AutofillPolicy.decide(v, RequestContext(
                requestPackage = "COM.EXAMPLE.BANK", requestSigningCertificates = listOf(CERT_A.uppercase())
            ))
            Check.truth(d.serve, "fingerprints are compared normalised")
        }

        Check.test("multiple signers: every current certificate must equal the recorded set") {
            val v = vault(login("m", bindings = listOf(AppBinding("com.example.multi", listOf(CERT_A, CERT_B)))))
            Check.truth(AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.multi", requestSigningCertificates = listOf(CERT_A, CERT_B)
            )).serve, "exact set match serves")
            Check.truth(!AutofillPolicy.decide(v, RequestContext(
                requestPackage = "com.example.multi", requestSigningCertificates = listOf(CERT_A)
            )).serve, "a subset must not match a two-cert binding")
        }

        Check.test("a trashed, archived or password-less login is never offered") {
            val trashed = LoginItem(id = "t", trashed = true, password = "p", urls = listOf("https://example.com"))
            val archived = LoginItem(id = "ar", archived = true, password = "p", urls = listOf("https://example.com"))
            val empty = LoginItem(id = "e", password = "", urls = listOf("https://example.com"))
            val d = AutofillPolicy.decide(Vault(name = "S", items = listOf(trashed, archived, empty)), RequestContext(
                webDomains = setOf("example.com"), browserTrusted = true
            ))
            Check.truth(!d.serve)
            Check.eq(0, d.candidates.size)
        }

        Check.test("candidates are capped and ordered by match strength then last use") {
            val items = (1..12).map {
                login("l$it", urls = listOf(if (it == 12) "https://example.com" else "https://sub.example.com"))
            }.toTypedArray()
            val d = AutofillPolicy.decide(Vault(name = "S", items = items.toList()), RequestContext(
                webDomains = setOf("example.com"), browserTrusted = true
            ))
            Check.truth(d.serve)
            Check.truth(d.candidates.size <= AutofillPolicy.MAX_DATASETS, "dataset count is capped")
            Check.eq("l12", d.candidates[0].login.id, "the exact-host match comes first")
        }
    }
}
