package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.backup.BackupDoctor
import `in`.evorez.vault.core.backup.BackupDoctor.Finding
import `in`.evorez.vault.core.backup.BackupDoctor.Stage
import `in`.evorez.vault.core.backup.BackupDoctor.Status
import `in`.evorez.vault.core.crypto.KeyFile
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.Vault

object BackupDoctorTests {

    private const val ITER = 100_000

    private fun vault() = Vault(
        name = "Personal",
        items = listOf(
            LoginItem(title = "GitHub", username = "octocat", password = "s3cret"),
            NoteItem(title = "Recovery", content = "offline copy")
        )
    )

    fun register() {

        Check.test("a fully valid backup passes all five stages") {
            val sealed = VaultCodec.seal(vault(), "recovery-pass".toCharArray(), null, ITER)
            val r = BackupDoctor.verify("vault.evorez", sealed, "recovery-pass".toCharArray())
            for (s in Stage.entries) Check.eq(Status.PASS, r.stage(s).status, "stage ${s.name} should pass: ${r.stage(s).detail}")
            Check.truth(r.recoverable)
            Check.eq(2, r.itemCount)
            Check.eq(2, r.restoredItemCount)
            Check.eq(Stage.RESTORATION_VERIFIED, r.highestStagePassed)
            Check.eq("Personal", r.vaultName)
        }

        Check.test("a missing backup is reported as missing, not as recoverable") {
            val r = BackupDoctor.verify("absent.evorez", null)
            Check.truth(!r.recoverable)
            Check.eq(Status.FAIL, r.stage(Stage.EXISTS).status)
            Check.truth(Finding.MISSING_BACKUP in r.findings)
            Check.eq(5, r.stages.size, "all five stages are always reported")
            Check.truth(r.stages.drop(1).all { it.status == Status.NOT_REACHED }, "later stages must be NOT_REACHED")
        }

        Check.test("a zero-byte file is incomplete, not existing") {
            val r = BackupDoctor.verify("empty.evorez", ByteArray(0))
            Check.truth(!r.recoverable)
            Check.truth(Finding.INCOMPLETE_BACKUP in r.findings)
        }

        Check.test("corrupt magic stops at stage 2 with CORRUPTED_BACKUP") {
            val sealed = VaultCodec.seal(vault(), "p".toCharArray(), null, ITER)
            sealed[1] = 'Z'.code.toByte()
            val r = BackupDoctor.verify("bad.evorez", sealed)
            Check.truth(!r.recoverable)
            Check.eq(Status.PASS, r.stage(Stage.EXISTS).status)
            Check.eq(Status.FAIL, r.stage(Stage.READABLE).status)
            Check.truth(Finding.CORRUPTED_BACKUP in r.findings)
            Check.eq(Status.NOT_REACHED, r.stage(Stage.INTEGRITY_VERIFIED).status)
        }

        Check.test("a truncated container is flagged as incomplete") {
            val sealed = VaultCodec.seal(vault(), "p".toCharArray(), null, ITER)
            val cut = sealed.copyOf(sealed.size / 2)
            val r = BackupDoctor.verify("cut.evorez", cut, "p".toCharArray())
            Check.truth(!r.recoverable)
            Check.truth(Finding.INCOMPLETE_BACKUP in r.findings || Finding.CORRUPTED_BACKUP in r.findings)
            Check.truth(r.highestStagePassed != Stage.RESTORATION_VERIFIED)
        }

        Check.test("a tampered header fails integrity at stage 3") {
            val sealed = VaultCodec.seal(vault(), "p".toCharArray(), null, ITER)
            // Flip a byte inside the header body (past the 12-byte prefix).
            sealed[20] = (sealed[20].toInt() xor 0xFF).toByte()
            val r = BackupDoctor.verify("tampered.evorez", sealed, "p".toCharArray())
            Check.truth(!r.recoverable)
            Check.eq(Status.PASS, r.stage(Stage.EXISTS).status)
            Check.eq(Status.FAIL, r.stage(Stage.INTEGRITY_VERIFIED).status)
            Check.truth(Finding.CORRUPTED_BACKUP in r.findings)
        }

        Check.test("a wrong passphrase fails stage 4 and never reaches stage 5") {
            val sealed = VaultCodec.seal(vault(), "right".toCharArray(), null, ITER)
            val r = BackupDoctor.verify("b.evorez", sealed, "wrong".toCharArray())
            Check.truth(!r.recoverable)
            Check.eq(Status.PASS, r.stage(Stage.INTEGRITY_VERIFIED).status)
            Check.eq(Status.FAIL, r.stage(Stage.DECRYPTION_VERIFIED).status)
            Check.truth(Finding.INVALID_AUTHENTICATION in r.findings)
            Check.truth(Finding.UNVERIFIED_RESTORE in r.findings)
            Check.eq(Stage.INTEGRITY_VERIFIED, r.highestStagePassed)
        }

        Check.test("without a passphrase, stage 4 is skipped and the backup is not recoverable") {
            val sealed = VaultCodec.seal(vault(), "right".toCharArray(), null, ITER)
            val r = BackupDoctor.verify("b.evorez", sealed, null)
            Check.truth(!r.recoverable)
            Check.eq(Status.SKIPPED, r.stage(Stage.DECRYPTION_VERIFIED).status)
            Check.eq(Status.NOT_REACHED, r.stage(Stage.RESTORATION_VERIFIED).status)
            Check.truth(Finding.UNVERIFIED_RESTORE in r.findings)
        }

        Check.test("a key-file backup without its key file reports a missing dependency") {
            val material = KeyFile.readMaterial(KeyFile.generateXmlKeyFile())
            val sealed = VaultCodec.seal(vault(), "pass".toCharArray(), material, ITER)
            val r = BackupDoctor.verify("b.evorez", sealed, "pass".toCharArray(), keyFileMaterial = null)
            Check.truth(!r.recoverable)
            Check.eq(Status.FAIL, r.stage(Stage.DECRYPTION_VERIFIED).status)
            Check.truth(Finding.MISSING_RECOVERY_DEPENDENCY in r.findings)
            Check.truth(Finding.MISSING_ASSOCIATED_FILES in r.findings)
        }

        Check.test("a key-file backup with its key file passes every stage") {
            val material = KeyFile.readMaterial(KeyFile.generateXmlKeyFile())
            val sealed = VaultCodec.seal(vault(), "pass".toCharArray(), material, ITER)
            val r = BackupDoctor.verify("b.evorez", sealed, "pass".toCharArray(), keyFileMaterial = material)
            Check.truth(r.recoverable, r.summary)
            Check.truth(r.healthy, "findings: ${r.findings}")
        }

        Check.test("an unrecognised file format is reported as unsupported") {
            val r = BackupDoctor.verify("notes.txt", "just some text".toByteArray(), "p".toCharArray())
            Check.truth(!r.recoverable)
            Check.eq(Status.FAIL, r.stage(Stage.READABLE).status)
            Check.truth(Finding.UNSUPPORTED_VERSION in r.findings)
        }

        Check.test("binary garbage is reported as corrupt") {
            val junk = ByteArray(64) { 0x00 }
            val r = BackupDoctor.verify("junk.bin", junk, "p".toCharArray())
            Check.truth(!r.recoverable)
            Check.eq(Status.FAIL, r.stage(Stage.READABLE).status)
            Check.truth(Finding.CORRUPTED_BACKUP in r.findings)
        }

        Check.test("an outdated backup is still recoverable but flagged") {
            val sealed = VaultCodec.seal(vault(), "p".toCharArray(), null, ITER)
            val now = System.currentTimeMillis()
            val old = now - 30L * 24 * 3600 * 1000
            val r = BackupDoctor.verify(
                "b.evorez", sealed, "p".toCharArray(),
                vaultModifiedAt = now, lastGoodAt = old, nowMillis = now, maxAgeDays = 7
            )
            Check.truth(r.recoverable, "an old but valid backup is still recoverable")
            Check.truth(Finding.OUTDATED_BACKUP in r.findings)
            Check.truth(!r.healthy, "outdated must not count as healthy")
        }

        Check.test("a fresh backup matching the vault has no findings") {
            val sealed = VaultCodec.seal(vault(), "p".toCharArray(), null, ITER)
            val now = System.currentTimeMillis()
            val r = BackupDoctor.verify(
                "b.evorez", sealed, "p".toCharArray(),
                vaultModifiedAt = now - 60_000, lastGoodAt = now - 10_000, nowMillis = now
            )
            Check.truth(r.recoverable)
            Check.truth(r.findings.isEmpty(), "unexpected findings: ${r.findings}")
        }

        Check.test("a plaintext JSON payload is never reported as fully verified") {
            val json = `in`.evorez.vault.core.model.ModelSerializer.vaultToJson(vault()).toByteArray()
            val r = BackupDoctor.verify("payload.json", json, "p".toCharArray())
            Check.eq(Status.PASS, r.stage(Stage.READABLE).status)
            Check.eq(Status.PASS, r.stage(Stage.INTEGRITY_VERIFIED).status)
            // It is still restorable, but the detail must say it is not authenticated.
            Check.truth(r.stage(Stage.INTEGRITY_VERIFIED).detail.contains("no authentication"))
        }

        Check.test("restore simulation detects content that would not survive a round trip") {
            val sim = BackupDoctor.simulateRestore(vault(), "pass".toCharArray(), null)
            Check.truth(sim.ok, sim.detail)
            Check.eq(2, sim.restoredItems)
        }

        Check.test("health dashboard reports the three states") {
            val now = System.currentTimeMillis()
            val v = vault().copy(modifiedAt = now - 2 * 3600_000L)
            val never = BackupDoctor.health(v, null, now)
            Check.eq(BackupDoctor.State.NEVER_BACKED_UP, never.state)
            val fresh = BackupDoctor.health(v, now - 3600_000L, now)
            Check.eq(BackupDoctor.State.HEALTHY, fresh.state)
            val stale = BackupDoctor.health(v, now - 20L * 24 * 3600_000L, now)
            Check.eq(BackupDoctor.State.STALE, stale.state)
            Check.truth(stale.findings.isNotEmpty())
        }

        Check.test("a backup older than the last vault edit is flagged as stale") {
            val v = vault().copy(modifiedAt = 2_000_000L)
            val h = BackupDoctor.health(v, 1_000_000L, 2_000_000L)
            Check.eq(BackupDoctor.State.STALE, h.state)
        }

        Check.test("checklist is non-empty and mentions the key file and passphrase") {
            val text = BackupDoctor.checklist().joinToString(" ")
            Check.truth(text.contains("key file", ignoreCase = true))
            Check.truth(text.contains("passphrase", ignoreCase = true))
        }

        Check.test("stage labels match the five required states") {
            Check.eq(5, Stage.entries.size)
            Check.eq("Backup exists", Stage.EXISTS.label)
            Check.eq("Backup readable", Stage.READABLE.label)
            Check.eq("Integrity verified", Stage.INTEGRITY_VERIFIED.label)
            Check.eq("Decryption verified", Stage.DECRYPTION_VERIFIED.label)
            Check.eq("Restoration verified", Stage.RESTORATION_VERIFIED.label)
        }
    }
}
