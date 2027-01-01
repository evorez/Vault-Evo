package `in`.evorez.vault.app

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import `in`.evorez.vault.app.security.AndroidCrypto
import `in`.evorez.vault.app.security.DeviceSession
import `in`.evorez.vault.app.ui.VaultApp

/**
 * Shared helpers for the on-device verification suite (Phase 6).
 *
 * Everything here works against the real application: the real
 * [MainActivity]/[VaultApp] Activity, the real encrypted [in.evorez.vault.app.data.VaultStore]
 * on the device file system, the real Keystore and the real platform widgets.
 * No test double stands in for the app's storage, session or crypto paths.
 *
 * All credentials created here are synthetic ("synthetic-…" strings); every
 * vault a test writes is removed again in the test's `finally` block.
 */
object DeviceTestHarness {

    /** The instrumentation target context (the app under test). */
    val appContext: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    /** Runs [block] on the main thread and rethrows anything it threw. */
    fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val error = arrayOfNulls<Throwable>(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                block()
            } catch (t: Throwable) {
                error[0] = t
            }
        }
        error[0]?.let { throw it }
    }

    /** Runs [block] on the main thread and returns its result. */
    fun <T> onMainResult(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: T? = null
        var error: Throwable? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /** Posts [block] to the main looper and waits for it to run. */
    fun postMainAndWait(block: () -> Unit) {
        val done = java.util.concurrent.CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                block()
            } finally {
                done.countDown()
            }
        }
        done.await(15, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** Pumps the main looper, draining any posted UI work. */
    fun idle() {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
    }

    // ------------------------------------------------------------- view queries

    /** Every view in the subtree rooted at [root], including [root]. */
    fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out.add(v)
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    /** All views currently attached under [activity]'s content root. */
    fun views(activity: Activity): List<View> {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return emptyList()
        return allViews(content)
    }

    /** All text currently shown anywhere on screen. */
    fun texts(activity: Activity): List<String> =
        views(activity).filterIsInstance<TextView>().mapNotNull { it.text?.toString() }

    /** True when any view on screen shows exactly [text]. */
    fun hasText(activity: Activity, text: String): Boolean = texts(activity).any { it == text }

    /** True when any view on screen shows a trimmed text equal to [text]. */
    fun hasTextTrimmed(activity: Activity, text: String): Boolean =
        texts(activity).any { it.trim() == text.trim() }

    /** True when any view on screen shows text containing [needle]. */
    fun hasTextContaining(activity: Activity, needle: String): Boolean =
        texts(activity).any { it.contains(needle) }

    /** The nearest clickable view at or above [v] in the hierarchy. */
    fun clickableAncestor(v: View): View? {
        var cur: View? = v
        while (cur != null) {
            if (cur.isClickable) return cur
            cur = cur.parent as? View
        }
        return null
    }

    /**
     * Resolves the actionable view for [label]: a clickable view showing exactly
     * that text, or else the nearest clickable container around a text view
     * showing it (the app's cards are clickable containers wrapping text).
     */
    fun button(activity: Activity, label: String): View {
        val matching = views(activity).filter { (it is TextView || it is CheckBox) && it.text?.toString() == label }
        matching.firstOrNull { it.isClickable }?.let { return it }
        for (candidate in matching) clickableAncestor(candidate)?.let { return it }
        throw AssertionError("No actionable view labelled '$label' on screen. Present: " +
            texts(activity).filter { it.length in 1..60 }.take(60))
    }

    /** Resolves the actionable view whose text contains [needle]. */
    fun buttonContaining(activity: Activity, needle: String): View {
        val matching = views(activity).filterIsInstance<TextView>().filter { it.text?.toString()?.contains(needle) == true }
        matching.firstOrNull { it.isClickable }?.let { return it }
        for (candidate in matching) clickableAncestor(candidate)?.let { return it }
        throw AssertionError("No actionable view containing '$needle' on screen. Present: " +
            texts(activity).filter { it.length in 1..60 }.take(60))
    }

    /** A programmatic tap still counts as user activity, as a real touch does. */
    private fun markUserActivity(activity: Activity) {
        (activity as? VaultApp)?.session?.touch()
    }

    /** Clicks [label] on the main thread. */
    fun click(activity: Activity, label: String) {
        val v = button(activity, label)
        onMain {
            markUserActivity(activity)
            v.performClick()
        }
        idle()
    }

    /** Clicks the view returned by [pick]. */
    fun clickView(activity: Activity, pick: (Activity) -> View) {
        val v = pick(activity)
        onMain {
            markUserActivity(activity)
            v.performClick()
        }
        idle()
    }

    /** All editable text fields on screen, in layout order. */
    fun fields(activity: Activity): List<EditText> = views(activity).filterIsInstance<EditText>()

    /** The field whose hint is [hint]; throws when absent. */
    fun field(activity: Activity, hint: String): EditText {
        val f = fields(activity).firstOrNull { it.hint?.toString() == hint }
        return f ?: throw AssertionError("No field with hint '$hint'. Hints present: " +
            fields(activity).map { it.hint?.toString() })
    }

    /** Types [value] into the field whose hint is [hint]. */
    fun type(activity: Activity, hint: String, value: String) {
        val f = field(activity, hint)
        onMain {
            markUserActivity(activity)
            f.setText(value)
        }
        idle()
    }

    /** The only visible ScrollView's inner vertical content, when present. */
    fun firstScroll(activity: Activity): ScrollView? = views(activity).filterIsInstance<ScrollView>().firstOrNull()

    /** The text field with [index] among the editable fields. */
    fun fieldAt(activity: Activity, index: Int): EditText = fields(activity)[index]

    /** Current text of the field whose hint is [hint], or empty when absent. */
    fun textOf(activity: Activity, hint: String): String =
        fields(activity).firstOrNull { it.hint?.toString() == hint }?.text?.toString() ?: ""

    /** Views that are checkboxes on screen. */
    fun checks(activity: Activity): List<CheckBox> = views(activity).filterIsInstance<CheckBox>()

    /** Sets the checkbox labelled [label] to [checked]. */
    fun setCheck(activity: Activity, label: String, checked: Boolean) {
        val box = checks(activity).firstOrNull { it.text?.toString() == label }
            ?: throw AssertionError("No checkbox labelled '$label'. Present: " +
                checks(activity).map { it.text?.toString() })
        onMain {
            markUserActivity(activity)
            box.isChecked = checked
        }
        idle()
    }

    /** Flips the checkbox labelled [label]. */
    fun toggle(activity: Activity, label: String) {
        val box = checks(activity).firstOrNull { it.text?.toString() == label }
            ?: throw AssertionError("No checkbox labelled '$label'")
        setCheck(activity, label, !box.isChecked)
    }

    /** Turns the app's "lock when leaving the app" setting on or off via Settings. */
    fun setLockOnBackground(activity: MainActivity, enabled: Boolean) {
        click(activity, "Settings")
        idle()
        setCheck(activity, "Lock when leaving the app", enabled)
        click(activity, "Home")
        idle()
    }

    /**
     * Dismisses a system share sheet / chooser the app opened (via ACTION_SEND)
     * and returns the app to the foreground, unlocking again if leaving the app
     * locked the session. Keeps UI-driven export flows deterministic.
     */
    fun dismissChooserAndResume(activity: MainActivity, passphrase: String) {
        runCatching { shell("input keyevent KEYCODE_BACK") }
        Thread.sleep(600L)
        idle()
        if (!activity.isOnShell()) {
            // Bring the single-task Activity back to the front.
            val intent = android.content.Intent(activity, MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { activity.startActivity(intent) }
            idle()
            if (hasText(activity, "Locked")) {
                unlockViaUi(activity, passphrase)
            }
        }
        waitUntil(20_000L) { activity.isOnShell() }
    }

    /** Redraws the activity's current screen and waits for the frame. */
    fun rerender(app: VaultApp) {
        onMain { app.rerender() }
        idle()
    }

    /** Waits (up to [timeoutMs]) until [condition] is true, polling the UI. */
    fun waitUntil(timeoutMs: Long = 12_000L, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            idle()
            if (condition()) return true
            Thread.sleep(60L)
        }
        return condition()
    }

    /** Waits for [text] to appear on screen, throwing a clear failure otherwise. */
    fun awaitText(activity: Activity, text: String, timeoutMs: Long = 12_000L) {
        val ok = waitUntil(timeoutMs) { hasText(activity, text) }
        if (!ok) {
            throw AssertionError("Expected text '$text' never appeared. On screen: " +
                texts(activity).filter { it.length in 1..80 }.take(60))
        }
    }

    // -------------------------------------------------------------- test vaults

    /** A snapshot of every user preference the tests are allowed to touch. */
    data class SavedPrefs(val device: Map<String, Any?>, val session: Map<String, Any?>)

    /**
     * Resets all app state this suite touches so each test begins from a clean
     * device: no vaults, no preferences, no cached in-memory session.
     *
     * Only the test's own app id is touched; nothing else on the device is.
     */
    fun resetAppState() {
        onMain {
            val ctx = appContext
            `in`.evorez.vault.app.ui.pendingQrUri = null
            `in`.evorez.vault.app.ui.pendingQrScanHint = ""
            `in`.evorez.vault.app.ui.pendingImportBytes = null
            `in`.evorez.vault.app.ui.pendingKdbxBytes = null
            `in`.evorez.vault.app.ui.pendingRestoreBytes = null
            `in`.evorez.vault.app.ui.pendingAttachment = null
            `in`.evorez.vault.app.autofill.PendingSaves.clear()
            `in`.evorez.vault.app.autofill.AutofillDiagnostics.clear()
            DeviceSession.clear(ctx)
            `in`.evorez.vault.app.autofill.AutofillSessionCache.clear()
            `in`.evorez.vault.app.credentials.SessionKeyCache.clear()
            val store = `in`.evorez.vault.app.data.VaultStore(ctx)
            for (id in store.listVaultIds()) {
                store.deleteKeyFile(store.keyFileIdFor(id))
                store.delete(id)
            }
            // Fresh preference files for the app id under test.
            for (name in listOf("evorez.device", "evorez.session", "evorez.autofill")) {
                ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            }
            // Any leftover audit log is a plain file inside the sandbox.
            java.io.File(ctx.filesDir, "audit.evorez").delete()
            java.io.File(ctx.filesDir, "vaults").walkTopDown().forEach { f ->
                if (f.isFile) f.delete()
            }
            AndroidCrypto.init(ctx)
        }
        idle()
    }

    /** Clears the QR pending state between flows. */
    fun clearQrState() {
        `in`.evorez.vault.app.ui.pendingQrUri = null
        `in`.evorez.vault.app.ui.pendingQrScanHint = ""
    }

    /** Drives the real onboarding UI to a freshly created, unlocked vault. */
    fun createVaultThroughUi(activity: MainActivity, name: String, passphrase: String) {
        if (hasText(activity, "EVOREZ") && hasText(activity, "Create your vault")) {
            click(activity, "Create your vault")
        } else if (hasText(activity, "Create your vault")) {
            click(activity, "Create your vault")
        }
        awaitText(activity, "Set up your vault")
        type(activity, "Vault name", name)
        type(activity, "Master passphrase", passphrase)
        type(activity, "Repeat passphrase", passphrase)
        click(activity, "Create vault")
        val unlocked = waitUntil(90_000L) { activity.isOnShell() }
        if (!unlocked) {
            throw AssertionError("Vault creation did not reach the main shell. On screen: " +
                texts(activity).filter { it.length in 1..80 }.take(40))
        }
    }

    /**
     * Drives one Activity lifecycle method by name. Tries the Instrumentation
     * call first (the normal track) and falls back to reflective invocation of
     * the Activity's own framework method, so the harness keeps working across
     * OEM/API variations in the runner.
     */
    private fun invokeLifecycle(activity: Activity, name: String) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val viaInstrumentation: (() -> Unit)? = when (name) {
            "onStart" -> { { inst.callActivityOnStart(activity) } }
            "onResume" -> { { inst.callActivityOnResume(activity) } }
            "onPause" -> { { inst.callActivityOnPause(activity) } }
            "onStop" -> { { inst.callActivityOnStop(activity) } }
            else -> null
        }
        runCatching { viaInstrumentation?.invoke() }.onFailure {
            var cls: Class<*>? = activity.javaClass
            while (cls != null) {
                val m = runCatching { cls!!.getDeclaredMethod(name) }.getOrNull()
                if (m != null) {
                    m.isAccessible = true
                    m.invoke(activity)
                    return
                }
                cls = cls.superclass
            }
            throw AssertionError("Could not dispatch Activity.$name()", it)
        }
    }

    /** Moves the Activity to the background the way the system does. */
    fun background(activity: Activity) {
        onMain {
            invokeLifecycle(activity, "onPause")
            invokeLifecycle(activity, "onStop")
        }
        idle()
    }

    /** Brings a stopped Activity back to the foreground the way the system does. */
    fun foreground(activity: Activity) {
        onMain {
            invokeLifecycle(activity, "onStart")
            invokeLifecycle(activity, "onResume")
        }
        idle()
    }

    /** Delivers a new intent to the running single-task Activity. */
    fun deliverNewIntent(activity: MainActivity, intent: android.content.Intent) {
        onMain {
            val inst = InstrumentationRegistry.getInstrumentation()
            runCatching { inst.callActivityOnNewIntent(activity, intent) }.onFailure {
                val m = Activity::class.java.getDeclaredMethod("onNewIntent", android.content.Intent::class.java)
                m.isAccessible = true
                m.invoke(activity, intent)
            }
        }
        idle()
    }

    /**
     * Locks the vault the way a user does. First walks back to the tabbed shell
     * (a sub-screen such as the authenticator or an editor has no tab bar), then
     * uses the Home tab's Lock quick action.
     */
    fun lockViaUi(activity: MainActivity) {
        var guard = 0
        while (!activity.isOnShell() && guard < 12) {
            val back = views(activity).firstOrNull {
                (it is TextView || it is CheckBox || it is android.widget.Button) &&
                    it.text?.toString()?.trim() == "Back"
            }
            if (back == null) {
                // Nothing to walk back through; break and use whatever is on screen.
                break
            }
            onMain { clickableAncestor(back)?.performClick() ?: back.performClick() }
            idle()
            guard++
        }
        if (!hasText(activity, "Lock")) click(activity, "Home")
        idle()
        click(activity, "Lock")
        awaitText(activity, "Locked")
    }

    /** Unlocks the vault through the lock screen's passphrase field. */
    fun unlockViaUi(activity: MainActivity, passphrase: String) {
        awaitText(activity, "Locked")
        type(activity, "Master passphrase", passphrase)
        click(activity, "Unlock")
    }

    /** Runs a shell command through UiAutomation (executes as the shell user). */
    fun shell(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val fd = automation.executeShellCommand(command)
        return try {
            fd.fileDescriptor.let { java.io.FileInputStream(it).readBytes().toString(Charsets.UTF_8) }
        } finally {
            fd.close()
        }
    }

    /** Starts the single Activity fresh and returns it once its first screen is up. */
    fun launchMain(): MainActivity {
        val intent = android.content.Intent(appContext, MainActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = InstrumentationRegistry.getInstrumentation()
            .startActivitySync(intent) as MainActivity
        idle()
        return activity
    }

    /**
     * Finishes the Activity and drops every scrap of in-memory session state —
     * the session signal, the autofill cache, the session-key cache and the
     * pending-flow statics. What is left behind is exactly what survives a real
     * process death: the encrypted files in the app sandbox and preferences.
     */
    fun killToColdState(activity: MainActivity?) {
        if (activity != null) {
            try {
                onMain { activity.finish() }
            } catch (t: Throwable) {
                // Activity already gone.
            }
        }
        idle()
        onMain {
            val ctx = appContext
            DeviceSession.clear(ctx)
            `in`.evorez.vault.app.autofill.AutofillSessionCache.clear()
            `in`.evorez.vault.app.credentials.SessionKeyCache.clear()
            `in`.evorez.vault.app.autofill.PendingSaves.clear()
            clearQrState()
            `in`.evorez.vault.app.ui.pendingImportBytes = null
            `in`.evorez.vault.app.ui.pendingKdbxBytes = null
            `in`.evorez.vault.app.ui.pendingRestoreBytes = null
            `in`.evorez.vault.app.ui.pendingAttachment = null
        }
        idle()
    }
}
