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
import `in`.evorez.vault.app.ui.design.AuroraView
import `in`.evorez.vault.app.ui.design.Material
import `in`.evorez.vault.app.ui.design.Motion
import `in`.evorez.vault.app.ui.Nimbus
import `in`.evorez.vault.app.ui.design.NimbusCard
import `in`.evorez.vault.app.ui.design.NimbusField
import `in`.evorez.vault.app.ui.design.NimbusHost
import `in`.evorez.vault.app.ui.design.OpticalTier
import `in`.evorez.vault.app.ui.design.OpticalTiers
import `in`.evorez.vault.app.ui.design.SafeArea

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

    /** NIMBUS backdrop + the host that carries the current screen. */
    private var aurora: AuroraView? = null
    private var host: NimbusHost? = null

    /** Last screen painted before the current one, used for back transitions. */
    private var previousScreen: ((FrameLayout) -> Unit)? = null
    private var lastRenderedScreen: ((FrameLayout) -> Unit)? = null
    private var goingBack: Boolean = false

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

        // NIMBUS device profile: one cheap read decides the optical tier; the
        // motion layer then honours the system animation scale.
        val activityManager = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        `in`.evorez.vault.app.ui.design.Motion.preferenceReduce = AndroidCrypto.reduceMotion
        OpticalTiers.override = AndroidCrypto.glassTierOverride
        OpticalTiers.detect(
            this,
            totalRamBytes = memInfo.totalMem,
            lowRam = activityManager?.isLowRamDevice == true,
            apiLevel = Build.VERSION.SDK_INT
        )
        Motion.syncReduceMotion(this)

        // Edge-to-edge: the aurora is painted behind the system bars; the
        // screen content is inset so nothing important sits under a bar.
        val container = FrameLayout(this).apply { setBackgroundColor(Ui.Colors.background) }
        val hostView = NimbusHost(this)
        container.addView(hostView, FrameLayout.LayoutParams(-1, -1))
        // `root` is the content layer, inset from the system bars.  Every
        // screen builds inside it, so the inset is applied once, here.
        val contentRoot = hostView.content
        contentRoot.layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
            topMargin = SafeArea.top
            bottomMargin = SafeArea.bottom
        }
        root = contentRoot
        host = hostView
        aurora = hostView.backdrop
        setContentView(container)

        SafeArea.attach(this, container)
        SafeArea.onChanged = {
            // Insets changed (rotation, bar visibility): re-fit the content root
            // only — the screen itself is left untouched.
            val lp = contentRoot.layoutParams as FrameLayout.LayoutParams
            if (lp.topMargin != SafeArea.top || lp.bottomMargin != SafeArea.bottom) {
                lp.topMargin = SafeArea.top
                lp.bottomMargin = SafeArea.bottom
                contentRoot.layoutParams = lp
            }
        }
        SafeArea.edgeToEdge(this)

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
        aurora?.setDrifting(false)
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
        aurora?.setDrifting(true)
        Motion.syncReduceMotion(this)
        SafeArea.applyBarIcons(this)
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

    /**
     * Back first closes a NIMBUS overlay (sheet, dialog, menu), then returns to
     * the shell from a sub-screen, and only then falls through to the system
     * (which finishes the Activity).
     */
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (dismissOverlay()) return
        if (session.state == SessionManager.State.UNLOCKED && vault != null && !isOnShell()) {
            goHome()
            return
        }
        super.onBackPressed()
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

    /** Pops a NIMBUS overlay (sheet/dialog/menu) if one is open. */
    fun dismissOverlay(): Boolean = host?.handleBack() == true

    /** The presentation layer a sheet/dialog should be added to. */
    fun overlayLayer(): `in`.evorez.vault.app.ui.design.NimbusOverlay? = host?.overlay

    /**
     * A NIMBUS context menu: anchored presentation with a spring scale-in.
     * Each entry is a label + optional glyph + optional destructive tint.
     */
    fun showContextMenu(
        title: String,
        entries: List<Pair<String, () -> Unit>>,
        destructive: Set<String> = emptySet()
    ): Boolean {
        val overlay = overlayLayer() ?: return false
        val c = this
        val menu = `in`.evorez.vault.app.ui.design.nimbusCardScreen(c, title) { menu ->
            for ((label, action) in entries) {
                val row = LinearLayout(c).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(Ui.dp(c, 14f), Ui.dp(c, 13f), Ui.dp(c, 14f), Ui.dp(c, 13f))
                    isClickable = true
                    isFocusable = true
                    press()
                    setOnClickListener {
                        overlay.dismiss()
                        action()
                    }
                }
                val destructiveTint = if (destructive.contains(label)) Ui.Colors.danger else Ui.Colors.textPrimary
                row.addView(Text.title(c, label, 14.5f, destructiveTint).apply {
                    typeface = Ui.typeface(550)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                menu.addView(row)
            }
        }
        overlay.presentMenu(menu)
        return true
    }

    /**
     * Replaces the whole screen. Always tears down any previous screen's
     * resource.  The new screen fades in; with [animate] false (or when motion
     * is reduced) it appears instantly.
     */
    fun render(block: (FrameLayout) -> Unit) {
        renderScreen(block, true)
    }

    /**
     * Tab switches re-run [showShell] for the same shell: the shell is rebuilt in
     * place so the floating nav bar and the FAB never blink (and the nav lens can
     * glide from the old tab to the new one).  Any other push starts clean.
     */
    internal var onShell: Boolean = false

    /** Internal renderer with the transition switch; `render { … }` uses the animated path. */
    private fun renderScreen(block: (FrameLayout) -> Unit, animate: Boolean) {
        val frame = root ?: return
        val fromOverlay = dismissOverlay()
        if (onShell) {
            // A tab refresh: replace only the shell, leaving the other children
            // of the frame (the overlay layer, the aurora backdrop) alone.
            if (frame.childCount > 0) frame.removeViewAt(0)
        } else {
            // Pushing a screen over the shell (or opening another sub-screen):
            // the shell — content, floating nav bar and the "+" FAB — must be
            // removed, or it stays painted behind the new screen (it did: the
            // nav bar and FAB ghosted under the item editor and the OTP form).
            while (frame.childCount > 0) frame.removeViewAt(0)
        }
        onShell = false
        shellShown = false
        onTick = null
        onScreenLeave?.let { leave ->
            onScreenLeave = null
            runCatching { leave() }
        }
        if (lastRenderedScreen != null && lastRenderedScreen !== block && !goingBack) {
            previousScreen = lastRenderedScreen
        }
        lastRenderedScreen = block
        screen = block
        block(frame)
        if (animate && !fromOverlay) {
            // A push slides in from the right a few dp and fades; a back
            // transition slides from the left and fades.
            val shift = Ui.dp(this, 14f) * if (goingBack) -1 else 1
            if (!Motion.reduceMotion) {
                frame.translationX = shift.toFloat()
                frame.alpha = 0f
                Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { p ->
                    frame.translationX = shift * (1f - p.coerceIn(0f, 1f))
                    frame.alpha = p.coerceIn(0f, 1f)
                })
            }
        }
        goingBack = false
    }

    fun rerender() {
        renderScreen(screen, false)
    }

    /**
     * Back: closes an open overlay, otherwise returns to the previous screen
     * (or the shell when the current screen is a sub-screen).  The screen
     * itself never needs to know about the presentation layer.
     */
    fun goBack(fallback: (() -> Unit)? = null): Boolean {
        if (dismissOverlay()) return true
        val prev = previousScreen
        if (prev != null && !isOnShell()) {
            previousScreen = null
            goingBack = true
            renderScreen(prev, true)
            return true
        }
        if (fallback != null) { fallback(); return true }
        return false
    }

    /**
     * Returns to the main shell (optionally selecting a tab).  Every
     * "save / cancel / back" action goes through here so that a finished
     * editor never re-opens itself.
     */
    fun goHome(targetTab: Int = tab) {
        tab = targetTab
        previousScreen = null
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
        // Motion 30 — the lock screen fades through into the vault: the shell
        // arrives at full opacity while a veil of the lock screen's own
        // background dissolves over it.
        if (!Motion.reduceMotion) {
            val veil = View(this).apply { setBackgroundColor(Ui.Colors.background) }
            host?.overlay?.addView(veil, android.widget.FrameLayout.LayoutParams(-1, -1))
            veil.alpha = 1f
            veil.animate().alpha(0f).setDuration(380L).setInterpolator(Motion.easeOut)
                .withEndAction { if (veil.parent === host?.overlay) host?.overlay?.removeView(veil) }.start()
        }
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
        // Content is already inset from the system bars by the content root,
        // so this is purely the NIMBUS rhythm: 20dp gutters, generous bottom.
        setPadding(Ui.dp(this@VaultApp, 20f), Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 20f), Ui.dp(this@VaultApp, 36f))
    }

    fun row(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    /**
     * A NIMBUS glass field.  It is still an [EditText] with the unchanged
     * [hint]/value, so every existing editor and the device suite's hint-based
     * lookup work exactly as before.
     */
    fun field(hint: String, value: String = "", password: Boolean = false, multiline: Boolean = false): NimbusField =
        NimbusField(this, hint, multiline).apply {
            setText(value)
            if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }

    fun primaryButton(text: String, onClick: () -> Unit): TextView =
        `in`.evorez.vault.app.ui.design.nimbusPrimaryButton(this, text, onClick = onClick)

    fun secondaryButton(text: String, onClick: () -> Unit): TextView =
        `in`.evorez.vault.app.ui.design.nimbusSecondaryButton(this, text, onClick = onClick)

    fun spacer(heightDp: Float = 12f): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, Ui.dp(this@VaultApp, heightDp))
    }

    /**
     * A NIMBUS glass card.  Still a LinearLayout wrapping [child], so layout
     * code and the device suite's "clickable ancestor" lookup are unchanged;
     * the glass body itself is painted by [NimbusCard].
     */
    fun card(child: View, radius: Float = Nimbus.R_CARD): LinearLayout = NimbusCard(this, radius).apply {
        setPadding(Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 14f), Ui.dp(this@VaultApp, 16f), Ui.dp(this@VaultApp, 14f))
        addView(child)
    }
}
