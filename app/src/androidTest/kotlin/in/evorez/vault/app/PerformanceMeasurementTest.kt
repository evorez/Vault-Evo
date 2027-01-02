package `in`.evorez.vault.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import `in`.evorez.vault.app.ui.Ui
import `in`.evorez.vault.app.ui.VaultApp
import java.io.File

/**
 * NIMBUS performance measurement (Phase 7, checkpoint G).
 *
 * Numbers are produced by the real app on the real emulator: the suite times
 * one software frame draw of the live decor view (`decor.draw(canvas)` on the
 * main thread, i.e. the cost of a full traversal + display list replay), the
 * build of each NIMBUS tab, and one tab switch — then writes the medians to
 * `nimbus-perf.json` next to the screenshots so CI can publish them.
 *
 * Software rendering is deliberate: the emulator runs `-gpu swiftshader_indirect`,
 * so a software draw is the same path the device composites through, and the
 * numbers are comparable between runs.  They are reported as measurements of
 * this environment, never as a general benchmark claim.
 */
@RunWith(AndroidJUnit4::class)
class PerformanceMeasurementTest {

    private var activity: MainActivity? = null
    private lateinit var appContext: android.content.Context

    @Before
    fun setUp() {
        DeviceTestHarness.resetAppState()
        `in`.evorez.vault.app.ui.design.OpticalTiers.override = 0
        appContext = DeviceTestHarness.appContext
        DeviceTestHarness.onMain {
            Ui.Colors.mode = Ui.THEME_DARK
            `in`.evorez.vault.app.security.AndroidCrypto.themeMode = Ui.THEME_DARK
            `in`.evorez.vault.app.security.AndroidCrypto.autoLockMillis = 60L * 60_000L
        }
    }

    @After
    fun tearDown() {
        activity?.let { runCatching { DeviceTestHarness.killToColdState(it) } }
        activity = null
        runCatching { DeviceTestHarness.resetAppState() }
    }

    private fun measureFrame(activity: MainActivity, samples: Int = 5): Map<String, Double> {
        var w = 0
        var h = 0
        DeviceTestHarness.onMain {
            val d = activity.window.decorView
            w = d.width.coerceAtLeast(1)
            h = d.height.coerceAtLeast(1)
        }
        // Half-scale target: the emulator composites through swiftshader, and a
        // full-resolution software draw of the aurora backdrop takes seconds per
        // frame — enough to make the whole suite look hung.  The traversal cost
        // measured here is the same; only the raster area is halved (reported
        // alongside the numbers so the scale is explicit).
        val bw = (w / 2).coerceAtLeast(1)
        val bh = (h / 2).coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val times = ArrayList<Double>()
        DeviceTestHarness.onMain {
            val canvas = Canvas(bitmap)
            canvas.scale((bw.toFloat() / w), (bh.toFloat() / h))
            val decor: View = activity.window.decorView
            // Warm-up frames are excluded: the first draw inflates text runs.
            repeat(1) { decor.draw(canvas) }
            repeat(samples) {
                val t0 = SystemClock.elapsedRealtimeNanos()
                decor.draw(canvas)
                val t1 = SystemClock.elapsedRealtimeNanos()
                times.add((t1 - t0) / 1_000_000.0)
            }
        }
        bitmap.recycle()
        times.sort()
        return mapOf(
            "medianMs" to times[times.size / 2],
            "p90Ms" to times[(times.size * 9 / 10).coerceAtMost(times.size - 1)],
            "minMs" to times.first(),
            "maxMs" to times.last(),
            "samples" to times.size.toDouble()
        )
    }

    private fun measureBuild(activity: MainActivity, tab: String, samples: Int = 2): Double {
        val times = ArrayList<Double>()
        for (i in 0 until samples) {
            DeviceTestHarness.click(activity, "Home")
            DeviceTestHarness.idle()
            val t0 = SystemClock.elapsedRealtimeNanos()
            DeviceTestHarness.click(activity, tab)
            DeviceTestHarness.idle()
            val t1 = SystemClock.elapsedRealtimeNanos()
            times.add((t1 - t0) / 1_000_000.0)
        }
        times.sort()
        return times[times.size / 2]
    }

    @Test
    fun measureNimbusRendering() {
        val activity = DeviceTestHarness.launchMain()
        this.activity = activity
        DeviceTestHarness.createVaultThroughUi(activity, "Synthetic Perf", VaultFlowDeviceTest.SYNTH_PASS)
        DeviceTestHarness.onMain {
            val now = System.currentTimeMillis()
            val vault = activity.vault ?: return@onMain
            val items = vault.items + listOf(
                `in`.evorez.vault.core.model.LoginItem(
                    title = "Synthetic Bank", username = "alice@example.invalid",
                    password = "synthetic-password-1", urls = listOf("https://bank.example.invalid"),
                    favorite = true, modifiedAt = now
                ),
                `in`.evorez.vault.core.model.LoginItem(
                    title = "Synthetic Mail", username = "alice@example.invalid",
                    password = "synthetic-password-2", urls = listOf("https://mail.example.invalid"),
                    modifiedAt = now - 90_000L
                ),
                `in`.evorez.vault.core.model.TotpItem(
                    title = "Synthetic GitHub", issuer = "Synthetic GitHub",
                    secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", digits = 6, period = 30,
                    modifiedAt = now - 3_600_000L
                ),
                `in`.evorez.vault.core.model.NoteItem(
                    title = "Recovery kit", content = "synthetic recovery note contents",
                    modifiedAt = now - 7_200_000L
                )
            )
            activity.vault = vault.copy(items = items)
            activity.saveVault()
            activity.rerender()
        }
        DeviceTestHarness.idle()

        val report = StringBuilder()
        report.append("{\n")
        report.append("  \"commit\": \"").append(BuildCommit.SHA).append("\",\n")
        report.append("  \"display\": \"").append(activity.resources.displayMetrics.widthPixels)
            .append('x').append(activity.resources.displayMetrics.heightPixels).append("\",\n")
        report.append("  \"opticalTier\": \"").append(`in`.evorez.vault.app.ui.design.OpticalTiers.current.name).append("\",\n")
        report.append("  \"frameDrawScale\": 0.5,\n")
        report.append("  \"frames\": {\n")
        val tabs = listOf("Home", "Vault", "Settings")
        val entries = ArrayList<String>()
        for (tab in tabs) {
            DeviceTestHarness.click(activity, tab)
            DeviceTestHarness.idle()
            val m = measureFrame(activity)
            val build = measureBuild(activity, tab)
            entries.add("    \"$tab\": { " +
                "\"frameMedianMs\": ${"%.2f".format(m["medianMs"])}, " +
                "\"frameP90Ms\": ${"%.2f".format(m["p90Ms"])}, " +
                "\"frameMaxMs\": ${"%.2f".format(m["maxMs"])}, " +
                "\"tabSwitchClickToIdleMedianMs\": ${"%.2f".format(build)} }")
        }
        report.append(entries.joinToString(",\n")).append("\n  }\n}\n")

        val dir = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "nimbus-shots").also { it.mkdirs() }
        val perfFile = File(dir, "nimbus-perf.json")
        perfFile.writeText(report.toString())
        // Mirror into the shared Downloads folder exactly like the screenshots:
        // the shell user can read that path, and `run-as` cannot traverse
        // /storage/emulated/0 (which is why this file was missing from the
        // published artifact run after run).
        runCatching {
            val mirror = File("/sdcard/Download/nimbus-shots/nimbus-perf.json")
            if (mirror.parentFile?.mkdirs() == true || mirror.parentFile?.isDirectory == true) {
                perfFile.copyTo(mirror, overwrite = true)
            }
        }
    }
}

/** The commit the visual/perf artifacts were produced from (filled by the workflow). */
object BuildCommit {
    const val SHA: String = "local"
}
