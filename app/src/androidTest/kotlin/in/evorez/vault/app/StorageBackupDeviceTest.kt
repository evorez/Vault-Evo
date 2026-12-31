package `in`.evorez.vault.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.app.data.VaultStore
import `in`.evorez.vault.core.backup.BackupDoctor
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.io.ImportExport
import `in`.evorez.vault.core.io.Kdbx
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.newId
import `in`.evorez.vault.app.ui.showKdbxImport
import `in`.evorez.vault.app.ui.showItemEditor
import `in`.evorez.vault.app.ui.showNoteEditor
import `in`.evorez.vault.app.ui.showDevProject
import `in`.evorez.vault.app.ui.showBackupDoctor
import `in`.evorez.vault.app.ui.showKdbxExport

/**
 * Phase 6 — real-device verification, part 2: encrypted backup and isolated
 * restoration, KDBX (KeePass 2.x) interoperability through the Kotpass-backed
 * engine, password history and re-keying, notes and the Developer Vault.
 *
 * The backup, restore and re-key flows are driven through the app's own UI
 * wherever the app exposes them, so the device is exercising exactly the code
 * a user runs. Synthetic credentials only.
 */
@RunWith(AndroidJUnit4::class)
class StorageBackupDeviceTest {

    private var activity: MainActivity? = null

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

    private fun store(): VaultStore = VaultStore(DeviceTestHarness.appContext)

    /** Adds one login through the real item editor. */
    private fun addLogin(a: MainActivity, title: String, user: String, password: String, url: String) {
        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Login") }
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Title", title)
        DeviceTestHarness.type(a, "Username", user)
        DeviceTestHarness.type(a, "Password", password)
        DeviceTestHarness.type(a, "Website URL", url)
        DeviceTestHarness.click(a, "Save login")
        DeviceTestHarness.idle()
    }

    // ------------------------------------------------------------- area 5
    // Backup and isolated restoration.

    @Test
    fun encryptedBackupIsCreatedVerifiedAndRestorableIntoASeparateVault() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Backup", VaultFlowDeviceTest.SYNTH_PASS)
        addLogin(a, "Synthetic Backed Up", "carol@example.invalid", "synthetic-backup-secret", "https://example.invalid")
        val originalVault = a.vault!!

        // Run the app's own backup flow: passphrase -> seal -> Backup Doctor -> file.
        DeviceTestHarness.click(a, "Home")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Backup")
        DeviceTestHarness.awaitText(a, "Create a verified backup")
        DeviceTestHarness.type(a, "Backup passphrase (may be the vault passphrase)", BACKUP_PASS)
        DeviceTestHarness.click(a, "Create backup")
        val created = DeviceTestHarness.waitUntil(40_000L) { store().listBackups().isNotEmpty() }
        assertTrue("a backup file must be written", created)
        assertTrue("the backup timestamp must be recorded", lastBackupAt() > 0L)
        // The backup flow ends by handing the file to the system share sheet. On
        // a real device that leaves the app, which (with the default
        // lock-on-background) locks the vault. Dismiss it and come back so the
        // rest of the test can read the live vault.
        DeviceTestHarness.dismissChooserAndResume(a, VaultFlowDeviceTest.SYNTH_PASS)

        val backupFile = store().listBackups().first()
        assertTrue("backup carries the .evorez extension", backupFile.name.endsWith(".evorez"))
        val bytes = backupFile.readBytes()
        assertTrue("backup must be a non-trivial encrypted container", bytes.size > 100)
        val raw = String(bytes, Charsets.ISO_8859_1)
        for (secret in listOf(BACKUP_PASS, "synthetic-backup-secret", "carol@example.invalid", "Synthetic Backed Up")) {
            assertFalse("plaintext '$secret' must not be in the backup", raw.contains(secret))
        }

        // Backup Doctor must verify the file through all five stages.
        val report = BackupDoctor.verify(
            fileName = backupFile.name,
            bytes = bytes,
            passphrase = BACKUP_PASS.toCharArray(),
            keyFileMaterial = null,
            vaultModifiedAt = originalVault.modifiedAt,
            lastGoodAt = lastBackupAt(),
            nowMillis = System.currentTimeMillis()
        )
        assertTrue("Backup Doctor must report a recoverable backup", report.recoverable)
        assertEquals(BackupDoctor.Status.PASS, report.stage(BackupDoctor.Stage.EXISTS).status)
        assertEquals(BackupDoctor.Status.PASS, report.stage(BackupDoctor.Stage.READABLE).status)
        assertEquals(BackupDoctor.Status.PASS, report.stage(BackupDoctor.Stage.INTEGRITY_VERIFIED).status)
        assertEquals(BackupDoctor.Status.PASS, report.stage(BackupDoctor.Stage.DECRYPTION_VERIFIED).status)
        assertEquals(BackupDoctor.Status.PASS, report.stage(BackupDoctor.Stage.RESTORATION_VERIFIED).status)

        // A wrong passphrase must fail at decryption and never claim recoverable.
        val bad = BackupDoctor.verify(
            fileName = backupFile.name,
            bytes = bytes,
            passphrase = "synthetic-wrong-backup-passphrase".toCharArray(),
            keyFileMaterial = null
        )
        assertFalse("wrong backup passphrase must not verify", bad.recoverable)
        assertEquals(BackupDoctor.Status.FAIL, bad.stage(BackupDoctor.Stage.DECRYPTION_VERIFIED).status)

        // Corruption must be detected.
        val flipped = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x5A).toByte() }
        val corrupt = BackupDoctor.verify(
            fileName = backupFile.name,
            bytes = flipped,
            passphrase = BACKUP_PASS.toCharArray()
        )
        assertFalse("a tampered backup must not verify", corrupt.recoverable)

        // Isolated restoration: restore the backup into a brand-new vault while
        // the original vault file is left exactly as it was.
        val beforeOriginal = store().vaultFile(originalVault.id).readBytes()
        val isolatedRoot = java.io.File(DeviceTestHarness.appContext.cacheDir, "restore-isolated-${newId()}")
        isolatedRoot.mkdirs()
        try {
            // Restoring reads the backup and produces an independent vault; the
            // original container is untouched by the restore.
            val opened = VaultCodec.open(bytes, BACKUP_PASS.toCharArray(), null)
            assertTrue("backup must open with its passphrase", opened is VaultCodec.OpenResult.Success)
            val restoredSource = (opened as VaultCodec.OpenResult.Success).vault
            val restored = ImportExport.restoreAsNewVault(restoredSource, "Synthetic Restored")
            assertNotEquals("the restored vault must get a fresh id", originalVault.id, restored.id)
            assertEquals("Synthetic Restored", restored.name)
            val restoredLogin = restored.logins().firstOrNull { it.title == "Synthetic Backed Up" }
            assertNotNull("restored vault must hold the backed-up login", restoredLogin)
            assertEquals("synthetic-backup-secret", restoredLogin!!.password)
            assertEquals("carol@example.invalid", restoredLogin.username)

            // The restore must be able to live in its own isolated store.
            val isolated = VaultStore(DeviceTestHarness.appContext)
            assertTrue(
                "restored vault must seal and open as an independent container",
                VaultCodec.open(
                    VaultCodec.seal(restored, RESTORED_PASS.toCharArray(), null, RESTORE_ITERATIONS),
                    RESTORED_PASS.toCharArray(),
                    null
                ) is VaultCodec.OpenResult.Success
            )
        } finally {
            isolatedRoot.deleteRecursively()
        }
        // The original vault and its items are untouched after the restore.
        assertArrayEquals("the live vault file must be untouched by a restore", beforeOriginal, store().vaultFile(originalVault.id).readBytes())
        assertEquals("Synthetic Backup", a.vault!!.name)
    }

    @Test
    fun backupDoctorScreenRunsFromSecurityTab_andReportsTheNewestBackup() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Doctor", VaultFlowDeviceTest.SYNTH_PASS)
        // Create one backup through the UI first.
        DeviceTestHarness.click(a, "Home")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Backup")
        DeviceTestHarness.awaitText(a, "Create a verified backup")
        DeviceTestHarness.type(a, "Backup passphrase (may be the vault passphrase)", BACKUP_PASS)
        DeviceTestHarness.click(a, "Create backup")
        assertTrue(DeviceTestHarness.waitUntil(40_000L) { store().listBackups().isNotEmpty() })

        // Now use the Backup Doctor screen in the Security tab.
        DeviceTestHarness.click(a, "Security")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Open Backup Doctor")
        DeviceTestHarness.awaitText(a, "Backup Doctor")
        DeviceTestHarness.type(a, "Recovery passphrase to verify with", BACKUP_PASS)
        DeviceTestHarness.click(a, "Verify newest backup")
        assertTrue(
            "the Doctor screen must report the backup recoverable",
            DeviceTestHarness.waitUntil(40_000L) { DeviceTestHarness.hasText(a, "Recoverable") }
        )
        assertTrue(DeviceTestHarness.hasText(a, "1. Backup exists"))
        assertTrue(DeviceTestHarness.hasText(a, "5. Restoration verified"))
    }

    // ------------------------------------------------------------- area 6
    // KDBX interoperability.

    @Test
    fun kdbxExportWritesARealKeePassDatabase_andReimportsItsLogins() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Kdbx", VaultFlowDeviceTest.SYNTH_PASS)
        if (!Kdbx.available) {
            // The sandbox/stub build has no Kotpass engine; the device build does.
            throw AssertionError("This device build must link the Kotpass KDBX engine (Kdbx.available was false)")
        }
        addLogin(a, "Synthetic Keepass Login", "dave@example.invalid", "synthetic-kdbx-password", "https://keepass.example.invalid")

        // Export through the app's own KDBX export screen.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Export to KeePass (KDBX)")
        DeviceTestHarness.awaitText(a, "Export to KeePass")
        DeviceTestHarness.type(a, "KDBX passphrase", KDBX_PASS)
        DeviceTestHarness.click(a, "Export KDBX")
        // The KDBX file is written to the backups directory, but listBackups()
        // only reports the .evorez containers, so look at the directory itself.
        val exported = DeviceTestHarness.waitUntil(40_000L) {
            store().backupsDir().listFiles()?.any { it.isFile && it.name.endsWith(".kdbx") } == true
        }
        assertTrue("KDBX export must write a .kdbx file", exported)
        val kdbxFile = store().backupsDir().listFiles()!!.first { it.name.endsWith(".kdbx") }
        // The export hands the file to the system share sheet last; dismiss it so
        // the rest of the test runs against the app's own UI.
        DeviceTestHarness.dismissChooserAndResume(a, VaultFlowDeviceTest.SYNTH_PASS)
        val bytes = kdbxFile.readBytes()
        assertTrue("KDBX file must be non-trivial", bytes.size > 100)

        // The written database must be readable by the maintained library with
        // the right passphrase, and must contain the exported login.
        val read = Kdbx.read(bytes, KDBX_PASS)
        assertTrue("exported KDBX must decode: $read", read is Kdbx.ReadResult.Success)
        read as Kdbx.ReadResult.Success
        assertEquals(1, read.summary.entryCount)
        val login = read.vault.logins().firstOrNull { it.title == "Synthetic Keepass Login" }
        assertNotNull("exported KDBX must contain the login", login)
        assertEquals("dave@example.invalid", login!!.username)
        assertEquals("synthetic-kdbx-password", login.password)
        assertEquals("https://keepass.example.invalid", login.urls.firstOrNull())

        // A wrong passphrase must fail cleanly on the device's crypto provider.
        val wrong = Kdbx.read(bytes, "synthetic-wrong-kdbx-passphrase")
        assertTrue("a wrong KDBX passphrase must fail, not return data", wrong is Kdbx.ReadResult.Failure)
        // Junk must fail cleanly too.
        assertTrue(Kdbx.read(byteArrayOf(1, 2, 3, 4, 5), KDBX_PASS) is Kdbx.ReadResult.Failure)

        // Import that database back through the app's KDBX import screen. The
        // imported login is de-duplicated against the existing vault, so first
        // remove the original login to prove a real import happens.
        val originalLogin = a.vault!!.logins().first { it.title == "Synthetic Keepass Login" }
        DeviceTestHarness.onMain {
            a.edit { v -> v.copy(items = v.items.filterNot { it.id == originalLogin.id }) }
        }
        DeviceTestHarness.idle()
        assertTrue("the login must be gone before the import", a.vault!!.logins().none { it.title == "Synthetic Keepass Login" })

        val importFile = java.io.File(DeviceTestHarness.appContext.cacheDir, "synthetic-import.kdbx")
        importFile.writeBytes(bytes)
        DeviceTestHarness.onMain {
            `in`.evorez.vault.app.ui.pendingKdbxBytes = importFile.readBytes()
            `in`.evorez.vault.app.ui.pendingKdbxName = importFile.name
            a.render { a.showKdbxImport(it) }
        }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "KDBX IMPORT")
        DeviceTestHarness.type(a, "Master passphrase", KDBX_PASS)
        DeviceTestHarness.click(a, "Decrypt & preview")
        val imported = DeviceTestHarness.waitUntil(40_000L) {
            a.vault?.logins()?.any { it.title == "Synthetic Keepass Login" } == true
        }
        assertTrue("KDBX login must be imported through the app UI", imported)
        val importedLogin = a.vault!!.logins().first { it.title == "Synthetic Keepass Login" }
        assertEquals("synthetic-kdbx-password", importedLogin.password)
        assertEquals("dave@example.invalid", importedLogin.username)
        // The imported login must actually be persisted in the encrypted vault.
        val reopened = store().load(a.vault!!.id, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null)
        assertTrue(reopened is VaultStore.LoadResult.Opened)
        assertTrue((reopened as VaultStore.LoadResult.Opened).vault.logins().any { it.title == "Synthetic Keepass Login" })
        importFile.delete()
    }

    // ------------------------------------------------------------- area 7
    // Password history and re-keying.

    @Test
    fun passwordHistoryIsKeptEncryptedWhenAPasswordIsChanged() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic History", VaultFlowDeviceTest.SYNTH_PASS)
        addLogin(a, "Synthetic History Login", "erin@example.invalid", "synthetic-old-password", "https://example.invalid")
        // Re-open the login and change its password through the editor.
        val login = a.vault!!.logins().first { it.title == "Synthetic History Login" }
        DeviceTestHarness.onMain { a.render { a.showItemEditor(it, login.id) } }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "Save login")
        DeviceTestHarness.type(a, "Password", "synthetic-new-password")
        DeviceTestHarness.click(a, "Save login")
        DeviceTestHarness.idle()

        // The live vault holds the new password and an encrypted history record.
        val updated = a.vault!!.logins().first { it.title == "Synthetic History Login" }
        assertEquals("synthetic-new-password", updated.password)
        assertTrue("previous password must be in history", updated.passwordHistory.any { it.password == "synthetic-old-password" })

        // The history must survive a lock/unlock cycle, i.e. it is really persisted.
        DeviceTestHarness.lockViaUi(a)
        DeviceTestHarness.unlockViaUi(a, VaultFlowDeviceTest.SYNTH_PASS)
        assertTrue(DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        val reopened = a.vault!!.logins().first { it.title == "Synthetic History Login" }
        assertEquals("synthetic-new-password", reopened.password)
        assertTrue(reopened.passwordHistory.any { it.password == "synthetic-old-password" })

        // The old password must not be readable in plaintext on disk.
        val bytes = store().vaultFile(a.vault!!.id).readBytes()
        val raw = String(bytes, Charsets.ISO_8859_1)
        assertFalse("old password must stay encrypted", raw.contains("synthetic-old-password"))
        assertFalse("new password must stay encrypted", raw.contains("synthetic-new-password"))
    }

    @Test
    fun reKeyChangesThePassphraseAtoms_theOldPasswordStopsWorkingAndTheDataSurvives() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Rekey", VaultFlowDeviceTest.SYNTH_PASS)
        addLogin(a, "Synthetic Rekey Login", "frank@example.invalid", "synthetic-rekey-password", "https://example.invalid")
        val vaultId = a.vault!!.id

        // Re-key through the real Change passphrase screen.
        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Change master passphrase")
        DeviceTestHarness.awaitText(a, "CHANGE PASSPHRASE")
        DeviceTestHarness.type(a, "Current passphrase", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.type(a, "New passphrase (8+ characters)", NEW_PASS)
        DeviceTestHarness.type(a, "Repeat new passphrase", NEW_PASS)
        DeviceTestHarness.click(a, "Re-key vault")
        // Re-keying locks the session and shows the lock screen.
        assertTrue(DeviceTestHarness.waitUntil(40_000L) { !a.isOnShell() && a.vault == null })
        DeviceTestHarness.awaitText(a, "Locked")
        assertNull("a re-key must lock the session", a.sessionKeys)

        // The old passphrase no longer opens the vault...
        DeviceTestHarness.type(a, "Master passphrase", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.click(a, "Unlock")
        DeviceTestHarness.awaitText(a, "Wrong passphrase.", 25_000L)
        assertFalse("the old passphrase must be dead", a.isOnShell())

        // ...and the new passphrase opens it with the same data intact.
        DeviceTestHarness.type(a, "Master passphrase", NEW_PASS)
        DeviceTestHarness.click(a, "Unlock")
        assertTrue("the new passphrase must open the vault", DeviceTestHarness.waitUntil(25_000L) { a.isOnShell() })
        assertEquals(vaultId, a.vault!!.id)
        val login = a.vault!!.logins().firstOrNull { it.title == "Synthetic Rekey Login" }
        assertNotNull("data must survive a re-key", login)
        assertEquals("synthetic-rekey-password", login!!.password)

        // The store-level truth: the file opens with the new key, not the old.
        val bytes = store().vaultFile(vaultId).readBytes()
        assertTrue(
            VaultCodec.open(bytes, NEW_PASS.toCharArray(), null) is VaultCodec.OpenResult.Success
        )
        assertTrue(
            VaultCodec.open(bytes, VaultFlowDeviceTest.SYNTH_PASS.toCharArray(), null) is VaultCodec.OpenResult.WrongPassphrase
        )
    }

    @Test
    fun reKeyRejectsAWrongCurrentPassphraseAndLeavesTheVaultUnchanged() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Rekey Guard", VaultFlowDeviceTest.SYNTH_PASS)
        val vaultId = a.vault!!.id
        val before = store().vaultFile(vaultId).readBytes()

        DeviceTestHarness.click(a, "Settings")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "Change master passphrase")
        DeviceTestHarness.awaitText(a, "CHANGE PASSPHRASE")
        DeviceTestHarness.type(a, "Current passphrase", "synthetic-not-the-passphrase")
        DeviceTestHarness.type(a, "New passphrase (8+ characters)", NEW_PASS)
        DeviceTestHarness.type(a, "Repeat new passphrase", NEW_PASS)
        DeviceTestHarness.click(a, "Re-key vault")
        DeviceTestHarness.awaitText(a, "Current passphrase is not correct.", 25_000L)
        // The user stays on the re-key screen with the vault still unlocked: a
        // refused re-key must not lock them out or drop the session.
        assertTrue("the session must still be unlocked", a.vault != null)
        assertNotNull("the session keys must still be held", a.sessionKeys)
        assertNotNull("the autofill signal must still be published",
            `in`.evorez.vault.app.security.DeviceSession.activeVaultId(DeviceTestHarness.appContext))
        assertEquals("Synthetic Rekey Guard", a.vault!!.name)
        assertArrayEquals("the vault file must be byte-identical after a refused re-key", before, store().vaultFile(vaultId).readBytes())
    }

    // ------------------------------------------------------------- area 8
    // Notes and the Developer Vault.

    @Test
    fun encryptedNoteIsCreatedEditedAndItsVersionHistoryIsKept() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Notes", VaultFlowDeviceTest.SYNTH_PASS)

        // Create a note through the Notes tab editor.
        DeviceTestHarness.click(a, "Notes")
        DeviceTestHarness.idle()
        DeviceTestHarness.click(a, "New note")
        DeviceTestHarness.awaitText(a, "Save note")
        DeviceTestHarness.type(a, "Title", "Synthetic Private Note")
        DeviceTestHarness.type(a, "Kind (plain, markdown, checklist, code, secure)", "secure")
        DeviceTestHarness.type(a, "Write your note\u2026", "synthetic-first-note-body")
        DeviceTestHarness.click(a, "Save note")
        DeviceTestHarness.idle()
        val note = a.vault!!.notes().firstOrNull { it.title == "Synthetic Private Note" }
        assertNotNull("note must be saved", note)
        assertEquals("synthetic-first-note-body", note!!.content)
        assertEquals("secure", note.kind.wire)

        // Edit the note: the previous body must go into version history.
        DeviceTestHarness.onMain { a.render { a.showNoteEditor(it, note.id) } }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "Save note")
        DeviceTestHarness.type(a, "Write your note\u2026", "synthetic-second-note-body")
        DeviceTestHarness.click(a, "Save note")
        DeviceTestHarness.idle()
        val edited = a.vault!!.notes().first { it.title == "Synthetic Private Note" }
        assertEquals("synthetic-second-note-body", edited.content)
        assertTrue(
            "the previous body must be in version history",
            edited.versionHistory.any { it.content == "synthetic-first-note-body" }
        )
        // The notes tab renders the note; the list is not empty.
        DeviceTestHarness.click(a, "Notes")
        DeviceTestHarness.idle()
        assertTrue(DeviceTestHarness.hasTextContaining(a, "Synthetic Private Note"))

        // Notes are encrypted at rest, including their history.
        val raw = String(store().vaultFile(a.vault!!.id).readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("synthetic-first-note-body"))
        assertFalse(raw.contains("synthetic-second-note-body"))
        assertFalse(raw.contains("Synthetic Private Note"))
    }

    @Test
    fun developerProjectIsCreatedWithSecretsAndInstructionsThatStayEncrypted() {
        val a = launch()
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Developer", VaultFlowDeviceTest.SYNTH_PASS)

        DeviceTestHarness.clickView(a) { DeviceTestHarness.button(it, "+") }
        DeviceTestHarness.awaitText(a, "New item")
        DeviceTestHarness.clickView(a) { DeviceTestHarness.buttonContaining(it, "Developer project") }
        DeviceTestHarness.awaitText(a, "Save project")
        DeviceTestHarness.type(a, "Title", "Synthetic Dev Project")
        DeviceTestHarness.type(a, "Package name", "in.evorez.synthetic.dev")
        DeviceTestHarness.type(a, "Repository URL", "https://example.invalid/repo")
        DeviceTestHarness.type(a, "Development secrets (NAME=value, one per line)", "SYNTHETIC_API_KEY=synthetic-dev-secret-value")
        DeviceTestHarness.type(a, "Recovery instructions", "synthetic recovery steps for the developer vault")
        DeviceTestHarness.click(a, "Save project")
        DeviceTestHarness.idle()

        val project = a.vault!!.items.filterIsInstance<`in`.evorez.vault.core.model.DevProjectItem>()
            .firstOrNull { it.title == "Synthetic Dev Project" }
        assertNotNull("developer project must be saved", project)
        assertEquals("in.evorez.synthetic.dev", project!!.packageName)
        assertEquals("https://example.invalid/repo", project.repositoryUrl)
        assertEquals(1, project.developmentSecrets.size)
        assertEquals("SYNTHETIC_API_KEY", project.developmentSecrets.single().name)
        assertEquals("synthetic-dev-secret-value", project.developmentSecrets.single().value)
        assertTrue(project.developmentSecrets.single().protected)
        assertEquals("synthetic recovery steps for the developer vault", project.recoveryInstructions)

        // The Developer Vault screen masks secret values instead of showing them.
        DeviceTestHarness.onMain { a.render { a.showDevProject(it, project.id) } }
        DeviceTestHarness.idle()
        DeviceTestHarness.awaitText(a, "DEVELOPER PROJECT")
        assertTrue(DeviceTestHarness.hasText(a, "SYNTHETIC_API_KEY = ••••••••"))
        assertFalse(
            "the dev screen must not print a secret value",
            DeviceTestHarness.hasTextContaining(a, "synthetic-dev-secret-value")
        )
        // And the project's secrets are encrypted at rest.
        val raw = String(store().vaultFile(a.vault!!.id).readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("synthetic-dev-secret-value"))
        assertFalse(raw.contains("synthetic recovery steps"))
    }

    companion object {
        const val BACKUP_PASS = "synthetic-backup-passphrase"
        const val RESTORED_PASS = "synthetic-restored-passphrase"
        const val KDBX_PASS = "synthetic-kdbx-passphrase"
        const val NEW_PASS = "synthetic-new-vault-passphrase"
        const val RESTORE_ITERATIONS = 100_000

        /** The persisted "last backup" timestamp the app records. */
        fun lastBackupAt(): Long = `in`.evorez.vault.app.security.AndroidCrypto.lastBackupAt
    }
}
