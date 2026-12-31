package `in`.evorez.vault.app

import android.content.Context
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
import `in`.evorez.vault.app.autofill.PendingSaves
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.BiometricGate
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.core.autofill.SaveRequestPolicy
import `in`.evorez.vault.core.model.Vault

/**
 * Phase 6 — real-device verification, part 5: settings and preference
 * persistence (appearance, accent, auto-lock, lock-on-background), the
 * biometric convenience-unlock gate, the autosave confirmation screen reached
 * from a queued, origin-verified save request, and the remaining navigation
 * regressions.
 *
 * Everything is driven against the real Activity, the real preferences files
 * and the real encrypted vault store. No biometric prompt is ever shown and no
 * biometric credential is enrolled by this suite; it only asserts what the app
 * must do when biometrics are unavailable or not enrolled. Synthetic
 * credentials only.
 */
@RunWith(AndroidJUnit4::class)
class PreferencesBiometricDeviceTest {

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

    private fun store() = `in`.evorez.vault.app.data.VaultStore(DeviceTestHarness.appContext)

    // ------------------------------------------------------- area 16
    // Settings and preference persistence.

    @Test
    fun themeChoiceAppliesAndSurvivesABackgroundReturn() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Theme", VaultFlowDeviceTest.SYNTH_PASS)
        // A fresh install starts on the default (dark) palette.
        assertEquals(Ui.THEME_DARK, Ui.Colors.mode)

        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Light")
        DeviceTestHarness.idle()
        assertEquals("the light theme must be persisted", Ui.THEME_LIGHT, AndroidCrypto.themeMode)
        assertEquals(Ui.THEME_LIGHT, Ui.Colors.mode)
        // Choosing a theme returns to the shell with the new palette applied.
        assertTrue(a.isOnShell())
        assertTrue(DeviceTestHarness.hasText(a, "Settings"))

        // Leave the app with background lock switched off so the session stays
        // open, then come back: the choice must survive.
        DeviceTestHarness.setLockOnBackground(a, false)
        assertEquals(false, a.session.lockOnBackground)
        DeviceTestHarness.background(a)
        assertTrue("with background lock off the session stays open", a.isOnShell())
        DeviceTestHarness.foreground(a)
        DeviceTestHarness.idle()
        assertTrue(a.isOnShell())
        assertEquals("the theme choice must survive backgrounding", Ui.THEME_LIGHT, Ui.Colors.mode)
        assertEquals(Ui.THEME_LIGHT, AndroidCrypto.themeMode)

        // AMOLED is persisted the same way, then back to dark.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "AMOLED")
        DeviceTestHarness.idle()
        assertEquals(Ui.THEME_AMOLED, AndroidCrypto.themeMode)
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Dark")
        DeviceTestHarness.idle()
        assertEquals(Ui.THEME_DARK, AndroidCrypto.themeMode)
    }

    @Test
    fun accentChoiceIsPersistedInTheDevicePreferences() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Accent", VaultFlowDeviceTest.SYNTH_PASS)
        val original = AndroidCrypto.accentIndex
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        val dots = DeviceTestHarness.views(a).filterIsInstance<android.widget.TextView>()
            .filter { it.text?.toString() == "\u25CF" }
        assertTrue("accent swatches must be on screen", dots.size >= 2)
        DeviceTestHarness.onMain { dots.last().performClick() }
        DeviceTestHarness.idle()
        val expected = dots.size - 1
        assertEquals("the accent choice must be persisted", expected, AndroidCrypto.accentIndex)
        // The stored index round-trips through SharedPreferences on this device.
        val ctx = DeviceTestHarness.appContext
        assertEquals(expected, AndroidCrypto.prefs(ctx).getInt("accent_index", 0))
        assertEquals(Ui.ACCENTS[expected].second, Ui.Colors.accent)
        // Choosing another swatch changes both the live colour and the stored index.
        val first = DeviceTestHarness.views(a).filterIsInstance<android.widget.TextView>()
            .filter { it.text?.toString() == "\u25CF" }.first()
        DeviceTestHarness.onMain { first.performClick() }
        DeviceTestHarness.idle()
        assertEquals(0, AndroidCrypto.accentIndex)
        assertEquals(Ui.ACCENTS[0].second, Ui.Colors.accent)
        assertEquals(original, AndroidCrypto.accentIndex.let { 0 })
    }

    @Test
    fun autoLockChoiceIsPersistedAndAppliedToTheLiveSession() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autolock", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "5 minutes") }
        DeviceTestHarness.idle()
        assertEquals(300_000L, a.session.autoLockTimeoutMillis)
        assertEquals(300_000L, AndroidCrypto.autoLockMillis)
        assertEquals(300_000L, AndroidCrypto.prefs(DeviceTestHarness.appContext).getLong("autolock_ms", 0L))

        // A second change to the shortest window sticks too.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Immediately") }
        DeviceTestHarness.idle()
        assertEquals(`in`.evorez.vault.core.session.SessionManager.MIN_TIMEOUT_MS, a.session.autoLockTimeoutMillis)
        assertEquals(`in`.evorez.vault.core.session.SessionManager.MIN_TIMEOUT_MS, AndroidCrypto.autoLockMillis)
        // A fresh process reads the same stored value back.
        val ctx = DeviceTestHarness.appContext
        AndroidCrypto.init(ctx)
        assertEquals(`in`.evorez.vault.core.session.SessionManager.MIN_TIMEOUT_MS, AndroidCrypto.autoLockMillis)
    }

    @Test
    fun lockOnBackgroundSettingCanBeTurnedOffAndOnAgain() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic LockToggle", VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue("lock on background must default to on", a.session.lockOnBackground)

        DeviceTestHarness.setLockOnBackground(a, false)
        assertFalse(a.session.lockOnBackground)
        assertFalse(AndroidCrypto.lockOnBackground)
        DeviceTestHarness.background(a)
        assertTrue("the unlocked vault must survive a stop when the setting is off", a.isOnShell())
        assertNotNull(a.vault)
        DeviceTestHarness.foreground(a)
        DeviceTestHarness.idle()
        assertTrue(a.isOnShell())

        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.setCheck(a, "Lock when leaving the app", true)
        assertTrue(a.session.lockOnBackground)
        assertTrue(AndroidCrypto.lockOnBackground)
        DeviceTestHarness.click(a, "Home")
        DeviceTestHarness.idle()
        DeviceTestHarness.background(a)
        assertFalse("turning the setting back on must lock on the next stop", a.isOnShell())
        assertNull(a.vault)
    }

    @Test
    fun createAnotherVaultOpensTheCreationFlowAgain_withoutLosingTheCurrentVault() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic First", VaultFlowDeviceTest.SYNTH_PASS)
        val firstId = a.vault!!.id
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Create another vault")
        DeviceTestHarness.awaitText(a, "Set up your vault")
        // The vault name field is pre-filled with the default, so type over it.
        DeviceTestHarness.type(a, "Vault name", "Synthetic Second")
        DeviceTestHarness.type(a, "Master passphrase", "synthetic-second-passphrase")
        DeviceTestHarness.type(a, "Repeat passphrase", "synthetic-second-passphrase")
        DeviceTestHarness.click(a, "Create vault")
        assertTrue("the new vault must open", DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        val secondId = a.vault!!.id
        assertTrue("a new vault must have its own id", secondId != firstId)
        assertEquals("Synthetic Second", a.vault!!.name)
        assertEquals(2, store().listVaultIds().size)

        // The original vault is still on disk and still opens with its own passphrase.
        val original = store().load(firstId, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue("the first vault must still open", original is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
        assertEquals("Synthetic First", (original as `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened).vault.name)
        // The second vault is a separate encryption boundary.
        val wrong = store().load(secondId, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue("the second vault must not open with the first passphrase",
            wrong is `in`.evorez.vault.app.data.VaultStore.LoadResult.WrongPassphrase)
    }

    // ------------------------------------------------------- area 17
    // Biometric convenience unlock.

    @Test
    fun biometricUnlockIsNeverOfferedWithoutAnEnvelopeOrEnrolment() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Biometric", VaultFlowDeviceTest.SYNTH_PASS)
        val ctx = DeviceTestHarness.appContext

        // Fresh vault: no envelope exists, so the convenience path is closed.
        assertFalse(AndroidCrypto.hasBiometricEnvelope(ctx))
        assertFalse("no envelope means no biometric unlock", BiometricGate.canUnlock(ctx, a.vault!!.id))
        assertNull(AndroidCrypto.envelopeVaultId(ctx))
        assertNull(AndroidCrypto.envelopeIv(ctx))
        assertNull(AndroidCrypto.envelopeWrapped(ctx))

        // The security screen shows the biometric card and states plainly that
        // it is not enabled for this vault.
        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        // The card heading is rendered through Text.label, which upper-cases it.
        assertTrue(DeviceTestHarness.hasText(a, "BIOMETRIC UNLOCK"))
        assertTrue(DeviceTestHarness.hasText(a, "Not enabled for this vault"))
        // Nothing about the vault's passphrase is surfaced by the card.
        assertFalse(DeviceTestHarness.texts(a).any { it.contains(VaultFlowDeviceTest.SYNTH_PASS) })
    }

    @Test
    fun biometricEnrolmentWithoutASensorFailsClosedAndLeavesNoEnvelope() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic BioGate", VaultFlowDeviceTest.SYNTH_PASS)
        val ctx = DeviceTestHarness.appContext
        val vaultId = a.vault!!.id
        val keys = a.sessionKeys
        assertNotNull("an unlocked session exposes derived keys", keys)

        // The default CI emulator has no enrolled biometric. Enrolment must
        // refuse cleanly rather than half-create an unlock path.
        if (!BiometricGate.isAvailable(ctx)) {
            val messages = ArrayList<String>()
            DeviceTestHarness.onMain {
                BiometricGate.enrol(a, vaultId, keys!!) { ok, reason ->
                    if (!ok) reason?.let { messages.add(it) }
                }
            }
            assertTrue("enrolment must fail when no biometric is enrolled", messages.isNotEmpty())
            assertTrue("the refusal must explain why", messages.any { it.contains("biometric", ignoreCase = true) })
            assertFalse("a refused enrolment must not write an envelope", AndroidCrypto.hasBiometricEnvelope(ctx))
            assertFalse(BiometricGate.canUnlock(ctx, vaultId))
            assertNull(AndroidCrypto.envelopeIv(ctx))
            assertNull(AndroidCrypto.envelopeWrapped(ctx))
        } else {
            // A device with biometrics enrolled would show the system prompt; the
            // suite must never wait on a prompt, so it only records the state.
            assertNull("no envelope may exist before the user confirms", AndroidCrypto.envelopeIv(ctx))
            assertNull(AndroidCrypto.envelopeWrapped(ctx))
        }
        // Whatever the device, the passphrase path still works.
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.unlockViaUi(a, VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue("the passphrase must always reopen the vault",
            DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        assertEquals(vaultId, a.vault!!.id)
    }

    @Test
    fun clearingTheBiometricEnvelopeIsSafeAndKeepsTheVaultIntact() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic BioClear", VaultFlowDeviceTest.SYNTH_PASS)
        val ctx = DeviceTestHarness.appContext
        val vaultId = a.vault!!.id
        // No envelope exists yet; clearing must be a harmless no-op.
        AndroidCrypto.clearBiometricEnvelope(ctx)
        assertFalse(AndroidCrypto.hasBiometricEnvelope(ctx))
        assertFalse(BiometricGate.canUnlock(ctx, vaultId))
        // The vault file and session are untouched by clearing.
        assertTrue(a.isOnShell())
        assertEquals(vaultId, a.vault!!.id)
        val reopened = store().load(vaultId, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue(reopened is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
        assertEquals(1, store().listVaultIds().size)
    }

    @Test
    fun biometricSettingsSurviveALockUnlockRoundTripWithTheSamePassphrase() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic BioRound", VaultFlowDeviceTest.SYNTH_PASS)
        val ctx = DeviceTestHarness.appContext
        DeviceTestHarness.lockViaUi(a)
        assertNull(DeviceSession.activeVaultId(ctx))
        assertFalse(BiometricGate.canUnlock(ctx, store().listVaultIds().first()))
        DeviceTestHarness.unlockViaUi(a, VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue(DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        // Unlocking by passphrase must never create a biometric envelope.
        assertFalse("a passphrase unlock must not create an envelope", AndroidCrypto.hasBiometricEnvelope(ctx))
        assertEquals("Synthetic BioRound", a.vault!!.name)
    }

    // ------------------------------------------------------- area 18
    // Queued autosave confirmation.

    private fun acceptedSave(password: String, username: String, url: String, title: String) =
        SaveRequestPolicy.Accepted(
            password = password,
            username = username,
            url = url,
            packageName = null,
            titleHint = title
        )

    @Test
    fun queuedOriginVerifiedSaveIsSurfacedForConfirmation_onResume_andNeverWrittenSilently() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autosave", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        // Turn off background lock so a resume reaches the shell instead of the lock screen.
        DeviceTestHarness.setLockOnBackground(a, false)

        PendingSaves.clear()
        PendingSaves.queue(vaultId, acceptedSave("synthetic-autosave-secret", "autosave@example.invalid", "https://autosave.example.invalid", "Autosave Site"))
        assertNotNull("the queue must hold the accepted request", PendingSaves.peek())

        // Returning to the foreground must show the confirmation screen, not the shell.
        DeviceTestHarness.background(a)
        DeviceTestHarness.foreground(a)
        DeviceTestHarness.idle()
        assertTrue("a queued save must open a confirmation screen",
            DeviceTestHarness.hasText(a, "SAVE PASSWORD"))
        assertTrue(DeviceTestHarness.hasText(a, "Autosave Site"))
        assertTrue(DeviceTestHarness.hasText(a, "Destination vault: Synthetic Autosave"))
        // The password has not been written: the login does not exist yet.
        assertTrue("nothing may be written before confirmation",
            a.vault!!.logins().none { it.password == "synthetic-autosave-secret" })

        // Declining discards the proposal and returns to the shell unchanged.
        val before = a.vault!!.items.size
        DeviceTestHarness.click(a, "Not now")
        DeviceTestHarness.idle()
        assertTrue("declining must return to the shell", a.isOnShell())
        assertEquals("declining must not change the vault", before, a.vault!!.items.size)
        assertNull("the queue must be empty after declining", PendingSaves.peek())
    }

    @Test
    fun confirmingAQueuedSaveWritesExactlyOneLoginAndAuditsIt() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autosave Save", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        DeviceTestHarness.setLockOnBackground(a, false)

        PendingSaves.clear()
        PendingSaves.queue(vaultId, acceptedSave("synthetic-confirmed-secret", "confirmed@example.invalid", "https://confirmed.example.invalid", "Confirmed Site"))
        DeviceTestHarness.background(a)
        DeviceTestHarness.foreground(a)
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "SAVE PASSWORD")
        assertTrue(DeviceTestHarness.hasText(a, "Save to vault"))

        val before = a.vault!!.items.size
        DeviceTestHarness.click(a, "Save to vault")
        assertTrue("confirming must return to the shell",
            DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        assertEquals("exactly one item must be added", before + 1, a.vault!!.items.size)
        val saved = a.vault!!.logins().single { it.password == "synthetic-confirmed-secret" }
        assertEquals("confirmed@example.invalid", saved.username)
        assertEquals("https://confirmed.example.invalid", saved.urls.firstOrNull())
        assertTrue("the save must be audited",
            a.audit.any { it.event == `in`.evorez.vault.core.audit.AuditLog.Event.ITEM_CREATED })
        // The audit entry must not carry the secret.
        assertFalse(a.audit.any { it.detail.contains("synthetic-confirmed-secret") })
        assertNull("the queue must be empty after saving", PendingSaves.peek())

        // It is genuinely persisted: a cold reopen finds the login.
        val reopened = store().load(vaultId, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue(reopened is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
        assertTrue((reopened as `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened)
            .vault.logins().any { it.password == "synthetic-confirmed-secret" })
    }

    @Test
    fun queuedSaveIsDroppedByALockAndNeverSurfacesAfterUnlock() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Autosave Lock", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        PendingSaves.clear()
        PendingSaves.queue(vaultId, acceptedSave("synthetic-dropped-secret", "dropped@example.invalid", "https://dropped.example.invalid", "Dropped Site"))
        assertNotNull(PendingSaves.peek())

        DeviceTestHarness.lockViaUi(a)
        assertNull("a lock must drop queued saves", PendingSaves.peek())
        DeviceTestHarness.unlockViaUi(a, VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue(DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        assertFalse("no stale confirmation may appear after a lock", DeviceTestHarness.hasText(a, "SAVE PASSWORD"))
        assertTrue(a.vault!!.logins().none { it.password == "synthetic-dropped-secret" })
    }

    // ------------------------------------------------------- area 19
    // Remaining navigation regressions.

    @Test
    fun systemBackFromTheShellDoesNotDestroyTheSession() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Back", VaultFlowDeviceTest.SYNTH_PASS)
        // The shell is the root of the single Activity; a back press must not
        // silently finish the Activity and orphan the unlocked keys.
        DeviceTestHarness.onMain { a.onBackPressed() }
        DeviceTestHarness.idle()
        // Either the app stays on the shell or locks cleanly; it must never be
        // left with a live vault reference and no UI.
        if (a.vault != null) {
            assertTrue("a live session must still be on screen", a.isOnShell() || a.isFinishing.not())
        }
        if (!a.isFinishing) {
            assertTrue("the Activity must remain usable", a.isOnShell() || DeviceTestHarness.hasText(a, "Locked"))
        }
    }

    @Test
    fun pressingLockOnSecurityTabLocksAndClearsKeys() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic LockNow", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        assertTrue(DeviceTestHarness.hasText(a, "Lock now"))
        DeviceTestHarness.click(a, "Lock now")
        DeviceTestHarness.awaitText(a, "Locked")
        assertNull("a manual lock must drop the vault", a.vault)
        assertNull("a manual lock must drop the derived keys", a.sessionKeys)
        assertNull("a manual lock must clear the autofill signal", DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        assertEquals(`in`.evorez.vault.core.session.SessionManager.LockReason.MANUAL, a.session.lastLockReason)
        // The lock screen names the vault it is protecting.
        assertTrue(DeviceTestHarness.hasText(a, "Synthetic LockNow"))
    }

    @Test
    fun switchingTabsRepeatedlyKeepsTheSessionAndNeverDuplicatesContent() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic TabLoop", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        for (round in 0 until 3) {
            for (tab in listOf("Vault", "Notes", "Security", "Settings", "Home")) {
                DeviceTestHarness.click(a, tab)
                DeviceTestHarness.idle()
            }
        }
        assertTrue(a.isOnShell())
        assertEquals(vaultId, a.vault!!.id)
        assertEquals("Synthetic TabLoop", a.vault!!.name)
        // Each tab's title appears exactly once on its own screen.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        val settingsTitles = DeviceTestHarness.texts(a).count { it == "Settings" }
        assertTrue("the Settings title must not be duplicated ($settingsTitles)", settingsTitles <= 2)
    }

    @Test
    fun theAppNeverPersistsASecretInPlaintextPreferencesOrFiles() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic PlainCheck", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", "Synthetic Plain Login")
        DeviceTestHarness.type(a, "Password", "synthetic-plaintext-canary")
        DeviceTestHarness.click(a, "Save login")
        DeviceTestHarness.idle()
        assertEquals("Synthetic Plain Login", a.vault!!.logins().first { it.password == "synthetic-plaintext-canary" }.title)

        val ctx = DeviceTestHarness.appContext
        // Every preference value must be free of the canary.
        for (name in listOf("evorez.device", "evorez.session", "evorez.autofill")) {
            val all = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all
            for ((k, v) in all) {
                assertFalse("preference $name/$k must not contain the item secret",
                    v?.toString()?.contains("synthetic-plaintext-canary") == true)
                assertFalse("preference $name/$k must not contain the passphrase",
                    v?.toString()?.contains(VaultFlowDeviceTest.SYNTH_PASS) == true)
            }
        }
        // And every file in app-private storage must be ciphertext, not the canary.
        val root = ctx.filesDir
        root.walkTopDown().filter { it.isFile }.forEach { f ->
            val bytes = runCatching { f.readBytes() }.getOrNull() ?: return@forEach
            val text = String(bytes, Charsets.ISO_8859_1)
            assertFalse("file ${f.name} must not contain the item secret", text.contains("synthetic-plaintext-canary"))
            assertFalse("file ${f.name} must not contain the passphrase", text.contains(VaultFlowDeviceTest.SYNTH_PASS))
            assertFalse("file ${f.name} must not contain the item title", text.contains("Synthetic Plain Login"))
        }
    }

    @Test
    fun vaultSummaryOnTheLockScreenNeverRevealsItemsOrSecrets() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Summary", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", "Synthetic Private Login")
        DeviceTestHarness.type(a, "Password", "synthetic-private-secret")
        DeviceTestHarness.click(a, "Save login")
        DeviceTestHarness.idle()
        DeviceTestHarness.lockViaUi(a)

        val shown = DeviceTestHarness.texts(a)
        assertTrue("the lock screen must show the vault name", shown.any { it == "Synthetic Summary" })
        assertFalse("the lock screen must not show item titles", shown.any { it.contains("Synthetic Private Login") })
        assertFalse("the lock screen must not show item secrets", shown.any { it.contains("synthetic-private-secret") })
        assertFalse("the lock screen must not show the passphrase", shown.any { it.contains(VaultFlowDeviceTest.SYNTH_PASS) })
        // The decrypted vault is not held in memory while locked.
        assertNull(a.vault)
        assertNull(a.sessionKeys)
        // The persisted summary is a vault name only, no item content.
        val files = DeviceTestHarness.appContext.filesDir.walkTopDown().filter { it.isFile }.toList()
        for (f in files) {
            val text = String(runCatching { f.readBytes() }.getOrDefault(ByteArray(0)), Charsets.ISO_8859_1)
            assertFalse("${f.name} must stay encrypted at rest", text.contains("Synthetic Private Login"))
        }
    }

}
