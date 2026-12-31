package `in`.evorez.vault.app

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import `in`.evorez.vault.app.qr.QrDecodeEngine
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.otp.AuthenticatorOps
import `in`.evorez.vault.core.qr.QrCode
import `in`.evorez.vault.core.qr.QrDecoder
import java.io.File
import java.io.FileOutputStream
import `in`.evorez.vault.app.ui.decodeQrFromImage
import `in`.evorez.vault.app.ui.onQrScanned
import `in`.evorez.vault.app.ui.showAuthenticator

/**
 * Phase 6 — real-device verification, part 3: QR image decoding through the
 * ZXing engine and authenticator persistence.
 *
 * The QR tests use synthetic `otpauth://` URIs only, rendered to a real PNG in
 * the app's cache directory and decoded through the same
 * [in`.evorez.vault.app.ui.decodeQrFromImage] path the app's "Import QR from
 * image" flow uses. In the Gradle/CI build that path is backed by ZXing, and
 * the tests assert that explicitly so a green run cannot be mistaken for the
 * pure-Kotlin stub.
 */
@RunWith(AndroidJUnit4::class)
class QrAuthenticatorDeviceTest {

    private var activity: MainActivity? = null

    @Before
    fun setUp() {
        DeviceTestHarness.resetAppState()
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

    // ------------------------------------------------------------- area 9
    // QR image decoding through ZXing.

    /** Renders [text] as a real QR PNG the way a camera or screenshot would. */
    private fun writeQrPng(text: String, scale: Int = 8, quiet: Int = 4): File {
        val matrix = QrCode.encode(text, QrCode.Ecc.M)
        val n = matrix.size
        val size = (n + 2 * quiet) * scale
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val pixels = IntArray(size * size) { Color.WHITE }
        for (y in 0 until n) for (x in 0 until n) {
            if (!matrix[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                val px = (x + quiet) * scale + dx
                val py = (y + quiet) * scale + dy
                pixels[py * size + px] = Color.BLACK
            }
        }
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
        val file = File(DeviceTestHarness.appContext.cacheDir, "synthetic-qr-${System.nanoTime()}.png")
        FileOutputStream(file).use { out ->
            assertTrue("PNG encode must succeed", bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
        }
        bitmap.recycle()
        return file
    }

    @Test
    fun deviceBuildLinksTheRealZxingDecodeEngine() {
        assertTrue("the device/Gradle build must link ZXing", QrDecodeEngine.isZxing)
        assertEquals("zxing-3.5.3", QrDecodeEngine.name)
    }

    @Test
    fun syntheticOtpAuthQrImageDecodesThroughZxingOnDevice() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic QR", VaultFlowDeviceTest.SYNTH_PASS)
        val uri = "otpauth://totp/Synthetic:alice?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=Synthetic"
        val png = writeQrPng(uri)
        try {
            // This is the exact call the app's "Import QR from image" result path makes.
            val decoded = DeviceTestHarness.onMainResult { a.decodeQrFromImage(Uri.fromFile(png)) }
            assertEquals("QR image must decode byte-for-byte", uri, decoded)
        } finally {
            png.delete()
        }
    }

    @Test
    fun qrDecodeSurvivesDifferentScalesAndQuietZonesOnDevice() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic QR Scales", VaultFlowDeviceTest.SYNTH_PASS)
        val uri = "otpauth://totp/Acme:bob?secret=KRSXG5CTMVRXEZLU&issuer=Acme&digits=8&period=60"
        for (scale in intArrayOf(4, 6, 8, 12)) {
            val png = writeQrPng(uri, scale, 4)
            try {
                val decoded = DeviceTestHarness.onMainResult { a.decodeQrFromImage(Uri.fromFile(png)) }
                assertEquals("scale $scale must decode", uri, decoded)
            } finally {
                png.delete()
            }
        }
    }

    @Test
    fun anImageWithNoQrCodeDecodesToNullAndAddsNothing() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic QR Empty", VaultFlowDeviceTest.SYNTH_PASS)
        val bitmap = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val file = File(DeviceTestHarness.appContext.cacheDir, "synthetic-blank-${System.nanoTime()}.png")
        FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        bitmap.recycle()
        try {
            val decoded = DeviceTestHarness.onMainResult { a.decodeQrFromImage(Uri.fromFile(file)) }
            assertNull("a blank image must not decode", decoded)
            assertEquals("nothing added", 0, a.vault!!.items.size)
        } finally {
            file.delete()
        }
    }

    @Test
    fun aNonOtpAuthQrIsRefusedAndDoesNotOpenTheAddScreen() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic QR Refuse", VaultFlowDeviceTest.SYNTH_PASS)
        val png = writeQrPng("https://example.invalid/not-an-otpauth-uri")
        try {
            val decoded = DeviceTestHarness.onMainResult { a.decodeQrFromImage(Uri.fromFile(png)) }
            assertEquals("https://example.invalid/not-an-otpauth-uri", decoded)
            // Feeding it to the router must refuse it and leave the vault untouched.
            DeviceTestHarness.onMain { a.onQrScanned(decoded!!) }
            DeviceTestHarness.idle()
            assertFalse(
                "a non-otpauth QR must not open the confirmation screen",
                DeviceTestHarness.hasText(a, "ADD AUTHENTICATOR ENTRY")
            )
            assertNull("no pending QR URI may be left behind", `in`.evorez.vault.app.ui.pendingQrUri)
            assertEquals(0, a.vault!!.items.size)
        } finally {
            png.delete()
        }
    }

    @Test
    fun theEngineBothImplementationsAgreeOnThisSyntheticSymbol() {
        // Cross-check the ZXing engine against the project's own decoder on the
        // same luminance frame: any disagreement would be a decoder regression.
        val uri = "otpauth://totp/Synthetic:carol?secret=GEZDGNBVGY3TQOJQ&issuer=Synthetic"
        val matrix = QrCode.encode(uri, QrCode.Ecc.M)
        val scale = 4
        val quiet = 4
        val n = matrix.size
        val w = (n + 2 * quiet) * scale
        val gray = IntArray(w * w) { 255 }
        for (y in 0 until n) for (x in 0 until n) {
            if (!matrix[x, y]) continue
            for (dy in 0 until scale) for (dx in 0 until scale) {
                gray[((y + quiet) * scale + dy) * w + (x + quiet) * scale + dx] = 0
            }
        }
        assertEquals(uri, QrDecodeEngine.decode(gray, w, w))
        assertEquals(uri, QrDecoder.decode(gray, w, w)?.text)
    }

    // ------------------------------------------------------------- area 10
    // Authenticator persistence.

    @Test
    fun authenticatorEntryAddedThroughTheUi_persistsAndProducesTheRightCodeAfterLockUnlock() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic OTP", VaultFlowDeviceTest.SYNTH_PASS)

        // Add an entry manually through the authenticator screen. The
        // Authenticator quick action lives on the Home tab.
        DeviceTestHarness.click(a, "Home")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Authenticator")
        DeviceTestHarness.awaitText(a, "One-time codes")
        DeviceTestHarness.click(a, "Enter manually")
        DeviceTestHarness.awaitText(a, "ADD MANUALLY")
        DeviceTestHarness.type(a, "Label (e.g. alice@example.com)", "alice@example.invalid")
        DeviceTestHarness.type(a, "Issuer (e.g. GitHub)", "Synthetic")
        DeviceTestHarness.type(a, "Secret (base32)", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")
        // The RFC 6238 SHA-1 test vector is the 8-digit code 94287082, so ask
        // for 8 digits explicitly (the form defaults to 6).
        DeviceTestHarness.type(a, "Digits (6-8)", "8")
        DeviceTestHarness.click(a, "Add entry")
        DeviceTestHarness.idle()

        val item = a.vault!!.items.filterIsInstance<TotpItem>().firstOrNull { it.issuer == "Synthetic" }
        assertNotNull("authenticator entry must be saved", item)
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", item!!.secret)
        assertEquals(8, item.digits)
        // The RFC 6238 SHA-1 test vector: at T=59 seconds the code is 94287082.
        assertEquals("94287082", AuthenticatorOps.codeFor(item, 59L))

        // The entry must be encrypted at rest: the base32 secret is not on disk.
        val raw = String(
            `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext).vaultFile(a.vault!!.id).readBytes(),
            Charsets.ISO_8859_1
        )
        assertFalse("OTP secret must be encrypted", raw.contains("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"))

        // Lock and unlock: the entry and its secret must persist.
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.unlockViaUi(a, VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue(DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        val reopened = a.vault!!.items.filterIsInstance<TotpItem>().firstOrNull { it.issuer == "Synthetic" }
        assertNotNull("OTP entry must survive lock/unlock", reopened)
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", reopened!!.secret)
        assertEquals("94287082", AuthenticatorOps.codeFor(reopened, 59L))
    }

    @Test
    fun qrDecodedOtpUriIsConfirmedAndAddedToTheVaultThroughTheUi() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic QR Add", VaultFlowDeviceTest.SYNTH_PASS)
        val uri = "otpauth://totp/Synthetic:qr-user?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&issuer=SyntheticQR"
        DeviceTestHarness.onMain { a.onQrScanned(uri) }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "ADD AUTHENTICATOR ENTRY")
        assertTrue("confirmation must show the parsed issuer", DeviceTestHarness.hasTextContaining(a, "Issuer: SyntheticQR"))
        assertTrue(DeviceTestHarness.hasTextContaining(a, "Type: TOTP"))
        DeviceTestHarness.click(a, "Add this entry")
        DeviceTestHarness.idle()
        val added = a.vault!!.items.filterIsInstance<TotpItem>().firstOrNull { it.issuer == "SyntheticQR" }
        assertNotNull("QR entry must be added on explicit confirmation", added)
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", added!!.secret)
        // The one-time pending URI must be cleared once the entry is saved.
        assertNull(`in`.evorez.vault.app.ui.pendingQrUri)
        // Persisted, not just in memory: reopen from disk.
        val reopened = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)
            .load(a.vault!!.id, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue(reopened is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
        assertTrue(
            (reopened as `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
                .vault.items.filterIsInstance<TotpItem>().any { it.issuer == "SyntheticQR" }
        )
    }

    @Test
    fun authenticatorScreenRendersALiveCodeForAStoredEntry() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic OTP Live", VaultFlowDeviceTest.SYNTH_PASS)
        val item = AuthenticatorOps.entryFromManual(
            label = "live@example.invalid",
            issuer = "SyntheticLive",
            secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ",
            digits = 8,
            period = 30,
            algorithm = `in`.evorez.vault.core.model.TotpAlgorithm.SHA1,
            kind = "totp"
        )
        DeviceTestHarness.onMain {
            a.edit { v -> v.copy(items = v.items + item) }
            a.render { a.showAuthenticator(it) }
        }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "SyntheticLive")
        // A real 8-digit code is rendered (computed on-device from the secret).
        val expected = AuthenticatorOps.codeFor(item, System.currentTimeMillis() / 1000L)
        assertNotNull(expected)
        assertTrue(
            "the live code must be on screen",
            DeviceTestHarness.waitUntil(6_000L) { DeviceTestHarness.hasText(a, expected!!) }
        )
    }

    @Test
    fun deletingAnAuthenticatorEntryTrashesItInsteadOfLeakingTheSecret() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic OTP Delete", VaultFlowDeviceTest.SYNTH_PASS)
        val item = AuthenticatorOps.entryFromManual(
            label = "del@example.invalid",
            issuer = "SyntheticDelete",
            secret = "GEZDGNBVGY3TQOJQ",
            digits = 6,
            period = 30,
            algorithm = `in`.evorez.vault.core.model.TotpAlgorithm.SHA1,
            kind = "totp"
        )
        DeviceTestHarness.onMain {
            a.edit { v -> v.copy(items = v.items + item) }
            a.render { a.showAuthenticator(it) }
        }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "SyntheticDelete")
        // Open the entry's action sheet and trash it.
        DeviceTestHarness.onMain { a.rerender() }
        DeviceTestHarness.idle()
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "SyntheticDelete") }
        DeviceTestHarness.awaitText(a, "Delete entry")
        DeviceTestHarness.click(a, "Delete entry")
        DeviceTestHarness.idle()
        val after = a.vault!!.items.filterIsInstance<TotpItem>().firstOrNull { it.id == item.id }
        assertNotNull("the entry must still exist (trashed), not be silently dropped", after)
        assertTrue("it must be marked trashed", after!!.trashed)
        assertFalse("a trashed entry must not appear as active", a.vault!!.active().any { it.id == item.id })
    }
}
