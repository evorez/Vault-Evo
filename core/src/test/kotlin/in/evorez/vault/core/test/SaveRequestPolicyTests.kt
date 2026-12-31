package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.autofill.RequestContext
import `in`.evorez.vault.core.autofill.SaveRequestPolicy
import `in`.evorez.vault.core.model.AppBinding
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault

/**
 * Save-request trust gate (Phase 3C).
 *
 * `onSaveRequest` must never write straight to the vault, and must never offer
 * to save a credential from an untrusted origin. These pin the same origin
 * rules as fill: trusted browser / verified domain owner for web, and a pinned
 * signature-verified app binding for native apps.
 */
object SaveRequestPolicyTests {

    private val certA = "AA".repeat(32)
    private val certB = "BB".repeat(32)

    private fun boundVault() = Vault(
        id = "v1", name = "V",
        items = listOf(
            LoginItem(
                title = "Bank", username = "alice", password = "old",
                packageName = "com.bank.app",
                appBindings = listOf(AppBinding("com.bank.app", listOf(certA)))
            )
        )
    )

    private fun webCtx(
        domain: String = "github.com",
        browserTrusted: Boolean = true,
        verified: Boolean = false,
        enabled: Boolean = true,
        sessionValid: Boolean = true
    ) = RequestContext(
        webDomains = setOf(domain), browserTrusted = browserTrusted,
        domainVerifiedForPackage = verified, enabled = enabled, sessionValid = sessionValid
    )

    fun register() {

        Check.test("a trusted browser save on one domain is accepted") {
            val a = SaveRequestPolicy.evaluate(boundVault(), webCtx(), "new-pass", "alice")
            Check.truth(a != null)
            Check.eq("https://github.com", a!!.url)
            Check.eq("new-pass", a.password)
            Check.eq("github.com", a.titleHint)
            Check.truth(a.packageName == null)
        }

        Check.test("an untrusted app requesting a web save is refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                webCtx(browserTrusted = false, verified = false), "pw", "u") == null)
        }

        Check.test("the domain's verified owner may save even without the browser role") {
            val a = SaveRequestPolicy.evaluate(boundVault(),
                webCtx(browserTrusted = false, verified = true), "pw", "u")
            Check.truth(a != null)
            Check.eq("https://github.com", a!!.url)
        }

        Check.test("ambiguous, invalid or IP domains are refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(webDomains = setOf("a.com", "b.com"), browserTrusted = true),
                "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                webCtx(domain = "127.0.0.1"), "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                webCtx(domain = "co.uk"), "pw", "u") == null)
        }

        Check.test("disabled, locked, hardware-strict or empty-password saves are refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(), webCtx(enabled = false), "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(), webCtx(sessionValid = false), "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                webCtx().copy(requireHardwareBacked = true, hardwareBacked = false), "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(), webCtx(), "", "u") == null)
        }

        Check.test("a native app save is accepted only when its binding verifies") {
            val ok = SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(requestPackage = "com.bank.app", requestSigningCertificates = listOf(certA)),
                "new-bank-pass", "alice")
            Check.truth(ok != null)
            Check.eq("com.bank.app", ok!!.packageName)
            Check.truth(ok.url == null)
        }

        Check.test("a native app with a wrong certificate is refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(requestPackage = "com.bank.app", requestSigningCertificates = listOf(certB)),
                "pw", "u") == null)
        }

        Check.test("an unbound package is refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(requestPackage = "com.evil.app", requestSigningCertificates = listOf(certA)),
                "pw", "u") == null)
        }

        Check.test("a native save with no signing identity or no origin is refused") {
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(requestPackage = "com.bank.app"), "pw", "u") == null)
            Check.truth(SaveRequestPolicy.evaluate(boundVault(),
                RequestContext(), "pw", "u") == null)
        }
    }
}
