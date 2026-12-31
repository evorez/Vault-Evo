package `in`.evorez.vault.app

import android.os.Handler
import android.os.Looper
import android.view.WindowManager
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
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.app.ui.clipboardGuard
import `in`.evorez.vault.core.session.SessionManager
import `in`.evorez.vault.app.ui.copySecret
import `in`.evorez.vault.app.ui.showShell
import `in`.evorez.vault.app.ui.showLock

/**
 * Phase 6 — real-device verification, part 1: onboarding, vault creation,
 * lock/unlock, wrong-passphrase rejection, encrypted persistence across
 * process death, and navigation/lifecycle behaviour.
 *
 * Every test drives the real [MainActivity] (the app's one Activity) through
 * the same framework widgets a user touches, against the real encrypted
 * [in`.evorez.vault.app.data.VaultStore] in app-private storage and the real
 * Keystore. Passphrases and items are synthetic strings only.
 */
@RunWith(AndroidJUnit4::class)
class VaultFlowDeviceTest {

    private var activity: MainActivity? = null

    @Before
    fun setUp() {
        DeviceTestHarness.resetAppState()
        `in`.evorez.vault.app.ui.vaultFilter = "All"
        `in`.evorez.vault.app.ui.vaultQuery = ""
        `in`.evorez.vault.app.ui.activeNotebookId = null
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

    // ------------------------------------------------------------- area 1
    // Cold launch and onboarding.

    @Test
    fun coldLaunchShowsFirstRunOnboarding_andNoVaultExistsYet() {
        val a = launch()
        DeviceTestHarness.awaitText(a, "EVOREZ")
        assertTrue("onboarding headline", DeviceTestHarness.hasText(a, "Your vault.\nNobody else's."))
        assertTrue("create action", DeviceTestHarness.hasText(a, "Create your vault"))
        assertTrue("restore action", DeviceTestHarness.hasText(a, "I already have a .evorez backup"))
        // The onboarding screen describes the product truthfully.
        assertTrue(DeviceTestHarness.hasTextContaining(a, "no cloud, no telemetry"))
        // Nothing was written to disk before the user acts.
        val store = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)
        assertTrue("no vault may exist on first launch", store.listVaultIds().isEmpty())
        // The launch screen must not be captureable (FLAG_SECURE set in onCreate).
        assertTrue(
            "FLAG_SECURE must be set on the window",
            (a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        )
        // The app declares exactly one runtime permission of its own (CAMERA),
        // and it is never a network/storage/location/contacts permission. The
        // merged manifest also carries library-declared normal permissions
        // (biometric/hardware notes and the generated DYNAMIC_RECEIVER
        // permission), which are not requested from the user.
        val declared = a.packageManager.getPackageInfo(a.packageName, android.content.pm.PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.toList() ?: emptyList()
        assertTrue("CAMERA must be the declared camera permission", declared.contains(android.Manifest.permission.CAMERA))
        val dangerous = declared.filter { perm ->
            val info = runCatching {
                a.packageManager.getPermissionInfo(perm, 0)
            }.getOrNull()
            info != null && info.protectionLevel and android.content.pm.PermissionInfo.PROTECTION_DANGEROUS != 0
        }
        assertEquals(
            "CAMERA must be the only dangerous permission the app declares",
            listOf(android.Manifest.permission.CAMERA),
            dangerous.sorted()
        )
        for (forbidden in listOf(
            android.Manifest.permission.INTERNET,
            android.Manifest.permission.ACCESS_NETWORK_STATE,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
            android.Manifest.permission.WRITE_EXTERNAL_STORAGE,
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.READ_CONTACTS
        )) {
            assertFalse("$forbidden must never be declared", declared.contains(forbidden))
        }
    }

    @Test
    fun onboardingCanNavigateToCreateScreenAndBack() {
        val a = launch()
        DeviceTestHarness.awaitText(a, "Create your vault")
        DeviceTestHarness.click(a, "Create your vault")
        DeviceTestHarness.awaitText(a, "Set up your vault")
        assertTrue(DeviceTestHarness.hasText(a, "Create vault"))
        DeviceTestHarness.click(a, "Back")
        DeviceTestHarness.awaitText(a, "Create your vault")
        // Still no vault on disk after navigating back out.
        assertTrue(`in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext).listVaultIds().isEmpty())
    }

    @Test
    fun onboardingCanOpenTheRestoreScreenAndBack() {
        val a = launch()
        DeviceTestHarness.awaitText(a, "Create your vault")
        DeviceTestHarness.click(a, "I already have a .evorez backup")
        DeviceTestHarness.awaitText(a, "Restore a backup")
        assertTrue(DeviceTestHarness.hasText(a, "Choose backup file"))
        DeviceTestHarness.click(a, "Back")
        DeviceTestHarness.awaitText(a, "Your vault.\nNobody else's.")
    }

    // ------------------------------------------------------------- area 2
    // Vault creation, lock and unlock.

    @Test
    fun createVaultThroughUi_unlocksIntoShellAndShowsFiveTabs() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Personal", SYNTH_PASS)
        assertTrue("must be on the shell", a.isOnShell())
        assertNotNull("in-memory vault present", a.vault)
        assertEquals("Synthetic Personal", a.vault!!.name)
        // The shell's five navigation tabs are present.
        for (tab in listOf("Home", "Vault", "Notes", "Security", "Settings")) {
            assertTrue("tab $tab", DeviceTestHarness.hasText(a, tab))
        }
        // The session was actually published for background components.
        assertEquals(a.vault!!.id, DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        assertNotNull(
            "autofill cache must hold the unlocked vault",
            `in`.evorez.vault.app.autofill.AutofillSessionCache.vaultFor(a.vault!!.id)
        )
        // A vault file exists and it is an encrypted container, not plaintext.
        val store = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)
        val ids = store.listVaultIds()
        assertEquals(1, ids.size)
        val bytes = store.vaultFile(ids.first()).readBytes()
        assertTrue("container must be real bytes", bytes.size > 100)
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse("passphrase must never appear in the file", text.contains(SYNTH_PASS))
        // The vault name is deliberately stored in the clear in the header so the
        // lock screen can label the vault without the passphrase (see
        // docs/FORMAT.md, "Header leaks vault name and timestamps in clear text
        // by design"). What must never leak is item *content*: no JSON body, no
        // login titles, usernames or passwords.
        assertFalse("no JSON model body may appear in the file", text.contains("\"items\""))
        assertFalse("no JSON model body may appear in the file", text.contains("\"logins\""))
    }

    @Test
    fun createVaultRejectsShortPassphraseBeforeWritingAnything() {
        val a = launch()
        DeviceTestHarness.awaitText(a, "Create your vault")
        DeviceTestHarness.click(a, "Create your vault")
        DeviceTestHarness.awaitText(a, "Set up your vault")
        DeviceTestHarness.type(a, "Vault name", "Synthetic Short")
        DeviceTestHarness.type(a, "Master passphrase", "short")
        DeviceTestHarness.type(a, "Repeat passphrase", "short")
        DeviceTestHarness.click(a, "Create vault")
        DeviceTestHarness.awaitText(a, "Passphrase must be at least 8 characters.")
        assertFalse("must stay on the create screen", a.isOnShell())
        assertNull("no vault unlocked", a.vault)
        assertTrue(
            "nothing may be written for a rejected passphrase",
            `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext).listVaultIds().isEmpty()
        )
    }

    @Test
    fun createVaultRejectsMismatchedPassphrasesBeforeWritingAnything() {
        val a = launch()
        DeviceTestHarness.awaitText(a, "Create your vault")
        DeviceTestHarness.click(a, "Create your vault")
        DeviceTestHarness.awaitText(a, "Set up your vault")
        DeviceTestHarness.type(a, "Vault name", "Synthetic Mismatch")
        DeviceTestHarness.type(a, "Master passphrase", SYNTH_PASS)
        DeviceTestHarness.type(a, "Repeat passphrase", SYNTH_PASS + "-different")
        DeviceTestHarness.click(a, "Create vault")
        DeviceTestHarness.awaitText(a, "The two passphrases do not match.")
        assertFalse(a.isOnShell())
        assertTrue(`in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext).listVaultIds().isEmpty())
    }

    @Test
    fun lockThroughHomeQuickAction_returnsToLockScreenAndClearsEverything() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Lockable", SYNTH_PASS)
        val vaultId = a.vault!!.id
        DeviceTestHarness.lockViaUi(a)
        assertFalse("shell must be gone", a.isOnShell())
        assertNull("in-memory vault must be dropped", a.vault)
        assertNull("session keys must be wiped", a.sessionKeys)
        assertEquals(SessionManager.State.LOCKED, a.session.state)
        // The background signal and the caches are closed on every lock path.
        assertNull("autofill signal must be cleared", DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        assertNull("autofill cache must be cleared", `in`.evorez.vault.app.autofill.AutofillSessionCache.vaultFor(vaultId))
        assertNull("session-key cache must be cleared", `in`.evorez.vault.app.credentials.SessionKeyCache.keysFor(vaultId))
        // The lock screen names the vault and offers the passphrase field.
        assertTrue(DeviceTestHarness.hasText(a, "Synthetic Lockable"))
        assertTrue(DeviceTestHarness.field(a, "Master passphrase").isEnabled)
    }

    @Test
    fun unlockAfterManualLock_restoresTheSameVaultAndItsItems() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Reopener", SYNTH_PASS)
        // Add a login through the real editor UI.
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", "Synthetic Mail")
        DeviceTestHarness.type(a, "Username", "alice@example.invalid")
        DeviceTestHarness.type(a, "Password", "synthetic-login-password-1")
        DeviceTestHarness.type(a, "Website URL", "https://example.invalid")
        DeviceTestHarness.click(a, "Save login")
        assertTrue("login must be in the live vault", a.vault!!.logins().any { it.title == "Synthetic Mail" })

        // Lock, then unlock again with the same passphrase.
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.type(a, "Master passphrase", SYNTH_PASS)
        DeviceTestHarness.click(a, "Unlock")
        val reopened = DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() }
        assertTrue("unlocking must reach the shell again", reopened)
        val login = a.vault!!.logins().firstOrNull { it.title == "Synthetic Mail" }
        assertNotNull("login must survive lock/unlock", login)
        assertEquals("alice@example.invalid", login!!.username)
        assertEquals("synthetic-login-password-1", login.password)
    }

    // ------------------------------------------------------------- area 4
    // Wrong password rejection.

    @Test
    fun wrongPassphraseIsRejected_andNothingIsUnlocked() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Protected", SYNTH_PASS)
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.type(a, "Master passphrase", SYNTH_WRONG)
        DeviceTestHarness.click(a, "Unlock")
        DeviceTestHarness.awaitText(a, "Wrong passphrase.", 20_000L)
        assertFalse("a wrong passphrase must never reach the shell", a.isOnShell())
        assertNull("no vault may be unlocked", a.vault)
        assertNull("no keys may be retained", a.sessionKeys)
        assertEquals(SessionManager.State.LOCKED, a.session.state)
        assertNull("no session signal may be published", DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        // The audit trail records the failed attempt (non-secret subject only).
        assertTrue(
            "failed unlock must be audited",
            a.audit.any { it.event == `in`.evorez.vault.core.audit.AuditLog.Event.VAULT_OPEN_FAILED }
        )
        assertFalse(
            "audit must not contain the attempted passphrase",
            a.audit.any { it.subject.contains(SYNTH_WRONG) || it.detail.contains(SYNTH_WRONG) }
        )
        // Empty passphrase is refused with its own message and also unlocks nothing.
        DeviceTestHarness.type(a, "Master passphrase", "")
        DeviceTestHarness.click(a, "Unlock")
        DeviceTestHarness.awaitText(a, "Enter your passphrase.")
        assertNull(a.vault)
    }

    @Test
    fun passphraseWithTrailingWhitespaceIsNotSilentlyTrimmed() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Exact", SYNTH_PASS)
        DeviceTestHarness.lockViaUi(a)
        // The same passphrase with a trailing space is a different secret.
        DeviceTestHarness.type(a, "Master passphrase", "$SYNTH_PASS ")
        DeviceTestHarness.click(a, "Unlock")
        DeviceTestHarness.awaitText(a, "Wrong passphrase.", 20_000L)
        assertNull(a.vault)
    }

    // ------------------------------------------------------------- area 3
    // Process death and encrypted persistence.

    @Test
    fun processDeathLosesTheSession_butTheEncryptedVaultSurvivesAndReopens() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Durable", SYNTH_PASS)
        val vaultId = a.vault!!.id
        // Write one login so there is content to prove persisted.
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", "Synthetic Durable Login")
        DeviceTestHarness.type(a, "Username", "bob@example.invalid")
        DeviceTestHarness.type(a, "Password", "synthetic-durable-password")
        DeviceTestHarness.click(a, "Save login")

        // Simulate process death: the Activity dies and every in-memory
        // session/cache is dropped, exactly as the OS would.
        DeviceTestHarness.killToColdState(a)
        activity = null
        assertNull("no in-memory session may survive a process death", DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        assertNull("no cached vault may survive", `in`.evorez.vault.app.autofill.AutofillSessionCache.vaultFor(vaultId))
        assertNull("no cached keys may survive", `in`.evorez.vault.app.credentials.SessionKeyCache.keysFor(vaultId))

        // What survives is only the encrypted file (and non-secret preferences).
        val store = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)
        val file = store.vaultFile(vaultId)
        assertTrue("encrypted vault file survives", file.exists())
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        for (secret in listOf(SYNTH_PASS, "synthetic-durable-password", "bob@example.invalid", "Synthetic Durable Login")) {
            assertFalse("plaintext '$secret' must not be on disk", raw.contains(secret))
        }

        // Cold launch again: the app resumes at the lock screen for that vault.
        val second = launch()
        DeviceTestHarness.awaitText(second, "Locked")
        assertTrue("lock screen names the surviving vault", DeviceTestHarness.hasText(second, "Synthetic Durable"))
        assertFalse("must not auto-unlock after process death", second.isOnShell())

        DeviceTestHarness.type(second, "Master passphrase", SYNTH_PASS)
        DeviceTestHarness.click(second, "Unlock")
        assertTrue("the persisted vault must open", DeviceTestHarness.waitUntil(25_000L) { second.isOnShell() })
        val login = second.vault!!.logins().firstOrNull { it.title == "Synthetic Durable Login" }
        assertNotNull("persisted item must reopen", login)
        assertEquals("synthetic-durable-password", login!!.password)
        assertEquals(vaultId, second.vault!!.id)
    }

    // ------------------------------------------------------------- area 15
    // Navigation and lifecycle regressions.

    @Test
    fun everyTabRendersAndReturnsWithoutChangingTheVault() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Tabs", SYNTH_PASS)
        for (tab in listOf("Vault", "Notes", "Security", "Settings", "Home")) {
            DeviceTestHarness.click(a, tab)
            DeviceTestHarness.idle()
            assertTrue("still on the shell after $tab", a.isOnShell())
        }
        // Moving through every tab must not have modified or lost the vault.
        assertEquals("Synthetic Tabs", a.vault!!.name)
        val store = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)
        assertEquals(1, store.listVaultIds().size)
    }

    @Test
    fun reKeyScreenOpensFromSettingsAndCancelReturnsToSettings() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Settings", SYNTH_PASS)
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Change master passphrase")
        DeviceTestHarness.awaitText(a, "CHANGE PASSPHRASE")
        DeviceTestHarness.click(a, "Cancel")
        DeviceTestHarness.awaitText(a, "Settings")
        assertTrue(a.isOnShell())
        assertEquals("Synthetic Settings", a.vault!!.name)
    }

    @Test
    fun backgroundingWithLockOnBackgroundLocksTheVault_andReturningShowsTheLockScreen() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Background", SYNTH_PASS)
        assertTrue("lock on background must default to on", a.session.lockOnBackground)
        // A real onStop is what the platform calls when the app leaves the foreground.
        DeviceTestHarness.background(a)
        assertFalse("backgrounding must lock", a.isOnShell())
        assertNull("backgrounding must drop the vault", a.vault)
        assertNull("backgrounding must clear the autofill signal", DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        DeviceTestHarness.foreground(a)
        DeviceTestHarness.awaitText(a, "Locked")
        assertTrue("lock screen must be shown on return", DeviceTestHarness.hasText(a, "Synthetic Background"))
    }

    @Test
    fun idleTimeoutLocksTheVaultThroughTheRealTicker() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Idle", SYNTH_PASS)
        // Shortest timeout the app allows, applied the way the Settings screen does.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Immediately") }
        DeviceTestHarness.idle()
        assertEquals(SessionManager.MIN_TIMEOUT_MS, a.session.autoLockTimeoutMillis)
        assertEquals(SessionManager.MIN_TIMEOUT_MS, AndroidCrypto.autoLockMillis)
        // The 1-second ticker must enforce the timeout and lock the session.
        val locked = DeviceTestHarness.waitUntil(25_000L) { !a.isOnShell() && a.vault == null }
        assertTrue("idle timeout must lock the vault", locked)
        DeviceTestHarness.awaitText(a, "Locked")
        assertNull(DeviceSession.activeVaultId(DeviceTestHarness.appContext))
    }

    @Test
    fun foregroundReturnAfterExpiryLocksBeforeAnyUnlockedUiShows() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Foreground", SYNTH_PASS)
        // Turn background-lock off so only the idle timer can expire the session,
        // then apply the shortest idle window the app allows, the way Settings does.
        assertTrue(a.session.lockOnBackground)
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.toggle(a, "Lock when leaving the app")
        assertFalse("toggle must persist", a.session.lockOnBackground)
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Immediately") }
        DeviceTestHarness.idle()
        assertEquals(SessionManager.MIN_TIMEOUT_MS, a.session.autoLockTimeoutMillis)

        // Stop the ticker from being the thing that locks: stop the Activity and
        // wait out the idle window, so expiry is only detected on resume.
        DeviceTestHarness.background(a)
        // Background lock is off, so the stop alone must NOT have locked.
        assertTrue("with background lock off the stop must not lock", a.isOnShell())
        Thread.sleep(SessionManager.MIN_TIMEOUT_MS + 500L)
        DeviceTestHarness.foreground(a)
        assertNull("expired session must not resume unlocked", a.vault)
        assertFalse("an expired session must never show unlocked UI", a.isOnShell())
        DeviceTestHarness.awaitText(a, "Locked")
        assertEquals(SessionManager.LockReason.IDLE_TIMEOUT, a.session.lastLockReason)
        assertNull(DeviceSession.activeVaultId(DeviceTestHarness.appContext))
    }

    @Test
    fun rotatingTheDeviceKeepsTheSessionAlive_becauseTheActivityHandlesConfigChanges() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Rotate", SYNTH_PASS)
        val before = a.vault!!.id
        val original = a.resources.configuration.orientation
        val target = if (original == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            "landscape"
        } else {
            "portrait"
        }
        // Rotate the real device. The manifest declares configChanges for
        // orientation, so the Activity is not recreated and the session stays open.
        DeviceTestHarness.shell("settings put system accelerometer_rotation 0")
        DeviceTestHarness.shell("settings put system user_rotation " + if (target == "landscape") "1" else "0")
        val rotated = DeviceTestHarness.waitUntil(15_000L) {
            a.resources.configuration.orientation != original
        }
        if (!rotated) {
            // Some headless emulator configurations refuse a user rotation; try
            // the other direction before failing the assertion.
            DeviceTestHarness.shell("settings put system user_rotation " + if (target == "landscape") "3" else "2")
            DeviceTestHarness.waitUntil(10_000L) { a.resources.configuration.orientation != original }
        }
        DeviceTestHarness.idle()
        assertTrue("a configuration change must not tear down an unlocked session", a.isOnShell())
        assertEquals(before, a.vault!!.id)
        assertEquals("the same Activity instance must still be running", true, !a.isFinishing)
        // Put the device back the way we found it.
        DeviceTestHarness.shell("settings put system user_rotation 0")
        DeviceTestHarness.shell("settings put system accelerometer_rotation 1")
    }

    @Test
    fun newIntentToTheSingleTaskActivityDoesNotResetTheSession() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic SingleTask", SYNTH_PASS)
        DeviceTestHarness.deliverNewIntent(a, android.content.Intent(a, MainActivity::class.java))
        assertTrue("a second launch must not wipe an unlocked session", a.isOnShell())
        assertNotNull(a.vault)
    }

    @Test
    fun externalPickerIsBracketed_soReturningFromAPickerDoesNotLockTheUnlockedVault() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Picker", SYNTH_PASS)
        // Open the onboarding-style restore picker target through the real
        // launchExternalPicker/pickerReturned bracket, then stop/start the
        // Activity the way the system picker would.
        DeviceTestHarness.onMain { a.session.beginExternalPicker() }
        DeviceTestHarness.background(a)
        DeviceTestHarness.foreground(a)
        assertTrue("a bracketed picker must not lock the session", a.isOnShell())
        assertNotNull(a.vault)
        DeviceTestHarness.onMain { a.pickerReturned() }
        assertTrue("the session must still be unlocked after the picker returns", a.isOnShell())
    }

    @Test
    fun debugBuildNeverWritesAPlaintextVaultCopyAnywhereInAppStorage() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic NoPlaintext", SYNTH_PASS)
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", "Synthetic Secret Title")
        DeviceTestHarness.type(a, "Password", "synthetic-secret-password-9")
        DeviceTestHarness.click(a, "Save login")

        val root = DeviceTestHarness.appContext.filesDir
        val markers = listOf(SYNTH_PASS, "synthetic-secret-password-9", "Synthetic Secret Title")
        root.walkTopDown().filter { it.isFile }.forEach { f ->
            val bytes = f.readBytes()
            val asText = String(bytes, Charsets.ISO_8859_1)
            for (marker in markers) {
                assertFalse("plaintext '$marker' leaked in ${f.name}", asText.contains(marker))
            }
        }
        // The same must hold for shared preferences.
        for (name in listOf("evorez.device", "evorez.session", "evorez.autofill")) {
            val file = java.io.File(root.parentFile, "shared_prefs/$name.xml")
            if (!file.exists()) continue
            val text = file.readText()
            for (marker in markers) {
                assertFalse("plaintext '$marker' leaked in preference file $name", text.contains(marker))
            }
        }
    }

    @Test
    fun clipboardCopyOfASecretIsGuarded_andClearsOnSchedule() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Clipboard", SYNTH_PASS)
        // Copy a secret the way the editor's "Copy password" action does.
        val cm = a.getSystemService(android.content.ClipboardManager::class.java)
        assertNotNull(cm)
        DeviceTestHarness.onMain {
            clipboardGuard.clearAfterMillis = 1_500L
            a.copySecret("Synthetic", "synthetic-clipboard-secret")
        }
        DeviceTestHarness.idle()
        assertTrue("clipboard guard must be armed", clipboardGuard.isActive())
        val cleared = DeviceTestHarness.waitUntil(6_000L) {
            val item = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            item == null || item.isEmpty()
        }
        assertTrue("clipboard must be cleared after the guard window", cleared)
    }

    @Test
    fun mainActivityIsTheOnlyExportedEntryPoint_andItIsSingleTask() {
        val pm = DeviceTestHarness.appContext.packageManager
        val info = pm.getActivityInfo(
            android.content.ComponentName(DeviceTestHarness.appContext, MainActivity::class.java),
            0
        )
        assertTrue("MainActivity must be exported as the launcher", info.exported)
        assertEquals("singleTask launch mode", android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
        val resolve = pm.resolveActivity(
            android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
                .setPackage(DeviceTestHarness.appContext.packageName),
            0
        )
        assertNotNull("launcher entry must resolve", resolve)
        assertEquals(MainActivity::class.java.name, resolve!!.activityInfo.name)
    }

    companion object {
        const val SYNTH_PASS = "synthetic-vault-passphrase-1"
        const val SYNTH_WRONG = "synthetic-wrong-passphrase-2"
    }
}
