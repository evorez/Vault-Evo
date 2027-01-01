package `in`.evorez.vault.app.ui.design

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowInsets
import `in`.evorez.vault.app.ui.Ui

/**
 * Edge-to-edge safe area for the framework-View app.
 *
 * NIMBUS paints its aurora behind the system bars, so the content has to know
 * how tall the status and navigation bars are.  The insets are read once from
 * the root view's [View.setOnApplyWindowInsetsListener] and cached here; every
 * screen reads [top]/[bottom] while building its column, and the shell reads
 * [bottom] to lift its floating nav above the gesture bar.
 */
object SafeArea {

    @Volatile var top: Int = 0
        private set
    @Volatile var bottom: Int = 0
        private set

    /** Called with `true` when the insets changed and the screen should rebuild. */
    var onChanged: (() -> Unit)? = null

    fun attach(activity: Activity, root: View) {
        root.setOnApplyWindowInsetsListener { _, insets ->
            val newTop: Int
            val newBottom: Int
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                newTop = bars.top
                newBottom = bars.bottom
            } else {
                @Suppress("DEPRECATION")
                newTop = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                newBottom = insets.systemWindowInsetBottom
            }
            val changed = newTop != top || newBottom != bottom
            top = newTop
            bottom = newBottom
            if (changed) onChanged?.invoke()
            insets
        }
    }

    /** Makes the system bars transparent so the aurora shows behind them. */
    fun edgeToEdge(activity: Activity) {
        val window = activity.window
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = if (Build.VERSION.SDK_INT >= 29) Color.TRANSPARENT else Ui.Colors.background
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        applyBarIcons(activity)
    }

    /** Status/navigation bar icon polarity follows the theme. */
    fun applyBarIcons(activity: Activity) {
        val decor = activity.window.decorView
        if (Build.VERSION.SDK_INT >= 30) {
            val controller = activity.window.insetsController ?: return
            val light = Ui.Colors.isLight
            controller.setSystemBarsAppearance(
                if (light) android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        } else {
            @Suppress("DEPRECATION")
            var flags = decor.systemUiVisibility
            flags = flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            if (Ui.Colors.isLight) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            if (Build.VERSION.SDK_INT >= 26) {
                flags = flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
                if (Ui.Colors.isLight) flags = flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            decor.systemUiVisibility = flags
        }
    }
}
