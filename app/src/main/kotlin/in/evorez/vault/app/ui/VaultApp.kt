package `in`.evorez.vault.app.ui

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.core.audit.AuditLog
import `in`.evorez.vault.core.crypto.Crypto
import `in`.evorez.vault.core.format.VaultCodec
import `in`.evorez.vault.core.model.Vault
import `in`.evorez.vault.core.util.Bytes
import `in`.evorez.vault.core.session.SessionManager

/**
 * The one Activity of the app.
 *
 * It owns the session, the unlocked vault and the navigation state, and swaps
 * the whole view tree between screens.  Keeping navigation in a single
 * Activity means a lock is simply "render the lock screen", which is the
 * safest possible way to guarantee that no decrypted view survives a lock.
 */
open class VaultApp : Activity() {

    lateinit var store: `in`.evorez.vault.app.data.VaultStore
        private set

    val session = SessionManager()

    /** Session keys for the unlocked vault; wiped on lock. */
    private var keys: VaultCodec.SessionKeys? = null

    /** The live derived keys for the unlocked session (needed for e.g. biometric enrolment). */
    val sessionKeys: VaultCodec.SessionKeys?
        get() = keys

    /** In-memory audit trail for the current session. */
    var audit: List<AuditLog.Entry> = emptyList()

    var vault: Vault? = null

    var activeVaultId: String? = null

    /** Which top-level tab is showing: 0 Home, 1 Vault, 2 Notes, 3 Security, 4 Settings. */
    var tab: Int = 0

    var root: FrameLayout? = null
    private var ticker: Runnable? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Current screen renderer. */
    private var screen: (FrameLayout) -> Unit = { showLock(it) }

    /** True when the presented screen is the main tabbed shell. */
    private var shellShown: Boolean = false

    /** True when the presented screen is the main tabbed shell. */
    fun isOnShell(): Boolean = shellShown && vault != null

    /** Called by showShell once it has begun rendering the shell. */
    internal fun markOnShell() {
        shellShown = true
    }

    // ------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidCrypto.init(this)
        Ui.Colors.mode = AndroidCrypto.themeMode
        val accent = AndroidCrypto.accentIndex.coerceIn(0, Ui.ACCENTS.size - 1)
        Ui.Colors.accent = Ui.ACCENTS[accent].second
        store = `in`.evorez.vault.app.data.VaultStore(this)
        session.autoLockTimeoutMillis = AndroidCrypto.autoLockMillis
        session.lockOnBackground = AndroidCrypto.lockOnBackground

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val frame = FrameLayout(this)
        frame.setBackgroundColor(Ui.Colors.background)
        root = frame
        setContentView(frame)

        // Resume the last vault's lock screen when one exists, otherwise onboard.
        val summaries = store.summarise()
        val lastId = AndroidCrypto.lastVaultId?.takeIf { id -> summaries.any { it.id == id } }
        activeVaultId = lastId ?: summaries.firstOrNull()?.id
        if (activeVaultId != null) {
            render { showLock(it) }
        } else {
            render { showOnboarding(it) }
        }
    }

    override fun onStop() {
        // A screen-held resource (camera preview) must not keep running once
        // the activity is no longer visible, regardless of the lock policy.
        onScreenLeave?.let { leave ->
            onScreenLeave = null
            runCatching { leave() }
        }
        super.onStop()
        if (session.onBackground()) {
            handleSessionLocked()
        }
    }

    /**
     * The ticker does not run while the app is stopped or the device sleeps, so
     * expiry is enforced again here before any unlocked UI can be shown.
     */
    override fun onResume() {
        super.onResume()
        if (session.onForeground()) {
            handleSessionLocked()
            return
        }
        // If the AutofillService queued an origin-verified save while we were
        // in the background, surface it for explicit confirmation now.
        runCatching { root?.let { showPendingAutosaveIfAny(it) } }
    }

    override fun onDestroy() {
        stopTicker()
        wipeKeys()
        super.onDestroy()
    }

    /** Common lock tail: wipe keys, clear signal/autofill, show the lock screen. */
    private fun handleSessionLocked() {
        val reason = session.lastLockReason
        if (reason == SessionManager.LockReason.IDLE_TIMEOUT || reason == SessionManager.LockReason.MAX_LIFETIME) {
            // Best effort: the audit write needs the keys, so record before wiping.
            audit = AuditLog.record(
                audit,
                if (reason == SessionManager.LockReason.IDLE_TIMEOUT) AuditLog.Event.VAULT_AUTO_LOCKED else AuditLog.Event.VAULT_LOCKED,
                vault?.name ?: "",
                detail = reason.name
            )
            persistAudit()
        }
        wipeKeys()
        vault = null
        stopTicker()
        render { showLock(it) }
    }

    /**
     * Runs a system picker (document / certificate picker) without the
     * background-lock rule firing on the temporary stop it causes. The idle
     * timer and absolute expiry still apply.
     */
    fun launchExternalPicker(intent: android.content.Intent, requestCode: Int) {
        session.beginExternalPicker()
        @Suppress("DEPRECATION")
        startActivityForResult(intent, requestCode)
    }

    /** Called from onActivityResult before handling the picked data. */
    fun pickerReturned() {
        session.endExternalPicker()
    }

    /** Any user interaction keeps the session alive. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        session.touch()
        return super.dispatchTouchEvent(ev)
    }

    private fun startTicker() {
        stopTicker()
        val r = object : Runnable {
            override fun run() {
                if (session.state == SessionManager.State.UNLOCKED && session.tick()) {
                    handleSessionLocked()
                    return
                }
                // Screens that need a live clock register a callback here.
                onTick?.invoke()
                handler.postDelayed(this, 1000L)
            }
        }
        ticker = r
        handler.postDelayed(r, 1000L)
    }

    private fun stopTicker() {
        ticker?.let { handler.removeCallbacks(it) }
        ticker = null
    }

    /** Set by screens that render a countdown (authenticator, session timer). */
    var onTick: (() -> Unit)? = null

    /**
     * Set by a screen that holds a one-shot resource (e.g. the camera preview
     * in the QR scanner). Runs on every navigation away from that screen and
     * on a session lock, so the resource is never left running in the
     * background.
     */
    var onScreenLeave: (() -> Unit)? = null

    // ------------------------------------------------------------ navigation

    /** Replaces the whole screen. Always tears down any previous screen's resource. */
    fun render(block: (FrameLayout) -> Unit) {
        val frame = root ?: return
        shellShown = false
        onTick = null
        onScreenLeave?.let { leave ->
            onScreenLeave = null
            runCatching { leave() }
        }
        frame.removeAllViews()
        screen = block
        block(frame)
    }

    fun rerender() {
        render(screen)
    }

    /**
     * Returns to the main shell (optionally selecting a tab).  Every
     * "save / cancel / back" action goes through here so that a finished
     * editor never re-opens itself.
     */
    fun goHome(targetTab: Int = tab) {
        tab = targetTab
        render { showShell(it) }
    }

    /**
     * Replaces the master passphrase (and optionally the key file) for the
     * active vault.
     *
     * Order matters and is the safe one:
     *  1. seal the vault under the new secret and prove the new bytes open;
     *  2. write the key file (if one is supplied) before the vault references it;
     *  3. atomically replace the vault file;
     *  4. drop every cached unlock path that was tied to the old passphrase:
     *     the biometric envelope (its keys are stale) and the autofill cache.
     * A failure at step 1 or 3 leaves the old file untouched.
     */
    fun rekeyVault(newPassphrase: CharArray, newKeyFileMaterial: ByteArray?, newKeyFileXml: ByteArray?): Boolean {
        val current = vault ?: return false
        val updated = current.copy(modifiedAt = System.currentTimeMillis())
        val bytes = VaultCodec.seal(updated, newPassphrase, newKeyFileMaterial, Crypto.DEFAULT_ITERATIONS)
        if (VaultCodec.open(bytes, newPassphrase, newKeyFileMaterial) !is VaultCodec.OpenResult.Success) return false
        val keyId = store.keyFileIdFor(current.id)
        if (newKeyFileXml != null && newKeyFileMaterial != null) {
            if (!store.saveKeyFile(keyId, newKeyFileXml)) return false
        } else {
            // Re-keyed without a key file: the old one must not linger and be
            // silently reusable. best-effort removal.
            runCatching { store.deleteKeyFile(keyId) }
        }
        return if (store.replaceVaultFile(current.id, bytes)) {
            // Session keys derived from the old passphrase must not survive a re-key.
            wipeKeys()
            session.lock(SessionManager.LockReason.REKEY)
            vault = null
            stopTicker()
            render { showLock(it) }
            true
        } else {
            false
        }
    }

    fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // -------------------------------------------------------------- sessions

    /**
     * Unlocks the vault from an already-derived key envelope (biometric
     * convenience path).  The container is re-opened and fully verified with
     * those keys -- if the payload tag does not check out nothing is unlocked.
     */
    fun onUnlockedWithKeys(vaultId: String, keys: VaultCodec.SessionKeys): Boolean {
        val result = store.loadWithKeys(vaultId, keys)
        return if (result is `in`.evorez.vault.app.data.VaultStore.LoadResult.Opened) {
            // Safety net: never keep an envelope for a different vault.
            if (AndroidCrypto.biometricVaultId(this) != vaultId) {
                AndroidCrypto.clearBiometricEnvelope(this)
            }
            onUnlocked(result.vault, result.keys)
            true
        } else {
            keys.wipe()
            false
        }
    }

    fun onUnlocked(vault: Vault, keys: VaultCodec.SessionKeys) {
        this.vault = vault
        this.keys = keys
        this.activeVaultId = vault.id
        this.tab = 0
        session.unlock(vault)
        AndroidCrypto.lastVaultId = vault.id
        audit = AuditLog.record(audit, AuditLog.Event.VAULT_OPENED, vault.name)
        persistAudit()
        // Publish the "unlocked" signal for the AutofillService. This is only a
        // time-bounded flag plus an in-memory vault reference; see DeviceSession.
        DeviceSession.publishUnlocked(this, vault.id, AndroidCrypto.isHardwareBacked())
        `in`.evorez.vault.app.autofill.AutofillSessionCache.publish(vault.id, vault)
        `in`.evorez.vault.app.credentials.SessionKeyCache.publish(vault.id, keys)
        startTicker()
        render { showShell(it) }
    }

    fun lock() {
        if (vault != null) {
            audit = AuditLog.record(audit, AuditLog.Event.VAULT_LOCKED, vault?.name ?: "")
        }
        session.lock()
        wipeKeys()
        vault = null
        stopTicker()
        render { showLock(it) }
    }

    private fun wipeKeys() {
        keys?.wipe()
        keys = null
        audit = emptyList()
        onTick = null
        // Any lock path (manual, auto-lock, background) closes autofill too.
        DeviceSession.clear(this)
        `in`.evorez.vault.app.autofill.AutofillSessionCache.clear()
        `in`.evorez.vault.app.credentials.SessionKeyCache.clear()
        clearTransientSecrets()
    }

    /**
     * Drops every plaintext artefact that a picker or editor may have left in
     * process memory (imported CSV data, a pending attachment, a pending
     * certificate, the restore buffer). Called on every lock path so a locked
     * vault never leaves unencrypted credentials lying in static fields.
     */
    private fun clearTransientSecrets() {
        pendingImportBytes?.let { Bytes.wipe(it) }
        pendingImportBytes = null
        pendingImportName = ""
        pendingRestoreBytes?.let { Bytes.wipe(it) }
        pendingRestoreBytes = null
        pendingRestoreName = ""
        pendingAttachment = null
        pendingAttachmentBytes?.let { Bytes.wipe(it) }
        pendingAttachmentBytes = null
        pendingAttachmentName = ""
        pendingCertBytes?.let { Bytes.wipe(it) }
        pendingCertBytes = null
        pendingDevProjectId = null
        // A scanned or pasted otpauth URI holds a plaintext OTP secret.
        pendingQrUri = null
        pendingQrScanHint = ""
        authenticatorTargetGroup = null
        // Any queued autosave from the AutofillService dies with the session.
        clearPendingAutosave()
    }

    /**
     * Saves the current vault in memory.  Edits are always written through the
     * session keys; if that fails the caller is told, and the in-memory vault
     * is not silently treated as saved.
     */
    fun saveVault(): Boolean {
        val current = vault ?: return false
        val k = keys ?: return false
        val updated = current.copy(modifiedAt = System.currentTimeMillis())
        val ok = store.saveWithKeys(updated, k)
        if (ok) {
            vault = updated
            `in`.evorez.vault.app.autofill.AutofillSessionCache.refresh(updated)
        }
        return ok
    }

    fun edit(block: (Vault) -> Vault): Boolean {
        val current = vault ?: return false
        vault = block(current).copy(modifiedAt = System.currentTimeMillis())
        `in`.evorez.vault.app.autofill.AutofillSessionCache.refresh(vault!!)
        return saveVault()
    }

    fun record(event: AuditLog.Event, subject: String, detail: String = "") {
        audit = AuditLog.record(audit, event, subject, detail = detail)
        persistAudit()
    }

    private fun persistAudit() {
        val k = keys ?: return
        runCatching { store.saveAudit(audit, k) }
    }

    // --------------------------------------------------------------- helpers

    fun scroll(child: View): ScrollView = ScrollView(this).apply {
        isFillViewport = true
        addView(child)
    }

    fun column(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(Ui.dp(this@VaultApp, 20f), Ui.dp(this@VaultApp, 18f), Ui.dp(this@VaultApp, 20f), Ui.dp(this@VaultApp, 40f))
    }

    fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun field(hint: String, value: String = "", password: Boolean = false, multiline: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            textSize = 15f
            setTextColor(Ui.Colors.textPrimary)
            setHintTextColor(Ui.Colors.textTertiary)
            background = Ui.glass(this@VaultApp, 14f, 0x1AFFFFFF)
            setPadding(Ui.dp(this@VaultApp, 14f), Ui.dp(this@VaultApp, 12f), Ui.dp(this@VaultApp, 14f), Ui.dp(this@VaultApp, 12f))
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 3
                gravity = Gravity.TOP or Gravity.START
            }
            setSingleLine(!multiline)
        }

    fun primaryButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            textSize = 15.5f
            setTextColor(0xFF101018.toInt())
            typeface = Ui.typeface(Typeface.BOLD)
            background = Ui.accentPill(this@VaultApp, 16f)
            setPadding(Ui.dp(this@VaultApp, 18f), Ui.dp(this@VaultApp, 15f), Ui.dp(this@VaultApp, 18f), Ui.dp(this@VaultApp, 15f))
            press()
            setOnClickListener { onClick() }
        }

    fun secondaryButton(text: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            textSize = 14.5f
            setTextColor(Ui.Colors.textPrimary)
            background = Ui.glass(this@VaultApp, 16f)
            setPadding(Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 13f), Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 13f))
            press()
            setOnClickListener { onClick() }
        }

    fun spacer(heightDp: Float = 12f): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, Ui.dp(this@VaultApp, heightDp))
    }

    fun card(child: View, radius: Float = 20f): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = Ui.glass(this@VaultApp, radius)
        setPadding(Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 14f), Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 14f))
        addView(child)
    }
}
