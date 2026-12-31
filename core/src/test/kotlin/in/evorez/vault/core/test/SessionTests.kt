package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.session.ClipboardGuard
import `in`.evorez.vault.core.session.RecoveryKit
import `in`.evorez.vault.core.session.SessionManager

object SessionTests {

    private fun vault() = Vault(name = "V", items = listOf(LoginItem(title = "A", password = "p")))

    fun register() {

        Check.test("a new session starts locked and exposes no vault") {
            val s = SessionManager { 0L }
            Check.eq(SessionManager.State.LOCKED, s.state)
            Check.truth(s.current() == null)
            Check.eq(null, s.unlockedVaultId())
        }

        Check.test("unlock exposes the vault and lock drops it") {
            val s = SessionManager { 1000L }
            s.unlock(vault())
            Check.eq(SessionManager.State.UNLOCKED, s.state)
            Check.truth(s.current() != null)
            s.lock()
            Check.eq(SessionManager.State.LOCKED, s.state)
            Check.truth(s.current() == null, "the decrypted vault must be released on lock")
        }

        Check.test("activity extends the session and idle time locks it") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 60_000L
            s.unlock(vault())
            now = 30_000L
            Check.truth(!s.tick(), "30s idle must not lock a 60s timeout")
            s.touch()
            now = 80_000L
            Check.truth(!s.tick(), "activity should have extended the session")
            now = 141_000L
            Check.truth(s.tick(), "idle past the timeout must lock")
            Check.eq(SessionManager.State.LOCKED, s.state)
            Check.truth(s.current() == null)
        }

        Check.test("millisUntilLock counts down and is zero when locked") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 30_000L
            Check.eq(0L, s.millisUntilLock())
            s.unlock(vault())
            Check.eq(30_000L, s.millisUntilLock())
            now = 12_000L
            Check.eq(18_000L, s.millisUntilLock())
        }

        Check.test("timeout cannot be set below the minimum") {
            val s = SessionManager { 0L }
            s.autoLockTimeoutMillis = 1L
            Check.eq(SessionManager.MIN_TIMEOUT_MS, s.autoLockTimeoutMillis)
        }

        Check.test("leaving the app locks when lockOnBackground is set") {
            val s = SessionManager { 0L }
            s.lockOnBackground = true
            s.unlock(vault())
            Check.truth(s.onBackground())
            Check.eq(SessionManager.State.LOCKED, s.state)
        }

        Check.test("leaving the app keeps the session when lockOnBackground is off") {
            val s = SessionManager { 0L }
            s.lockOnBackground = false
            s.unlock(vault())
            Check.truth(!s.onBackground())
            Check.eq(SessionManager.State.UNLOCKED, s.state)
        }

        Check.test("a locked session refuses to accept a replacement vault") {
            val s = SessionManager { 0L }
            Check.truth(!s.replace(vault()), "a background writer must not resurrect a locked vault")
            Check.truth(s.current() == null)
            s.unlock(vault())
            val updated = vault().copy(name = "Renamed")
            Check.truth(s.replace(updated))
            Check.eq("Renamed", s.current()?.name)
        }

        Check.test("replace does not reset the inactivity timer") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 10_000L
            s.unlock(vault())
            now = 9_000L
            s.replace(vault().copy(name = "X"))
            now = 10_000L
            Check.truth(s.tick(), "replace must not count as user activity")
        }

        Check.test("touch on a locked session is a no-op") {
            var now = 0L
            val s = SessionManager { now }
            s.touch()
            now = 5_000L
            Check.truth(!s.tick())
            Check.eq(SessionManager.State.LOCKED, s.state)
        }

        Check.test("session info reports timings without secrets") {
            var now = 1_000L
            val s = SessionManager { now }
            s.unlock(vault())
            now = 6_000L
            val info = s.info()
            Check.eq(SessionManager.State.UNLOCKED, info.state)
            Check.eq(5_000L, info.unlockedForMillis)
            Check.eq(5_000L, info.idleMillis)
            Check.truth(info.vaultId != null)
        }

        Check.test("timeout presets are ordered and include the immediate option") {
            val presets = SessionManager.TIMEOUT_PRESETS
            Check.truth(presets.first().second == SessionManager.MIN_TIMEOUT_MS)
            Check.truth(presets.zipWithNext().all { (a, b) -> a.second < b.second })
        }

        // ------------------------------------------- hardening (Phase 1 review)
        Check.test("an unlocked session expires at the absolute lifetime cap even with activity") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 60_000L
            s.maxSessionMillis = 120_000L
            s.unlock(vault())
            now = 50_000L
            s.touch()
            now = 100_000L
            Check.truth(!s.tick(), "within lifetime and recently active")
            Check.truth(s.tick() == false)
            now = 121_000L
            s.touch() // even touching the screen cannot extend past the cap
            Check.truth(s.tick(), "past the absolute lifetime the session must lock")
            Check.eq(SessionManager.State.LOCKED, s.state)
            Check.eq(SessionManager.LockReason.MAX_LIFETIME, s.lastLockReason)
        }

        Check.test("lock records why it happened") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 10_000L
            s.unlock(vault())
            now = 10_000L
            Check.truth(s.tick())
            Check.eq(SessionManager.LockReason.IDLE_TIMEOUT, s.lastLockReason)
            s.unlock(vault())
            s.lock()
            Check.eq(SessionManager.LockReason.MANUAL, s.lastLockReason)
            s.unlock(vault())
            Check.eq(SessionManager.LockReason.NONE, s.lastLockReason)
        }

        Check.test("onForeground enforces expiry that elapsed while stopped (ticker was not running)") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 60_000L
            s.lockOnBackground = false
            s.unlock(vault())
            now = 200_000L // device slept / app stayed stopped
            Check.truth(s.onForeground(), "onResume must lock a session that expired while stopped")
            Check.eq(SessionManager.State.LOCKED, s.state)
            Check.eq(SessionManager.LockReason.IDLE_TIMEOUT, s.lastLockReason)
        }

        Check.test("onForeground keeps a live session and is a no-op when locked") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 60_000L
            Check.truth(!s.onForeground())
            s.unlock(vault())
            now = 30_000L
            Check.truth(!s.onForeground())
            Check.eq(SessionManager.State.UNLOCKED, s.state)
        }

        Check.test("lock-on-background stays suspended across a system picker but expiry still applies") {
            var now = 0L
            val s = SessionManager { now }
            s.lockOnBackground = true
            s.autoLockTimeoutMillis = 60_000L
            s.unlock(vault())
            s.beginExternalPicker()
            now = 5_000L
            Check.truth(!s.onBackground(), "a picker we launched must not lock the vault")
            Check.eq(SessionManager.State.UNLOCKED, s.state)
            s.endExternalPicker()
            // Expired during the picker: still locks.
            now = 70_000L
            s.beginExternalPicker()
            Check.truth(s.onBackground(), "an expired session locks even during a picker")
            Check.eq(SessionManager.State.LOCKED, s.state)
        }

        Check.test("after returning from a picker, a genuine background locks as usual") {
            var now = 0L
            val s = SessionManager { now }
            s.lockOnBackground = true
            s.autoLockTimeoutMillis = 60_000L
            s.unlock(vault())
            s.beginExternalPicker()
            s.endExternalPicker()
            now = 5_000L
            Check.truth(s.onBackground())
            Check.eq(SessionManager.LockReason.BACKGROUND, s.lastLockReason)
        }

        Check.test("millisUntilLock respects both the idle timeout and the lifetime cap") {
            var now = 0L
            val s = SessionManager { now }
            s.autoLockTimeoutMillis = 300_000L
            s.maxSessionMillis = 100_000L
            s.unlock(vault())
            Check.eq(100_000L, s.millisUntilLock(), "the lifetime cap is the sooner bound")
            now = 90_000L
            s.touch()
            Check.eq(10_000L, s.millisUntilLock())
        }

        // --------------------------------------------------------- clipboard
        Check.test("clipboard guard clears a copied secret after the timeout") {
            var now = 0L
            val g = ClipboardGuard { now }
            g.clearAfterMillis = 30_000L
            Check.truth(!g.shouldClear(), "nothing copied yet")
            g.copy()
            Check.truth(g.isActive())
            Check.eq(30_000L, g.remainingMillis())
            now = 29_999L
            Check.truth(!g.shouldClear())
            now = 30_000L
            Check.truth(g.shouldClear())
            g.markCleared()
            Check.truth(!g.isActive())
            Check.truth(!g.shouldClear())
        }

        // -------------------------------------------------------- recovery kit
        Check.test("recovery codes are unique, grouped and from an unambiguous alphabet") {
            val codes = RecoveryKit.generateCodes(10)
            Check.eq(10, codes.size)
            Check.eq(10, codes.toSet().size)
            for (c in codes) {
                Check.truth(Regex("^[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$").matches(c), "bad code format: $c")
                for (bad in "01IO") Check.truth(!c.contains(bad), "ambiguous character in $c")
            }
        }

        Check.test("recovery code hashing is salted, normalised and one-way") {
            val salt = RecoveryKit.newSalt()
            val code = "ABCD-EFGH-JKLM-NPQR"
            val h1 = RecoveryKit.hash(code, salt)
            val h2 = RecoveryKit.hash("abcd efgh jklm npqr", salt)
            Check.eq(h1, h2, "case, dashes and spaces must not matter")
            val otherSalt = RecoveryKit.newSalt()
            Check.truth(RecoveryKit.hash(code, otherSalt) != h1, "a different salt must change the hash")
            Check.truth(!h1.contains("ABCD"), "the hash must not contain the code")
            Check.eq(64, h1.length)
        }

        Check.test("recovery codes cannot be requested in implausible counts") {
            Check.truth(Check.fails { RecoveryKit.generateCodes(0) } != null)
            Check.truth(Check.fails { RecoveryKit.generateCodes(50) } != null)
        }
    }
}
