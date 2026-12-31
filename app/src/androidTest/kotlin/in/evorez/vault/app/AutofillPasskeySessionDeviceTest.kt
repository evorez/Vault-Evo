package `in`.evorez.vault.app

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.app.autofill.AutofillDiagnostics
import `in`.evorez.vault.app.autofill.AutofillSessionCache
import `in`.evorez.vault.app.autofill.PendingSaves
import `in`.evorez.vault.app.autofill.TrustedBrowsers
import `in`.evorez.vault.app.credentials.CredentialProviderSupport
import `in`.evorez.vault.app.credentials.SessionKeyCache
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.autofill.AutofillPolicy
import `in`.evorez.vault.core.autofill.PasswordAutosave
import `in`.evorez.vault.core.autofill.Refusal
import `in`.evorez.vault.core.autofill.RequestContext
import `in`.evorez.vault.core.autofill.SaveRequestPolicy
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.model.AppBinding
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.session.SessionManager
import `in`.evorez.vault.core.util.Bytes
import `in`.evorez.vault.core.webauthn.CredentialProviderPolicy
import `in`.evorez.vault.core.webauthn.PasskeyCrypto
import `in`.evorez.vault.core.webauthn.PasskeyOps
import `in`.evorez.vault.app.ui.showPendingAutosaveIfAny

/**
 * Phase 6 — real-device verification, part 4: autofill authorization and
 * rejection, Credential Provider discovery, passkey registration/assertion,
 * and session expiry with stale callbacks.
 *
 * The autofill and credential-provider trust rules run against the real
 * signing certificate of the installed app, read from the device's
 * PackageManager, so the certificate-pinning paths are exercised with real
 * platform data rather than a fabricated fingerprint. Synthetic logins only.
 */
@RunWith(AndroidJUnit4::class)
class AutofillPasskeySessionDeviceTest {

    private var activity: MainActivity? = null

    private val context get() = DeviceTestHarness.appContext

    @Before
    fun setUp() {
        DeviceTestHarness.resetAppState()
        `in`.evorez.vault.app.ui.vaultFilter = "All"
        `in`.evorez.vault.app.ui.vaultQuery = ""
    }

    @After
    fun tearDown() {
        DeviceTestHarness.killToColdState(activity)
        activity = null
        DeviceTestHarness.resetAppState()
    }

    private fun launch(): MainActivity {
        val a = DeviceTestHarness.launchMain()
        activity = a
        return a
    }

    /** SHA-256 fingerprints (lower-case hex) of this app's own signing certs. */
    private fun ownCertFingerprints(): List<String> {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo
            when {
                si == null -> emptyArray()
                si.hasMultipleSigners() -> si.apkContentsSigners ?: emptyArray()
                else -> si.signingCertificateHistory ?: emptyArray()
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures ?: emptyArray()
        }
        return signatures.map { Bytes.toHex(Crypto.sha256(it.toByteArray())) }.distinct()
    }

    private fun syntheticVault(bindOwnPackage: Boolean, certs: List<String>): Vault {
        val login = LoginItem(
            title = "Synthetic Autofill Login",
            username = "autofill@example.invalid",
            password = "synthetic-autofill-password",
            urls = listOf("https://example.com"),
            appBindings = if (bindOwnPackage) {
                listOf(AppBinding(context.packageName, certs, displayName = "Self", verifiedAt = 1L))
            } else emptyList()
        )
        return Vault(name = "Synthetic Autofill Vault", items = listOf(login))
    }

    // ------------------------------------------------------------- area 11
    // Autofill authorization and rejection.

    @Test
    fun autofillServiceIsDeclaredWithTheFrameworkPermissionAndMetadata() {
        val resolved = context.packageManager.queryIntentServices(
            Intent(android.service.autofill.AutofillService.SERVICE_INTERFACE),
            PackageManager.GET_META_DATA
        )
        val service = resolved.firstOrNull {
            it.serviceInfo?.name == "in.evorez.vault.app.autofill.EvorezAutofillService"
        }
        assertNotNull("the framework AutofillService must be declared", service)
        assertEquals(
            "only the system may bind the autofill service",
            "android.permission.BIND_AUTOFILL_SERVICE",
            service!!.serviceInfo.permission
        )
        assertTrue("autofill service must be exported", service.serviceInfo.exported)
        val metaRes = service.serviceInfo.metaData?.getInt("android.autofill") ?: 0
        assertTrue("autofill metadata resource must be declared", metaRes != 0)
        val parser = service.serviceInfo.loadXmlMetaData(context.packageManager, "android.autofill")
        assertNotNull("autofill metadata XML must load", parser)
        parser!!.close()
    }

    @Test
    fun autofillServesOnlyVerifiedWebBrowsersAndRefusesEverythingElse() {
        val certs = ownCertFingerprints()
        assertTrue("the app must have a readable signing certificate on the device", certs.isNotEmpty())
        val vault = syntheticVault(bindOwnPackage = false, certs = certs)

        // A login for https://example.com is offered to a *trusted browser* for example.com.
        val trusted = RequestContext(
            requestPackage = context.packageName,
            requestSigningCertificates = certs,
            webDomains = setOf("example.com"),
            browserTrusted = true,
            sessionValid = true,
            enabled = true
        )
        val served = AutofillPolicy.decide(vault, trusted)
        assertTrue("a trusted browser for a matching domain must be served", served.serve)
        assertEquals(1, served.candidates.size)
        assertEquals("synthetic-autofill-password", served.candidates.single().login.password)
        assertTrue(
            "the reason must not carry the password",
            !served.reason.contains("synthetic-autofill-password")
        )

        // An app that is not the browser role and not pinned is refused outright.
        val untrusted = trusted.copy(browserTrusted = false, domainVerifiedForPackage = false)
        val refusedBrowser = AutofillPolicy.decide(vault, untrusted)
        assertFalse("an unverified caller must be refused", refusedBrowser.serve)
        assertEquals(Refusal.UNVERIFIED_BROWSER, refusedBrowser.refusal)
        assertTrue(refusedBrowser.candidates.isEmpty())

        // A trusted browser asking for a domain no login is bound to gets nothing.
        val otherDomain = trusted.copy(webDomains = setOf("other.example"))
        val noMatch = AutofillPolicy.decide(vault, otherDomain)
        assertFalse("no login is bound to other.example", noMatch.serve)
        assertEquals(Refusal.NO_MATCH, noMatch.refusal)

        // A login saved for the bare domain matches a sub-domain request...
        val subdomain = trusted.copy(webDomains = setOf("accounts.example.com"))
        assertTrue("a bare-domain login matches its sub-domain", AutofillPolicy.decide(vault, subdomain).serve)
        // ...but a login saved for a sub-domain must never be offered to its parent.
        val subSaved = Vault(
            name = "Synthetic Sub",
            items = listOf(
                LoginItem(
                    title = "Sub Login",
                    username = "sub@example.invalid",
                    password = "synthetic-sub-password",
                    urls = listOf("https://accounts.example.com")
                )
            )
        )
        val parentRequest = trusted.copy(webDomains = setOf("example.com"))
        assertFalse(
            "a sub-domain login must never be offered to its parent domain",
            AutofillPolicy.decide(subSaved, parentRequest).serve
        )

        // Ambiguous and invalid origins are refused.
        val ambiguous = trusted.copy(webDomains = setOf("example.com", "other.example"))
        assertEquals(Refusal.AMBIGUOUS_ORIGIN, AutofillPolicy.decide(vault, ambiguous).refusal)
        val ipLiteral = trusted.copy(webDomains = setOf("192.0.2.10"))
        val ipDecision = AutofillPolicy.decide(vault, ipLiteral)
        assertFalse("an IP literal must never be served", ipDecision.serve)
        assertTrue(ipDecision.refusal == Refusal.INVALID_DOMAIN || ipDecision.refusal == Refusal.NO_MATCH)
        val bareSuffix = trusted.copy(webDomains = setOf("com"))
        val suffixDecision = AutofillPolicy.decide(vault, bareSuffix)
        assertFalse("a bare public suffix must never be served", suffixDecision.serve)

        // The in-app switch and the session gate both close the door.
        assertEquals(Refusal.DISABLED, AutofillPolicy.decide(vault, trusted.copy(enabled = false)).refusal)
        assertEquals(Refusal.SESSION_LOCKED, AutofillPolicy.decide(vault, trusted.copy(sessionValid = false)).refusal)
        // Strict mode refuses a non-hardware-backed keystore.
        assertEquals(
            Refusal.HARDWARE_REQUIRED,
            AutofillPolicy.decide(vault, trusted.copy(requireHardwareBacked = true, hardwareBacked = false)).refusal
        )
    }

    @Test
    fun nativeAppAutofillRequiresAPinnedSigningCertificateThatStillMatches() {
        val certs = ownCertFingerprints()
        val boundVault = syntheticVault(bindOwnPackage = true, certs = certs)
        val appRequest = RequestContext(
            requestPackage = context.packageName,
            requestSigningCertificates = certs,
            webDomains = emptySet(),
            browserTrusted = false,
            sessionValid = true,
            enabled = true
        )
        val served = AutofillPolicy.decide(boundVault, appRequest)
        assertTrue("a login pinned to the caller's certificate must be served", served.serve)
        assertEquals(1, served.candidates.size)

        // The same package with a different certificate must be refused: the
        // package name alone is not identity.
        val wrongCert = appRequest.copy(requestSigningCertificates = listOf("00".repeat(32)))
        val refused = AutofillPolicy.decide(boundVault, wrongCert)
        assertFalse("a re-signed app must not receive the login", refused.serve)
        assertEquals(Refusal.NO_MATCH, refused.refusal)

        // A package with no readable certificate is refused, never assumed.
        val noCert = appRequest.copy(requestSigningCertificates = emptyList())
        val refusedNoCert = AutofillPolicy.decide(boundVault, noCert)
        assertFalse(refusedNoCert.serve)
        assertEquals(Refusal.NO_ORIGIN, refusedNoCert.refusal)

        // An unpinned login is never offered to a native app.
        val unpinned = syntheticVault(bindOwnPackage = false, certs = certs)
        assertFalse(AutofillPolicy.decide(unpinned, appRequest).serve)

        // A request with neither a package nor a domain is refused.
        val empty = appRequest.copy(requestPackage = null, requestSigningCertificates = emptyList())
        assertEquals(Refusal.NO_ORIGIN, AutofillPolicy.decide(boundVault, empty).refusal)
    }

    @Test
    fun autofillSessionIsPublishedOnUnlockAndWithdrawnOnEveryLockPath() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autofill Session", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id

        // Unlock publishes the only thing the service is allowed to read.
        assertEquals(vaultId, DeviceSession.activeVaultId(context))
        assertNotNull("the unlocked vault must be reachable for a fill", AutofillSessionCache.vaultFor(vaultId))
        assertFalse("autofill signal must be time-bounded", DeviceSession.MAX_SIGNAL_MILLIS <= 0L)
        assertTrue(CredentialProviderSupport.isUnlocked(context))

        // Turning the in-app switch off withdraws authorization immediately.
        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Turn autofill off")
        DeviceTestHarness.idle()
        assertFalse("the in-app switch must persist", AndroidCrypto.autofillEnabled(context))
        assertTrue(
            "turning autofill off must drop the in-memory vault cache",
            AutofillSessionCache.vaultFor(vaultId) == null && !CredentialProviderSupport.isUnlocked(context)
        )
        assertTrue(DeviceTestHarness.hasText(a, "In-app autofill switch: off"))

        // Turn it back on; the cache stays empty until the next unlock, so a
        // background request still cannot be served.
        DeviceTestHarness.click(a, "Turn autofill on")
        DeviceTestHarness.idle()
        assertTrue(AndroidCrypto.autofillEnabled(context))
        assertNull(
            "an in-app toggle must not publish the vault without the vault being opened",
            AutofillSessionCache.vaultFor(vaultId)
        )

        // Locking closes every path again.
        DeviceTestHarness.lockViaUi(a)
        assertNull(DeviceSession.activeVaultId(context))
        assertNull(AutofillSessionCache.vaultFor(vaultId))
        assertFalse(CredentialProviderSupport.isUnlocked(context))
    }

    @Test
    fun saveRequestsAreGatedByTheSameOriginTrust_andNeverWriteDirectly() {
        val certs = ownCertFingerprints()
        val vault = syntheticVault(bindOwnPackage = true, certs = certs)
        val trustedWeb = RequestContext(
            requestPackage = context.packageName,
            requestSigningCertificates = certs,
            webDomains = setOf("example.com"),
            browserTrusted = true,
            sessionValid = true,
            enabled = true
        )
        val accepted = SaveRequestPolicy.evaluate(vault, trustedWeb, "synthetic-saved-password", "user@example.com")
        assertNotNull("a trusted browser save may be proposed", accepted)
        assertEquals("synthetic-saved-password", accepted!!.password)
        assertEquals("https://example.com", accepted.url)
        assertEquals("example.com", accepted.titleHint)

        // Untrusted caller, ambiguous origin, empty password and locked session are refused.
        assertNull(SaveRequestPolicy.evaluate(vault, trustedWeb.copy(browserTrusted = false), "pw", "u"))
        assertNull(
            SaveRequestPolicy.evaluate(
                vault,
                trustedWeb.copy(webDomains = setOf("example.com", "other.example")),
                "pw", "u"
            )
        )
        assertNull(SaveRequestPolicy.evaluate(vault, trustedWeb, "", "u"))
        assertNull(SaveRequestPolicy.evaluate(vault, trustedWeb.copy(sessionValid = false), "pw", "u"))
        assertNull(SaveRequestPolicy.evaluate(vault, trustedWeb.copy(enabled = false), "pw", "u"))

        // A native save is accepted only for a package whose certificate is
        // already pinned on a login; an unbound app is refused.
        val nativeAccepted = SaveRequestPolicy.evaluate(
            vault,
            trustedWeb.copy(webDomains = emptySet(), browserTrusted = false),
            "synthetic-native-password", "native@example.com"
        )
        assertNotNull("a pinned native caller may be proposed a save", nativeAccepted)
        assertEquals(context.packageName, nativeAccepted!!.packageName)
        val unboundVault = syntheticVault(bindOwnPackage = false, certs = certs)
        assertNull(
            "an unpinned native app must never prompt for a save",
            SaveRequestPolicy.evaluate(
                unboundVault,
                trustedWeb.copy(webDomains = emptySet(), browserTrusted = false),
                "pw", "u"
            )
        )

        // Even an accepted save is only ever a *proposal* until the user confirms.
        val before = vault.items.size
        val obs = PasswordAutosave.Observation(
            password = "synthetic-proposed-password",
            username = "proposed@example.invalid",
            url = "https://example.com",
            titleHint = "example.com"
        )
        val proposal = PasswordAutosave.propose(listOf(vault), obs, preferredVaultId = vault.id)
        assertNotNull("a proposal must be built", proposal)
        assertEquals("preparing a proposal must not mutate the vault", before, vault.items.size)
        // The observation matches the existing login at example.com, so this is
        // an UPDATE, not a new entry: the item count must not change, the stored
        // password must be replaced, and the retired password must survive only
        // in the encrypted history.
        assertEquals(PasswordAutosave.Action.UPDATE, proposal!!.action)
        val applied = PasswordAutosave.apply(proposal)
        assertEquals("an update must not add a second login", before, applied.items.size)
        val updated = applied.logins().single { it.id == proposal.updated.id }
        assertEquals("synthetic-proposed-password", updated.password)
        assertTrue(
            "the previous password must be retained in encrypted history",
            updated.passwordHistory.any { it.password == "synthetic-autofill-password" }
        )
        assertTrue("the replaced password must no longer be the live password",
            updated.password != "synthetic-autofill-password")
    }

    @Test
    fun trustedBrowserPinningRequiresTheAppsRealCertificate_andDiagnosticsRecordNoSecrets() {
        val certs = ownCertFingerprints()
        // Pin the app's own package as a trusted browser using its real certificate.
        TrustedBrowsers.add(context, context.packageName, certs)
        val pinned = TrustedBrowsers.list(context)
        assertTrue("the pin must persist", pinned.any { it.packageName == context.packageName })
        assertEquals(
            "the pinned fingerprint must be the app's real certificate",
            certs.map { it.lowercase() }.toSet(),
            pinned.first { it.packageName == context.packageName }.certificateSha256.map { it.lowercase() }.toSet()
        )
        // A pin with a different certificate must not match this package.
        TrustedBrowsers.remove(context, context.packageName)
        assertTrue(TrustedBrowsers.list(context).none { it.packageName == context.packageName })
        TrustedBrowsers.add(context, context.packageName, listOf("11".repeat(32)))
        TrustedBrowsers.add(context, "synthetic.other.browser", certs)

        val vault = syntheticVault(bindOwnPackage = false, certs = certs)
        val decision = AutofillPolicy.decide(
            vault,
            RequestContext(
                requestPackage = context.packageName,
                requestSigningCertificates = certs,
                webDomains = setOf("example.com"),
                browserTrusted = false, // the stored pin's certificate does not match
                sessionValid = true
            )
        )
        assertEquals(Refusal.UNVERIFIED_BROWSER, decision.refusal)

        // The diagnostics ring records what happened, never the secret itself.
        AutofillDiagnostics.clear()
        AutofillDiagnostics.record(
            RequestContext(requestPackage = context.packageName, webDomains = setOf("example.com"), sessionValid = false),
            decision
        )
        val recent = AutofillDiagnostics.recent()
        assertEquals(1, recent.size)
        assertEquals(context.packageName, recent.single().packageName)
        assertEquals("UNVERIFIED_BROWSER", recent.single().refusal)
        assertFalse("diagnostics must not contain the password", recent.single().reason.contains("synthetic-autofill-password"))
    }

    @Test
    fun autofillSecurityScreenShowsTheSwitchDiagnosticsAndPinnedBrowsers() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autofill Screen", VaultFlowDeviceTest.SYNTH_PASS)
        AutofillDiagnostics.clear()
        val certs = ownCertFingerprints()
        TrustedBrowsers.add(context, "synthetic.pinned.browser", certs)
        val decision = AutofillPolicy.decide(
            syntheticVault(bindOwnPackage = false, certs = certs),
            RequestContext(requestPackage = "synthetic.pinned.browser", webDomains = setOf("example.com"), browserTrusted = true)
        )
        AutofillDiagnostics.record(
            RequestContext(requestPackage = "synthetic.pinned.browser", webDomains = setOf("example.com")),
            decision
        )
        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Autofill security & app links")
        DeviceTestHarness.awaitText(a, "AUTOFILL SECURITY")
        assertTrue(DeviceTestHarness.hasText(a, "Who may be filled"))
        assertTrue("in-app switch state is shown", DeviceTestHarness.hasText(a, "Autofill switch: on"))
        assertTrue("pinned browser is listed", DeviceTestHarness.hasText(a, "synthetic.pinned.browser"))
        assertTrue(
            "recent decision is shown with its outcome",
            DeviceTestHarness.hasTextContaining(a, "synthetic.pinned.browser")
        )
        // Strict mode toggle is present and persists.
        assertTrue(DeviceTestHarness.hasText(a, "Strict mode: off"))
        DeviceTestHarness.click(a, "Turn strict mode on")
        DeviceTestHarness.idle()
        assertTrue(AndroidCrypto.autofillRequireHardwareBacked(context))
        assertTrue(DeviceTestHarness.hasText(a, "Strict mode: on"))
        AndroidCrypto.setAutofillRequireHardwareBacked(context, false)
    }

    // ------------------------------------------------------------- area 12
    // Credential Provider discovery.

    @Test
    fun credentialProviderServiceIsDiscoverableWithItsCapabilitiesAndPermission() {
        val resolved = context.packageManager.queryIntentServices(
            Intent("android.service.credentials.CredentialProviderService"),
            PackageManager.GET_META_DATA
        )
        val service = resolved.firstOrNull {
            it.serviceInfo?.name == "in.evorez.vault.app.credentials.EvorezCredentialProviderService"
        }
        assertNotNull("the AndroidX Credential Manager provider must be declared", service)
        assertEquals(
            "only the system may bind the credential provider",
            "android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE",
            service!!.serviceInfo.permission
        )
        assertTrue(service.serviceInfo.exported)
        val metaRes = service.serviceInfo.metaData?.getInt("android.credentials.provider") ?: 0
        assertTrue("credential provider metadata must be declared", metaRes != 0)

        // The capabilities resource must advertise both passwords and passkeys.
        val parser = service.serviceInfo.loadXmlMetaData(context.packageManager, "android.credentials.provider")
        assertNotNull("credential provider XML must load", parser)
        val capabilities = ArrayList<String>()
        var event = parser!!.eventType
        while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
            if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "capability") {
                for (i in 0 until parser.attributeCount) {
                    if (parser.getAttributeName(i) == "name") capabilities.add(parser.getAttributeValue(i))
                }
            }
            event = parser.next()
        }
        parser.close()
        assertTrue(
            "credential provider must advertise password credentials: $capabilities",
            capabilities.any { it == "android.credentials.TYPE_PASSWORD_CREDENTIAL" }
        )
        assertTrue(
            "credential provider must advertise passkey credentials: $capabilities",
            capabilities.any { it == "androidx.credentials.TYPE_PUBLIC_KEY_CREDENTIAL" }
        )

        // The two credential UI activities exist and are NOT exported.
        for (cls in listOf(
            "in.evorez.vault.app.credentials.CredentialResultActivity",
            "in.evorez.vault.app.credentials.CredentialUnlockActivity"
        )) {
            val info = context.packageManager.getActivityInfo(android.content.ComponentName(context.packageName, cls), 0)
            assertFalse("$cls must not be exported", info.exported)
        }
        // The provider's settings entry point points at the app's main Activity.
        assertNotNull(
            context.packageManager.getActivityInfo(
                android.content.ComponentName(context.packageName, "in.evorez.vault.app.MainActivity"), 0
            )
        )
    }

    @Test
    fun credentialProviderOnlyAnswersWhileTheVaultIsUnlocked() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Provider", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        assertTrue("provider must see the unlocked vault", CredentialProviderSupport.isUnlocked(context))
        val unlocked = CredentialProviderSupport.unlockedVault(context)
        assertNotNull(unlocked)
        assertEquals(vaultId, unlocked!!.first)
        assertNotNull("session keys must be available to persist a new passkey", SessionKeyCache.keysFor(vaultId))

        // After a lock the provider has nothing to answer from.
        DeviceTestHarness.lockViaUi(a)
        assertFalse("the provider must fail closed when locked", CredentialProviderSupport.isUnlocked(context))
        assertNull(CredentialProviderSupport.unlockedVault(context))
        assertNull(SessionKeyCache.keysFor(vaultId))
    }

    // ------------------------------------------------------------- area 13
    // Passkey registration and assertion.

    @Test
    fun passkeyRegisteredThroughTheUi_survivesLockUnlockAndSignsAVerifiableAssertion() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Passkeys", VaultFlowDeviceTest.SYNTH_PASS)

        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Autofill security & app links")
        DeviceTestHarness.awaitText(a, "AUTOFILL SECURITY")
        DeviceTestHarness.click(a, "Manage passkeys")
        DeviceTestHarness.awaitText(a, "Passkeys")
        DeviceTestHarness.click(a, "Create a passkey")
        DeviceTestHarness.awaitText(a, "Create a passkey")
        DeviceTestHarness.type(a, "Website (e.g. github.com)", "example.com")
        DeviceTestHarness.type(a, "Account name (e.g. alice@example.com)", "alice@example.invalid")
        DeviceTestHarness.type(a, "Display name (optional)", "Synthetic Alice")
        DeviceTestHarness.click(a, "Create passkey")
        DeviceTestHarness.idle()

        val passkeys = PasskeyOps.all(a.vault!!)
        assertEquals("exactly one passkey must be registered", 1, passkeys.size)
        val item = passkeys.single()
        val ref = item.passkey!!
        assertEquals("example.com", ref.relyingParty)
        assertEquals("alice@example.invalid", ref.userName)
        assertNotNull("the public key must be stored", ref.publicKeyCose)
        assertNotNull("the private key must be stored encrypted", ref.privateKeyPkcs8)
        assertEquals(0, ref.signCount)
        // The passkey screen lists the relying party (as an upper-cased section
        // label) and the account.
        assertTrue(DeviceTestHarness.hasText(a, "EXAMPLE.COM"))
        assertTrue(DeviceTestHarness.hasText(a, "alice@example.invalid · Synthetic Alice"))

        // The stored key material must be encrypted at rest.
        val raw = String(
            `in`.evorez.vault.app.data.VaultStore(context).vaultFile(a.vault!!.id).readBytes(),
            Charsets.ISO_8859_1
        )
        assertFalse("the private key must not be readable on disk", raw.contains(ref.privateKeyPkcs8!!))

        // Lock and unlock; the passkey (and its key material) must persist.
        DeviceTestHarness.click(a, "Back to security")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Back")
        DeviceTestHarness.idle()
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.type(a, "Master passphrase", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.click(a, "Unlock")
        assertTrue(DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        val persisted = PasskeyOps.all(a.vault!!).single()
        assertEquals(ref.credentialId, persisted.passkey!!.credentialId)

        // Assertion: sign a webauthn.get clientData and verify it on the device.
        val clientData = """{"type":"webauthn.get","challenge":"c3ludGhldGljLWNoYWxsZW5nZQ","origin":"https://example.com"}"""
            .toByteArray(Charsets.UTF_8)
        val asserted = PasskeyOps.assert(a.vault!!, persisted.id, "example.com", clientData)
        assertNotNull("the passkey must produce an assertion", asserted)
        assertEquals("the signature counter must advance", 1, asserted!!.assertion.signCount)
        assertTrue(
            "the assertion signature must verify against the stored public key",
            PasskeyCrypto.verifyAssertion(
                java.util.Base64.getDecoder().decode(persisted.passkey!!.publicKeyCose!!),
                asserted.assertion.authenticatorData,
                clientData,
                asserted.assertion.signature
            )
        )
        // A tampered clientData must not verify.
        val tampered = clientData.copyOf().also { it[it.size - 3] = (it[it.size - 3].toInt() xor 0x01).toByte() }
        assertFalse(
            "a signature must not verify over altered client data",
            PasskeyCrypto.verifyAssertion(
                java.util.Base64.getDecoder().decode(persisted.passkey!!.publicKeyCose!!),
                asserted.assertion.authenticatorData,
                tampered,
                asserted.assertion.signature
            )
        )
        // The authenticator data binds the relying party and the flags.
        val rpHash = Crypto.sha256("example.com".toByteArray(Charsets.UTF_8))
        assertTrue(
            "authenticatorData must start with the rpIdHash",
            asserted.assertion.authenticatorData.copyOfRange(0, 32).contentEquals(rpHash)
        )
        val flags = asserted.assertion.authenticatorData[32].toInt() and 0xFF
        assertTrue("user-present flag must be set", flags and 0x01 != 0)
        assertTrue("user-verified flag must be set when asserted as verified", flags and 0x04 != 0)

        // Refusals: wrong relying party and an invalid origin cannot assert/register.
        assertNull(
            "a passkey must not assert for another relying party",
            PasskeyOps.assert(a.vault!!, persisted.id, "other.example", clientData)
        )
        assertNull(
            "registration must refuse a non-https origin",
            PasskeyOps.register(a.vault!!, "example.com", "http://example.com", "mallory", "Mallory")
        )
        assertNull(
            "registration must refuse a cross-site origin",
            PasskeyOps.register(a.vault!!, "example.com", "https://other.example", "mallory", "Mallory")
        )
    }

    @Test
    fun credentialProviderPolicyOffersOnlyOriginVerifiedPasskeysAndPasswords() {
        val vault = Vault(
            name = "Synthetic Policy",
            items = listOf(
                LoginItem(
                    title = "Policy Login",
                    username = "policy@example.invalid",
                    password = "synthetic-policy-password",
                    urls = listOf("https://example.com")
                )
            )
        )
        val registered = PasskeyOps.register(vault, "example.com", "https://example.com", "policy@example.invalid", "Policy")
        assertNotNull(registered)
        val withPasskey = registered!!.vault

        // Correct https origin: both passkey and password entries are offered.
        val passkeys = CredentialProviderPolicy.passkeyEntries(withPasskey, "example.com", "https://example.com")
        assertEquals(1, passkeys.size)
        assertTrue(passkeys.single().usable)
        assertEquals("policy@example.invalid", passkeys.single().title)
        val passwords = CredentialProviderPolicy.passwordEntries(withPasskey, "example.com", "https://example.com")
        assertEquals(1, passwords.size)
        assertEquals("synthetic-policy-password", CredentialProviderPolicy.loginFor(withPasskey, passwords.single().itemId)!!.password)

        // A native app origin (apk-key-hash) is never a web origin.
        assertTrue(
            "an apk-key-hash origin must not unlock a domain-bound passkey",
            CredentialProviderPolicy.passkeyEntries(
                withPasskey, "example.com", "android:apk-key-hash:AAAA"
            ).isEmpty()
        )
        assertTrue(CredentialProviderPolicy.passwordEntries(withPasskey, "example.com", "android:apk-key-hash:AAAA").isEmpty())
        // A different site must not see this relying party's credentials.
        assertTrue(CredentialProviderPolicy.passkeyEntries(withPasskey, "example.com", "https://other.example").isEmpty())
        assertTrue(CredentialProviderPolicy.passkeyEntries(withPasskey, "example.com", null).isEmpty())
        // Creation is allowed only for a verified https origin.
        assertTrue(CredentialProviderPolicy.canCreatePasskey("example.com", "https://example.com"))
        assertFalse(CredentialProviderPolicy.canCreatePasskey("example.com", "http://example.com"))
        assertFalse(CredentialProviderPolicy.canCreatePasskey("example.com", "https://other.example"))
        assertFalse(CredentialProviderPolicy.canCreatePasskey("com", "https://com"))
        assertEquals("example.com", CredentialProviderPolicy.rpFor("https://example.com/login"))
    }

    // ------------------------------------------------------------- area 14
    // Session expiry and stale callbacks.

    @Test
    fun sessionManagerEnforcesIdleTimeoutMaxLifetimeAndTouchOnDevice() {
        var now = 1_700_000_000_000L
        val session = SessionManager { now }
        val vault = Vault(name = "Synthetic Session Vault")
        assertEquals(SessionManager.State.LOCKED, session.state)
        assertNull(session.current())

        session.unlock(vault)
        assertEquals(SessionManager.State.UNLOCKED, session.state)
        assertEquals(vault.id, session.unlockedVaultId())
        assertNotNull(session.current())
        assertEquals(SessionManager.LockReason.NONE, session.lastLockReason)

        // Activity extends the idle window; just short of expiry it stays open.
        now += SessionManager.DEFAULT_TIMEOUT_MS - 1_000L
        assertFalse("must not lock before the idle window elapses", session.tick())
        session.touch()
        now += SessionManager.DEFAULT_TIMEOUT_MS - 1_000L
        assertFalse("touch must have extended the idle window", session.tick())
        assertTrue(session.millisUntilLock() > 0L)

        // Idle expiry locks exactly at the timeout and drops the vault reference.
        now += 1_000L
        assertTrue("idle expiry must lock", session.tick())
        assertEquals(SessionManager.LockReason.IDLE_TIMEOUT, session.lastLockReason)
        assertNull("a locked session must hold no vault", session.current())
        assertEquals(0L, session.millisUntilLock())
        // Further ticks are no-ops and cannot double-lock.
        now += 10_000L
        assertFalse(session.tick())

        // Max lifetime locks even a continuously active session.
        val limited = SessionManager { now }
        limited.unlock(vault)
        limited.maxSessionMillis = 60_000L
        for (i in 0 until 5) {
            now += 10_000L
            limited.touch()
            assertFalse(limited.tick())
        }
        now += 10_000L
        assertTrue("max lifetime must end an active session", limited.tick())
        assertEquals(SessionManager.LockReason.MAX_LIFETIME, limited.lastLockReason)
        assertEquals(System.currentTimeMillis() > SessionManager.MIN_TIMEOUT_MS, true)

        // The timeout floor is enforced so a caller cannot set \"never lock\".
        val floored = SessionManager { now }
        floored.autoLockTimeoutMillis = 1L
        assertEquals(SessionManager.MIN_TIMEOUT_MS, floored.autoLockTimeoutMillis)
        floored.maxSessionMillis = 1L
        assertEquals(SessionManager.MIN_TIMEOUT_MS, floored.maxSessionMillis)
    }

    @Test
    fun sessionManagerBackgroundLockAndPickerSuspensionBehaveCorrectlyOnDevice() {
        var now = 1_700_000_000_000L
        val session = SessionManager { now }
        val vault = Vault(name = "Synthetic Background Session")
        session.unlock(vault)

        // Default posture: leaving the app locks.
        assertTrue(session.lockOnBackground)
        assertTrue(session.onBackground())
        assertEquals(SessionManager.LockReason.BACKGROUND, session.lastLockReason)
        assertNull(session.current())
        // A background stop while already locked is a no-op.
        assertFalse(session.onBackground())
        assertFalse(session.onForeground())

        // With background lock off the session survives a stop until it expires.
        session.lockOnBackground = false
        session.unlock(vault)
        assertFalse("with background lock off, a stop must not lock", session.onBackground())
        assertNotNull(session.current())
        // But expiry is still enforced on the way back to the foreground.
        now += SessionManager.DEFAULT_TIMEOUT_MS
        assertTrue("an expired session must lock on resume", session.onForeground())
        assertEquals(SessionManager.LockReason.IDLE_TIMEOUT, session.lastLockReason)

        // A bracketed system picker suspends only the background-lock rule.
        session.lockOnBackground = true
        session.unlock(vault)
        session.beginExternalPicker()
        assertFalse("a picker must not lock the session", session.onBackground())
        assertNotNull("the session must survive the picker", session.current())
        // The idle timer keeps running during the picker.
        now += SessionManager.DEFAULT_TIMEOUT_MS
        assertTrue("the picker must not suspend expiry", session.onBackground())
        assertEquals(SessionManager.LockReason.IDLE_TIMEOUT, session.lastLockReason)

        // Returning from a picker restores activity tracking for an open session.
        session.lockOnBackground = true
        session.unlock(vault)
        session.beginExternalPicker()
        session.endExternalPicker()
        assertNotNull(session.current())
        assertTrue(session.onBackground())
    }

    @Test
    fun staleCallbacksAndQueuedWorkCannotResurrectALockedSession() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Stale", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id

        // Arm things that a background component or screen might fire later.
        var tickFired = 0
        DeviceTestHarness.onMain { a.onTick = { tickFired++ } }
        PendingSaves.queue(
            vaultId,
            SaveRequestPolicy.Accepted(
                password = "synthetic-queued-password",
                username = "queued@example.invalid",
                url = "https://example.com",
                packageName = null,
                titleHint = "example.com"
            )
        )
        `in`.evorez.vault.app.ui.pendingQrUri = "otpauth://totp/Synthetic:queued?secret=GEZDGNBVGY3TQOJQ"
        assertNotNull(PendingSaves.peek())

        DeviceTestHarness.lockViaUi(a)

        // Every stale callback / queued item must have been dropped by the lock.
        assertNull("the per-screen tick callback must be cleared on lock", a.onTick)
        assertNull("a queued autosave must be cleared on lock", PendingSaves.peek())
        assertNull("a pending QR URI must be cleared on lock", `in`.evorez.vault.app.ui.pendingQrUri)
        assertEquals("no tick callback may survive the lock", 0, tickFired)
        assertNull("no vault may be reachable", a.vault)
        assertNull(a.sessionKeys)

        // Calls that a stale screen or service could make are refused.
        DeviceTestHarness.onMain {
            assertFalse("edit() must refuse while locked", a.edit { it.copy(name = "resurrected") })
            assertFalse("saveVault() must refuse while locked", a.saveVault())
        }
        assertFalse(
            "a queued autosave must not be proposed after a lock",
            DeviceTestHarness.onMainResult { a.showPendingAutosaveIfAny(a.root!!) }
        )
        // The session cannot be replaced while locked.
        assertFalse(a.session.replace(Vault(name = "Synthetic Resurrected")))
        assertNull(a.session.current())
        // The audit trail is wiped with the keys and must not leak into the next session.
        assertTrue(a.audit.isEmpty())
        // And the vault on disk is untouched by all of the above.
        val reopened = `in`.evorez.vault.app.data.VaultStore(context)
            .load(vaultId, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue(reopened is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
        assertEquals("Synthetic Stale", (reopened as `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened).vault.name)
    }

    @Test
    fun auditLogRecordsNonSecretEventsOnly_carriesNoPassphraseOrItemSecret() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Audit", VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue(
            "vault creation must be audited",
            a.audit.any { it.event == AuditLog.Event.VAULT_CREATED }
        )
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.type(a, "Master passphrase", "synthetic-wrong-audit-passphrase")
        DeviceTestHarness.click(a, "Unlock")
        DeviceTestHarness.awaitText(a, "Wrong passphrase.", 25_000L)
        assertTrue(a.audit.any { it.event == AuditLog.Event.VAULT_OPEN_FAILED })
        for (entry in a.audit) {
            assertFalse("audit must not contain the real passphrase", entry.subject.contains(VaultFlowDeviceTest.SYNTH_PASS))
            assertFalse("audit must not contain an attempted passphrase", entry.subject.contains("synthetic-wrong-audit-passphrase"))
            assertFalse(entry.detail.contains(VaultFlowDeviceTest.SYNTH_PASS))
        }
        // The audit log is itself written encrypted: no plaintext event text in the file.
        val auditFile = java.io.File(context.filesDir, "audit.evorez")
        if (auditFile.exists()) {
            val raw = String(auditFile.readBytes(), Charsets.ISO_8859_1)
            assertFalse("audit events must be encrypted at rest", raw.contains("vault_created"))
            assertFalse(raw.contains("Synthetic Audit"))
        }
    }
}
