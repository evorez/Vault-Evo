package `in`.evorez.vault.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.webauthn.PasskeyOps

/**
 * On-device instrumentation tests (Phase 5).
 *
 * These run on a real Android device / emulator and exercise integration points
 * the JVM host suite cannot: manifest wiring of the services, the Keystore /
 * JCA provider, and the passkey signature path on the device's provider.
 *
 * They are compiled in CI (assembleDebugAndroidTest) so they cannot rot; they
 * run wherever an emulator is attached (`connectedDebugAndroidTest`).
 */
@RunWith(AndroidJUnit4::class)
class AppInstrumentedTests {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun autofillServiceIsDeclared() {
        val pm = context.packageManager
        val intent = android.content.Intent(android.service.autofill.AutofillService.SERVICE_INTERFACE)
            .setPackage(context.packageName)
        // The platform queries autofill services by action alone (no
        // CATEGORY_DEFAULT), so MATCH_DEFAULT_ONLY would never match a real
        // AutofillService declaration.
        val resolved = pm.queryIntentServices(intent, 0)
        assertTrue("AutofillService should be declared", resolved.any { it.serviceInfo.name.endsWith("EvorezAutofillService") })
    }

    @Test
    fun passkeyAssertionIsVerifiableOnDevice() {
        val vault = Vault(name = "Instrumented")
        val registered = PasskeyOps.register(
            vault = vault,
            rp = "example.com",
            origin = "https://example.com",
            userName = "alice@example.com",
            userDisplayName = "Alice"
        )
        assertNotNull("passkey registration failed on device", registered)
        val clientData = """{"type":"webauthn.get","challenge":"AAAA","origin":"https://example.com"}""".toByteArray()
        val asserted = PasskeyOps.assert(registered!!.vault, registered.item.id, "example.com", clientData)
        assertNotNull("assertion failed on device", asserted)
        val ref = registered.item.passkey!!
        assertTrue(
            "signature does not verify on device",
            `in`.evorez.vault.core.webauthn.PasskeyCrypto.verifyAssertion(
                java.util.Base64.getDecoder().decode(ref.publicKeyCose!!),
                asserted!!.assertion.authenticatorData,
                clientData,
                asserted.assertion.signature
            )
        )
    }

    @Test
    fun loginItemRoundTripsThroughVaultCodec() {
        val vault = Vault(name = "RT", items = listOf(LoginItem(title = "A", username = "u", password = "p")))
        val sealed = `in`.evorez.vault.core.format.VaultCodec.seal(vault, "correct horse battery staple".toCharArray(), null, 100_000)
        val opened = `in`.evorez.vault.core.format.VaultCodec.open(sealed, "correct horse battery staple".toCharArray(), null)
        assertTrue("vault should open on device", opened is `in`.evorez.vault.core.format.VaultCodec.OpenResult.Success)
    }
}
