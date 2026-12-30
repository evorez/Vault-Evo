package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.autofill.AutofillPolicy
import `in`.evorez.vault.core.autofill.SessionSignal

/**
 * The autofill exposure rules are security-relevant: getting them wrong leaks a
 * password to the wrong app. They live in `core` for exactly that reason.
 */
object AutofillPolicyTests {

    fun register() {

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

        Check.test("autofill matches by package name exactly and ignores case") {
            Check.truth(
                AutofillPolicy.matchesOrigin(emptyList(), "com.example.bank", "", null, "COM.EXAMPLE.BANK"),
                "same package matches"
            )
            Check.truth(
                !AutofillPolicy.matchesOrigin(emptyList(), "com.example.bank", "Bank", null, "com.example.bank2"),
                "a different package must not match"
            )
        }

        Check.test("autofill matches web domains, subdomains and www variants of saved URLs") {
            Check.truth(
                AutofillPolicy.matchesOrigin(listOf("https://www.example.com/login"), null, "", "example.com", null),
                "www URL matches bare domain"
            )
            Check.truth(
                AutofillPolicy.matchesOrigin(listOf("https://example.com"), null, "", "accounts.example.com", null),
                "subdomain request matches parent domain"
            )
            Check.truth(
                AutofillPolicy.matchesOrigin(listOf("example.com"), null, "", "https://www.example.com:8443/x", null),
                "saved bare host matches full URL request"
            )
            Check.truth(
                !AutofillPolicy.matchesOrigin(listOf("https://example.com"), null, "", "example.com.evil.net", null),
                "look-alike suffix must not match"
            )
            Check.truth(
                !AutofillPolicy.matchesOrigin(listOf("https://example.com"), null, "", "notexample.com", null),
                "prefix collision must not match"
            )
        }

        Check.test("autofill never matches without a request origin") {
            Check.truth(
                !AutofillPolicy.matchesOrigin(listOf("https://example.com"), null, "Example", null, null),
                "no origin -> no offer"
            )
            Check.truth(
                !AutofillPolicy.matchesOrigin(emptyList(), null, "", "example.com", null),
                "login with no URLs/packages never matches"
            )
        }

        Check.test("host normalisation strips scheme, path, port, www and case") {
            Check.eq("example.com", AutofillPolicy.normaliseHost("HTTPS://WWW.Example.com:443/path?x=1#f"))
            Check.eq("sub.example.org", AutofillPolicy.normaliseHost("androidapp://sub.example.org"))
            Check.truth(AutofillPolicy.normaliseHost("   ") == null, "blank host is null")
            Check.truth(AutofillPolicy.normaliseHost(null) == null, "null host is null")
        }
    }
}
