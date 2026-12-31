package `in`.evorez.vault.core.session

import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.model.now
import `in`.evorez.vault.core.util.Bytes

/**
 * Session and auto-lock policy.
 *
 * The session object never keeps the master passphrase.  Unlocking produces an
 * in-memory [Vault] only; locking drops every reference to it.  The timeout
 * logic is a pure state machine so it can be tested on a bare JVM, and the
 * Android layer feeds it lifecycle events and a clock.
 */
class SessionManager(
    private val clock: () -> Long = { now() }
) {
    enum class State { LOCKED, UNLOCKED }

    /** Why the last lock happened; shown on the lock screen and in the audit log. */
    enum class LockReason { NONE, MANUAL, IDLE_TIMEOUT, BACKGROUND, MAX_LIFETIME, REKEY, DESTROY }

    private var vault: Vault? = null
    private var vaultId: String? = null
    private var unlockedAt: Long = 0L
    private var lastActivityAt: Long = 0L
    private var timeoutMillis: Long = DEFAULT_TIMEOUT_MS
    private var suspendedForPicker = false

    var state: State = State.LOCKED
        private set

    var lastLockReason: LockReason = LockReason.NONE
        private set

    /** How long the vault stays open without interaction. */
    var autoLockTimeoutMillis: Long
        get() = timeoutMillis
        set(value) {
            timeoutMillis = value.coerceAtLeast(MIN_TIMEOUT_MS)
        }

    /**
     * Hard ceiling on a single unlocked session, independent of activity.
     * Even a user who keeps touching the screen is re-authenticated after this
     * long. Defaults to 12 hours; tests set it directly.
     */
    var maxSessionMillis: Long = DEFAULT_MAX_SESSION_MS
        set(value) { field = value.coerceAtLeast(MIN_TIMEOUT_MS) }

    /** Set when the user enabled "lock on leaving the app". */
    var lockOnBackground: Boolean = true

    fun unlock(vault: Vault) {
        this.vault = vault
        this.vaultId = vault.id
        this.unlockedAt = clock()
        this.lastActivityAt = this.unlockedAt
        this.state = State.UNLOCKED
        this.lastLockReason = LockReason.NONE
        this.suspendedForPicker = false
    }

    /**
     * Locks immediately and drops the decrypted vault reference.
     * [reason] defaults to a manual lock; internal paths pass a specific one.
     */
    fun lock(reason: LockReason = LockReason.MANUAL) {
        vault = null
        state = State.LOCKED
        lastActivityAt = 0L
        unlockedAt = 0L
        lastLockReason = reason
        suspendedForPicker = false
    }

    /**
     * The app is launching a system picker (document picker, certificate
     * picker) that will background us on purpose. A normal `onStop` would lock
     * the vault and leave the picker's result going to a locked screen, so the
     * UI brackets the picker with [beginExternalPicker] / [endExternalPicker].
     * Only the background-lock rule is suspended; the idle timer keeps running.
     */
    fun beginExternalPicker() {
        suspendedForPicker = true
    }

    fun endExternalPicker() {
        suspendedForPicker = false
        // Returning from a picker is user activity, but never bypasses expiry.
        if (state == State.UNLOCKED) lastActivityAt = clock()
    }

    /** The currently unlocked vault, or null when locked. */
    fun current(): Vault? = vault

    fun unlockedVaultId(): String? = vaultId

    /**
     * Replaces the in-memory vault (after an edit) without disturbing the
     * session timers.  Refuses when the session is locked, which makes it
     * impossible for a background task to resurrect a locked vault.
     */
    fun replace(vault: Vault): Boolean {
        if (state != State.UNLOCKED) return false
        this.vault = vault
        return true
    }

    /** Records user interaction, extending the session. */
    fun touch() {
        if (state == State.UNLOCKED) lastActivityAt = clock()
    }

    /**
     * Applies the inactivity policy.  Returns true when this call caused a
     * lock (so the caller can navigate to the lock screen).
     */
    fun tick(): Boolean {
        if (state != State.UNLOCKED) return false
        val now = clock()
        if (maxSessionMillis > 0 && now - unlockedAt >= maxSessionMillis) {
            lock(LockReason.MAX_LIFETIME)
            return true
        }
        val idle = now - lastActivityAt
        if (idle >= timeoutMillis) {
            lock(LockReason.IDLE_TIMEOUT)
            return true
        }
        return false
    }

    /** Called from onStop(). */
    fun onBackground(): Boolean {
        if (state != State.UNLOCKED) return false
        if (suspendedForPicker) {
            // A system picker we launched ourselves; keep the session for the
            // result, but never let it outlive its absolute expiry.
            return applyExpiryOnly()
        }
        if (lockOnBackground) {
            lock(LockReason.BACKGROUND)
            return true
        }
        return applyExpiryOnly()
    }

    /**
     * Called from onResume(). The ticker does not run while the device sleeps
     * or the app is stopped, so expiry is re-checked here before any unlocked
     * UI can be shown. Returns true when this call locked the session.
     */
    fun onForeground(): Boolean {
        if (state != State.UNLOCKED) return false
        return applyExpiryOnly() || tick()
    }

    private fun applyExpiryOnly(): Boolean {
        if (state != State.UNLOCKED) return false
        val now = clock()
        if (maxSessionMillis > 0 && now - unlockedAt >= maxSessionMillis) {
            lock(LockReason.MAX_LIFETIME)
            return true
        }
        if (now - lastActivityAt >= timeoutMillis) {
            lock(LockReason.IDLE_TIMEOUT)
            return true
        }
        return false
    }

    fun millisUntilLock(): Long {
        if (state != State.UNLOCKED) return 0L
        val now = clock()
        val idleLeft = (timeoutMillis - (now - lastActivityAt)).coerceAtLeast(0L)
        if (maxSessionMillis <= 0) return idleLeft
        val lifeLeft = (maxSessionMillis - (now - unlockedAt)).coerceAtLeast(0L)
        return minOf(idleLeft, lifeLeft)
    }

    fun unlockedForMillis(): Long =
        if (state == State.UNLOCKED) (clock() - unlockedAt).coerceAtLeast(0L) else 0L

    /** A snapshot for the Security screen; contains no secrets. */
    data class Info(
        val state: State,
        val vaultId: String?,
        val unlockedForMillis: Long,
        val idleMillis: Long,
        val timeoutMillis: Long,
        val lockOnBackground: Boolean
    )

    fun info(): Info = Info(
        state = state,
        vaultId = vaultId,
        unlockedForMillis = unlockedForMillis(),
        idleMillis = if (state == State.UNLOCKED) clock() - lastActivityAt else 0L,
        timeoutMillis = timeoutMillis,
        lockOnBackground = lockOnBackground
    )

    companion object {
        const val DEFAULT_TIMEOUT_MS = 60_000L
        const val MIN_TIMEOUT_MS = 5_000L
        const val DEFAULT_MAX_SESSION_MS = 12L * 60L * 60L * 1000L

        /** The presets offered in Settings (ms). */
        val TIMEOUT_PRESETS: List<Pair<String, Long>> = listOf(
            "Immediately" to MIN_TIMEOUT_MS,
            "1 minute" to 60_000L,
            "5 minutes" to 300_000L,
            "15 minutes" to 900_000L,
            "30 minutes" to 1_800_000L
        )
    }
}

/**
 * A short-lived copy/paste guard.  The Android layer calls [copy] to place a
 * secret on the clipboard and schedules [clearIfDue]; the clipboard is wiped
 * after [clearAfterMillis] regardless of what the user does with it.
 */
class ClipboardGuard(private val clock: () -> Long = { now() }) {

    var clearAfterMillis: Long = 30_000L
    private var copiedAt: Long = 0L
    private var active: Boolean = false

    fun copy() {
        copiedAt = clock()
        active = true
    }

    /** True when the clipboard should be cleared now. */
    fun shouldClear(): Boolean = active && clock() - copiedAt >= clearAfterMillis

    fun markCleared() {
        active = false
        copiedAt = 0L
    }

    fun isActive(): Boolean = active

    fun remainingMillis(): Long =
        if (!active) 0L else (clearAfterMillis - (clock() - copiedAt)).coerceAtLeast(0L)
}

/**
 * Generates and checks recovery codes for the vault itself.  They are only ever
 * shown once, at creation time; the caller stores a salted hash, never the code.
 */
object RecoveryKit {

    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun generateCodes(count: Int = 10, groups: Int = 3, groupLength: Int = 4): List<String> {
        require(count in 1..20)
        val codes = LinkedHashSet<String>()
        while (codes.size < count) {
            val sb = StringBuilder()
            for (g in 0 until groups) {
                if (g > 0) sb.append('-')
                for (i in 0 until groupLength) sb.append(ALPHABET[`in`.evorez.vault.core.util.Rng.nextInt(ALPHABET.length)])
            }
            codes += sb.toString()
        }
        return codes.toList()
    }

    fun normalise(code: String): String = code.uppercase().replace("-", "").replace(" ", "")

    /** SHA-256(salt || normalised code) — the only form that is persisted. */
    fun hash(code: String, salt: ByteArray): String {
        val normalised = normalise(code).toByteArray(Charsets.UTF_8)
        return Bytes.toHex(`in`.evorez.vault.core.crypto.Crypto.sha256(salt, normalised))
    }

    fun newSalt(): ByteArray = Bytes.random(16)
}
