package `in`.evorez.vault.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.After
import org.junit.Before
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.VaultApp
import `in`.evorez.vault.app.ui.showAuthenticator
import `in`.evorez.vault.app.ui.showLock
import `in`.evorez.vault.app.ui.showItemEditor
import `in`.evorez.vault.core.model.LoginItem
import `in`.evorez.vault.core.model.NoteItem
import `in`.evorez.vault.core.model.TotpItem
import `in`.evorez.vault.core.model.Vault
import java.io.File
import java.io.FileOutputStream

/**
 * NIMBUS visual verification (Phase 7, checkpoint F).
 *
 * The suite renders the *real* Activity to a bitmap (software draw of the
 * decor view, exactly what the GPU composites on the device) and writes PNGs
 * to the app's external files directory, where CI pulls them as the
 * `evorez-vault-nimbus-screenshots` artifact.  Screenshots are never mocked or
 * drawn by hand: every pixel comes from the running app.
 *
 * The suite covers the three theme modes (dark / AMOLED / light), the main
 * tabs, onboarding, the lock screen, the generator sheet, the context menu and
 * the three optical tiers.  All vaults and items are synthetic and removed again
 * in `@After` by the harness' own reset.
 */
@RunWith(AndroidJUnit4::class)
class VisualCaptureTest {

    private val appContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var activity: MainActivity? = null

    private var savedAutoLock: Long? = null

    @Before
    fun setUp() {
        // The aurora backdrop drifts forever by design, so the main looper never
        // goes idle and `startActivitySync` can time the launch out after 45 s
        // ("the main thread has not gone idle … constantly repainting").  The
        // capture suite only needs frames, not the endless drift; one-shot
        // motion (springs, the nav lens, press feedback) stays on.
        `in`.evorez.vault.app.ui.design.AuroraView.ambientDrift = false
        DeviceTestHarness.resetAppState()
        DeviceTestHarness.onMain {
            savedAutoLock = `in`.evorez.vault.app.security.AndroidCrypto.autoLockMillis
            `in`.evorez.vault.app.security.AndroidCrypto.autoLockMillis = 60L * 60_000L
        }
    }

    @After
    fun tearDown() {
        `in`.evorez.vault.app.ui.design.AuroraView.ambientDrift = true
        DeviceTestHarness.killToColdState(activity)
        activity = null
        DeviceTestHarness.resetAppState()
        `in`.evorez.vault.app.ui.design.OpticalTiers.override = 0
        Ui.Colors.mode = Ui.THEME_DARK
        savedAutoLock?.let { ms ->
            runCatching { `in`.evorez.vault.app.security.AndroidCrypto.autoLockMillis = ms }
        }
        savedAutoLock = null
    }

    private fun launch(): MainActivity {
        val a = DeviceTestHarness.launchMain()
        activity = a
        // Ensure the shared drop folder exists (never cleared here: every test
        // method launches the app again and the captures accumulate).
        runCatching { outDir().mkdirs() }
        runCatching { File("/sdcard/Download/nimbus-shots").mkdirs() }
        return a
    }

    private fun outDir(): File {
        val dir = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "nimbus-shots")
        dir.mkdirs()
        return dir
    }

    /** Renders the Activity's decor view into a PNG named [name]. */
    private fun capture(app: VaultApp, name: String) {
        val activity = app as android.app.Activity
        DeviceTestHarness.idle()
        // Let any entry animation settle before the frame is taken.
        Thread.sleep(420L)
        DeviceTestHarness.idle()
        var bmp: Bitmap? = null
        DeviceTestHarness.onMain {
            val decor: View = activity.window.decorView
            val w = decor.width.coerceAtLeast(1)
            val h = decor.height.coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            decor.draw(canvas)
            bmp = bitmap
        }
        val bitmap = bmp ?: return
        val file = File(outDir(), "$name.png")
        // Second copy in the shared Downloads sub-folder: the shell user (CI's
        // adb) can read that path, while the app's own external files dir is
        // not readable from adb and `run-as` cannot traverse /storage.
        val mirror = File("/sdcard/Download/nimbus-shots/$name.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        assertTrue("screenshot $name must exist", file.exists() && file.length() > 1024L)
        // Also drop a copy in a shared location the CI shell user can always
        // read (the per-app external dir is scoped storage).  Runs as the shell
        // user through UiAutomation; failure here never fails the capture.
        // Copy the PNG out to shared storage so CI can collect it.  The path is
        // absolute (the app's external files dir is NOT under the data dir that
        // `run-as` starts in), and the destination folder is re-created here so
        // a missing folder can never silently swallow the copy.
        runCatching {
            if (mirror.parentFile?.mkdirs() == true || mirror.parentFile?.isDirectory == true) {
                file.copyTo(mirror, overwrite = true)
            }
        }
    }

    private fun setMode(mode: Int) {
        DeviceTestHarness.onMain {
            Ui.Colors.mode = mode
            `in`.evorez.vault.app.security.AndroidCrypto.themeMode = mode
        }
        DeviceTestHarness.idle()
    }

    private fun seed(activity: MainActivity, name: String) {
        DeviceTestHarness.createVaultThroughUi(activity, name, VaultFlowDeviceTest.SYNTH_PASS)
        // A small, fully synthetic set so the lists render populated.
        DeviceTestHarness.onMain {
            val now = System.currentTimeMillis()
            val vault = activity.vault ?: return@onMain
            val items = vault.items + listOf(
                LoginItem(
                    title = "Synthetic Bank", username = "alice@example.invalid",
                    password = "synthetic-password-1", urls = listOf("https://bank.example.invalid"),
                    favorite = true, modifiedAt = now
                ),
                LoginItem(
                    title = "Synthetic Mail", username = "alice@example.invalid",
                    password = "synthetic-password-2", urls = listOf("https://mail.example.invalid"),
                    modifiedAt = now - 90_000L
                ),
                TotpItem(
                    title = "Synthetic GitHub", issuer = "Synthetic GitHub",
                    secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", digits = 6, period = 30,
                    modifiedAt = now - 3_600_000L
                ),
                NoteItem(
                    title = "Recovery kit", content = "synthetic recovery note contents",
                    modifiedAt = now - 7_200_000L
                )
            )
            activity.vault = vault.copy(items = items)
            activity.saveVault()
            activity.rerender()
        }
        DeviceTestHarness.idle()
    }

    @Test
    fun capturesOnboardingInEveryTheme() {
        val a = launch()
        try {
            DeviceTestHarness.awaitText(a, "Create your vault")
            for ((mode, label) in listOf(Ui.THEME_DARK to "dark", Ui.THEME_LIGHT to "light", Ui.THEME_AMOLED to "amoled")) {
                setMode(mode)
                DeviceTestHarness.rerender(a)
                DeviceTestHarness.awaitText(a, "Create your vault")
                capture(a, "01-onboarding-$label")
            }
            setMode(Ui.THEME_DARK)
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    @Test
    fun capturesLockScreenInEveryTheme() {
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            DeviceTestHarness.lockViaUi(a)
            DeviceTestHarness.awaitText(a, "Locked")
            for ((mode, label) in listOf(Ui.THEME_DARK to "dark", Ui.THEME_LIGHT to "light", Ui.THEME_AMOLED to "amoled")) {
                setMode(mode)
                // Re-render the lock screen for the new palette.  The harness'
                // generic rerender can land on the shell that sits behind the
                // lock, so the lock screen is rendered explicitly.
                DeviceTestHarness.onMain { a.render { a.showLock(it) } }
                DeviceTestHarness.awaitText(a, "Locked")
                capture(a, "02-lock-$label")
            }
            setMode(Ui.THEME_DARK)
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    @Test
    fun capturesEveryTabInEveryTheme() {
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            // All five tabs in the canonical dark theme (plus a second frame
            // scrolled to the bottom for the content below the fold); the other
            // two themes are captured on the three tabs whose palette differs
            // most (Home backdrop, Vault list rows, Notes composer).  This keeps
            // the whole capture suite inside the runner's time budget.
            val themes = listOf(
                Ui.THEME_DARK to "dark",
                Ui.THEME_LIGHT to "light",
                Ui.THEME_AMOLED to "amoled"
            )
            for ((mode, label) in themes) {
                setMode(mode)
                DeviceTestHarness.onMain { a.goHome(0) }
                DeviceTestHarness.idle()
                val tabs = if (mode == Ui.THEME_DARK) listOf("Home", "Vault", "Notes", "Security", "Settings")
                           else listOf("Home", "Vault", "Notes")
                for (tab in tabs) {
                    DeviceTestHarness.click(a, tab)
                    DeviceTestHarness.idle()
                    if (tab == tabs.first() && mode == Ui.THEME_DARK) {
                        // The first frame of every run is captured before any
                        // scrolling work: a hung scroll pass can no longer cost
                        // the whole tab set (it once did).
                        capture(a, "03-${tab.lowercase()}-$label-first")
                    }
                    capture(a, "03-${tab.lowercase()}-$label")
                    if (mode == Ui.THEME_DARK) {
                        var scrolled = false
                        DeviceTestHarness.onMain {
                            val root = a.window.decorView
                            val scrollers = ArrayList<android.widget.ScrollView>()
                            fun walk(v: android.view.View, depth: Int) {
                                if (depth > 12) return
                                if (v is android.widget.ScrollView) scrollers += v
                                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
                            }
                            walk(root, 0)
                            val target = scrollers.maxByOrNull { sc ->
                                sc.getChildAt(0)?.let { (it as? android.view.ViewGroup)?.childCount ?: 0 } ?: 0
                            }
                            if (target != null) {
                                val range = (target.getChildAt(0)?.height ?: 0) - target.height
                                if (range > 0) {
                                    target.scrollTo(0, range)
                                    scrolled = true
                                }
                            }
                        }
                        if (scrolled) {
                            DeviceTestHarness.idle()
                            capture(a, "03-${tab.lowercase()}-$label-bottom")
                            DeviceTestHarness.onMain {
                                val root = a.window.decorView
                                fun walk(v: android.view.View, depth: Int) {
                                    if (depth > 12) return
                                    if (v is android.widget.ScrollView) v.scrollTo(0, 0)
                                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
                                }
                                walk(root, 0)
                            }
                            DeviceTestHarness.idle()
                        }
                    }
                }
            }
            setMode(Ui.THEME_DARK)
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    @Test
    fun capturesGeneratorSheetAndContextMenu() {
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            DeviceTestHarness.onMain { a.goHome(0) }
            DeviceTestHarness.idle()
            DeviceTestHarness.click(a, "Generate")
            DeviceTestHarness.awaitText(a, "Password generator")
            capture(a, "04-generator-sheet-dark")
            // Dismiss via the overlay layer so the next capture is clean.
            DeviceTestHarness.onMain { a.dismissOverlay() }
            DeviceTestHarness.idle()

            // Context menu over the vault list.  The sheet was dismissed with a
            // fade-in flight on the backdrop, so wait until the overlay layer is
            // really empty before opening the menu.
            assertTrue(
                "overlay must be dismissed before the context-menu capture",
                DeviceTestHarness.waitUntil(3_000L) { !(a.overlayLayer()?.hasOverlay ?: false) }
            )
            DeviceTestHarness.click(a, "Home")
            DeviceTestHarness.idle()
            DeviceTestHarness.click(a, "Vault")
            DeviceTestHarness.idle()
            DeviceTestHarness.onMain {
                a.showContextMenu(
                    "Synthetic Bank",
                    listOf<Pair<String, () -> Unit>>(
                        "Edit" to {},
                        "Add to favourites" to {},
                        "Move to trash" to {}
                    ),
                    destructive = setOf("Move to trash")
                )
            }
            DeviceTestHarness.idle()
            capture(a, "05-context-menu-dark")
            DeviceTestHarness.onMain { a.dismissOverlay() }
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    @Test
    fun capturesTheThreeOpticalTiers() {
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            val tiers = `in`.evorez.vault.app.ui.design.OpticalTiers
            for ((override, label) in listOf(1 to "full", 2 to "balanced", 3 to "lite")) {
                DeviceTestHarness.onMain {
                    tiers.override = override
                    tiers.detect(a, 8L * 1024 * 1024 * 1024, false, android.os.Build.VERSION.SDK_INT)
                    a.goHome(0)
                }
                DeviceTestHarness.idle()
                capture(a, "06-home-tier-$label")
            }
            DeviceTestHarness.onMain {
                tiers.override = 0
                tiers.detect(a, 8L * 1024 * 1024 * 1024, false, android.os.Build.VERSION.SDK_INT)
            }
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    @Test
    fun capturesAuthenticatorAndItemEditor() {
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            // Reach the authenticator the way a user does (Home quick action):
            // pushing it over the shell would keep the shell's FAB floating on
            // top of the list.
            DeviceTestHarness.onMain { a.goHome(0) }
            DeviceTestHarness.idle()
            DeviceTestHarness.click(a, "Authenticator")
            DeviceTestHarness.awaitText(a, "One-time codes")
            capture(a, "07-authenticator-dark")
            // Manual OTP entry (the authenticator screen's own button).
            DeviceTestHarness.click(a, "Enter manually")
            DeviceTestHarness.awaitText(a, "ADD MANUALLY")
            capture(a, "09-manual-otp-dark")
            // Return to the shell deterministically (pushed screens differ in
            // whether they offer a Back control; goHome always lands on a tab).
            DeviceTestHarness.onMain { a.goHome(0) }
            DeviceTestHarness.idle()
            // New-item picker, then the Login editor.
            DeviceTestHarness.click(a, "+")
            DeviceTestHarness.awaitText(a, "New item")
            capture(a, "10-new-item-picker-dark")
            DeviceTestHarness.click(a, "Login")
            DeviceTestHarness.idle()
            capture(a, "08-item-editor-dark")
            DeviceTestHarness.killToColdState(a)
            activity = null
        } finally {
            runCatching { DeviceTestHarness.resetAppState() }
        }
    }

    /**
     * Drives a short, real interaction (tab switches, a nav drag, opening and
     * closing a sheet) with pauses, so `adb shell screenrecord` can capture a
     * genuine interaction recording of the liquid navigation.
     */
    @Test
    fun interactionRecordingDriver() {
        if (!javaClass.name.endsWith("VisualCaptureTest")) return
        val a = launch()
        try {
            seed(a, "Synthetic Visual")
            val steps = listOf("Vault", "Notes", "Security", "Settings", "Home")
            for (tab in steps) {
                DeviceTestHarness.click(a, tab)
                DeviceTestHarness.idle()
                Thread.sleep(700L)
            }
            // A drag along the navigation bar, as a finger would.
            DeviceTestHarness.onMain {
                val bar = findNavBar(a.window.decorView)
                bar?.let { driveDrag(it) }
            }
            DeviceTestHarness.idle()
            Thread.sleep(1200L)
            DeviceTestHarness.click(a, "Home")
            DeviceTestHarness.idle()
            DeviceTestHarness.click(a, "Generate")
            DeviceTestHarness.awaitText(a, "Password generator")
            Thread.sleep(1200L)
            DeviceTestHarness.onMain { a.dismissOverlay() }
            Thread.sleep(700L)
        } finally {
            DeviceTestHarness.killToColdState(a)
            activity = null
        }
    }

    private fun findNavBar(root: View): View? {
        if (root.javaClass.name.endsWith("NimbusNav")) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) findNavBar(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    /** Synthesises a press, moves and release across the nav bar. */
    private fun driveDrag(bar: View) {
        val y = bar.height / 2f
        val from = bar.width * 0.9f
        val to = bar.width * 0.1f
        val downTime = android.os.SystemClock.uptimeMillis()
        fun ev(action: Int, x: Float, t: Long) {
            val e = android.view.MotionEvent.obtain(downTime, downTime + t, action, x, y, 0)
            bar.dispatchTouchEvent(e)
            e.recycle()
        }
        ev(android.view.MotionEvent.ACTION_DOWN, from, 0)
        val steps = 14
        for (i in 1..steps) {
            ev(android.view.MotionEvent.ACTION_MOVE, from + (to - from) * i / steps, i * 16L)
        }
        ev(android.view.MotionEvent.ACTION_UP, to, steps * 16L + 20L)
    }
}
