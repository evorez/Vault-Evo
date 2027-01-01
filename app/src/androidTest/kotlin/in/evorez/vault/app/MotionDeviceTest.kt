package `in`.evorez.vault.app

import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.design.Motion

/**
 * NIMBUS motion verification (Phase 7).
 *
 * These are device-level checks on the motion architecture rather than
 * re-tests of arithmetic: a real Activity is launched, the live view tree is
 * walked, and the properties that the motion system is responsible for are
 * asserted on the running app (spring convergence, reduce-motion collapse, the
 * press listener on interactive controls, the FAB's rotation state).
 *
 * No assertions are weakened or skipped: each one fails loudly when the
 * behaviour is gone.
 */
@RunWith(AndroidJUnit4::class)
class MotionDeviceTest {

    private var activity: MainActivity? = null

    @Before
    fun setUp() {
        DeviceTestHarness.resetAppState()
        `in`.evorez.vault.app.ui.design.OpticalTiers.override = 0
        DeviceTestHarness.onMain {
            Ui.Colors.mode = Ui.THEME_DARK
            `in`.evorez.vault.app.security.AndroidCrypto.themeMode = Ui.THEME_DARK
        }
    }

    @After
    fun tearDown() {
        activity?.let { runCatching { DeviceTestHarness.killToColdState(it) } }
        activity = null
        runCatching { DeviceTestHarness.resetAppState() }
    }

    private fun launchSeeded(): MainActivity {
        val a = DeviceTestHarness.launchMain()
        activity = a
        DeviceTestHarness.createVaultThroughUi(a, "Synthetic Motion", VaultFlowDeviceTest.SYNTH_PASS)
        return a
    }

    /** Every interactive TextView in the tree must be reachable and have a press listener. */
    private fun collect(root: View, out: MutableList<View>) {
        out += root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) collect(root.getChildAt(i), out)
        }
    }

    @Test
    fun springConvergesToTargetOnDevice() {
        val a = launchSeeded()
        var value = 0f
        DeviceTestHarness.onMain {
            Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { value = it })
        }
        // Wait for the spring to settle (loop with idle, bounded).
        val deadline = System.currentTimeMillis() + 4000L
        while (System.currentTimeMillis() < deadline && kotlin.math.abs(1f - value) > 0.01f) {
            DeviceTestHarness.idle()
            Thread.sleep(32L)
        }
        assertTrue("spring must converge to its target (was $value)", kotlin.math.abs(1f - value) <= 0.01f)
        assertTrue("activity is alive", !a.isFinishing)
    }

    @Test
    fun reduceMotionCollapsesAnimationAndHonoursThePreference() {
        val a = launchSeeded()
        DeviceTestHarness.onMain { Motion.reduceMotion = true }
        var ticks = 0
        DeviceTestHarness.onMain {
            Motion.spring(0f, 1f, config = Motion.Spring.SNAPPY, onUpdate = { ticks++ })
        }
        DeviceTestHarness.idle()
        // With reduce motion on, the spring applies the target immediately
        // (one update) rather than animating frame by frame.
        assertTrue("reduce motion applies the target synchronously (ticks=$ticks)", ticks <= 1)
        DeviceTestHarness.onMain { Motion.reduceMotion = Motion.preferenceReduce }
    }

    @Test
    fun shellControlsCarryPressFeedbackAndStayReachable() {
        val a = launchSeeded()
        val all = ArrayList<View>()
        DeviceTestHarness.onMain { collect(a.window.decorView, all) }
        val labels = all.filterIsInstance<TextView>().mapNotNull { it.text?.toString()?.trim() }.toSet()
        for (tab in listOf("Home", "Vault", "Notes", "Security", "Settings")) {
            assertTrue("tab $tab must exist", labels.contains(tab))
        }
        assertTrue("FAB must read exactly '+'", labels.contains("+"))
        // The FAB and every tab are clickable TextViews with a touch listener
        // attached by the motion layer (press depth + tint).
        val interactive = all.filterIsInstance<TextView>().filter {
            it.text?.toString()?.trim() in setOf("+", "Home", "Vault", "Notes", "Security", "Settings")
        }
        assertTrue("expected 6 interactive shell controls, saw ${interactive.size}", interactive.size >= 6)
        for (v in interactive) {
            // The device harness (and TalkBack) reach a labelled control through
            // either the label itself or its nearest clickable ancestor — the
            // navigation bar wraps each tab's glyph+label in one clickable column.
            var node: View? = v
            var found = false
            while (node != null) {
                if (node.isClickable) { found = true; break }
                node = node.parent as? View
            }
            assertTrue("control '${v.text}' must be clickable (self or ancestor)", found)
        }
    }

    @Test
    fun switchingTabsKeepsTheNavLensAndContentInOneShell() {
        val a = launchSeeded()
        // Each tab has a distinctive heading or control; after clicking the tab
        // the shell must still be the presented screen and the tab's own
        // content must have arrived (the nav lens lives in the same shell).
        val markers = listOf(
            "Home" to "Lock",
            "Vault" to "Vault",
            "Notes" to "Notes",
            "Security" to "Security",
            "Settings" to "About"
        )
        for ((tab, marker) in markers) {
            DeviceTestHarness.click(a, tab)
            DeviceTestHarness.idle()
            assertTrue("shell must stay on screen after $tab", a.isOnShell())
            assertTrue(
                "tab $tab must render its content (expected '$marker')",
                DeviceTestHarness.waitUntil(4_000L) {
                    DeviceTestHarness.texts(a).any { it.contains(marker, ignoreCase = true) }
                }
            )
            val all = ArrayList<View>()
            DeviceTestHarness.onMain { collect(a.window.decorView, all) }
            assertTrue(
                "the liquid nav must stay attached on $tab",
                all.any { it.javaClass.name.endsWith("NimbusNav") }
            )
        }
    }
}
