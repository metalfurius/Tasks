package es.codeoverdose.taskify

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import es.codeoverdose.taskify.client.ClientProfile
import es.codeoverdose.taskify.client.TaskifyApp
import es.codeoverdose.taskify.platform.taskLocaleContext
import es.codeoverdose.taskify.client.TaskifyViewModel
import es.codeoverdose.taskify.client.TaskThemePreferences

/** The real application namespace begins here, but this candidate cannot connect to any backend. */
class TaskifyActivity : ComponentActivity() {
    private val model: TaskifyViewModel by viewModels {
        viewModelFactory {
            initializer {
                TaskifyViewModel(ClientProfile.CANDIDATE_UNCONFIGURED) {
                    error("Production connection is not configured or authorized")
                }
            }
        }
    }
    private var darkBars = true

    private fun applyThemeBars() {
        val transparent = android.graphics.Color.TRANSPARENT
        // The configuration listener retains this detector; it must read the current
        // palette, not the theme chosen at Activity creation.
        val style = SystemBarStyle.auto(transparent, transparent) { darkBars }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !darkBars
            isAppearanceLightNavigationBars = !darkBars
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        darkBars = TaskThemePreferences.read(applicationContext).dark
        applyThemeBars()
        setContent {
            TaskifyApp(model, localeContextFactory = ::taskLocaleContext) { dark ->
                if (darkBars != dark) {
                    darkBars = dark
                    applyThemeBars()
                }
            }
        }
    }

    // Dialogs/menus have their own Window. When the app regains focus, restore the
    // current app palette after SystemUI drops the dialog's previous appearance.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyThemeBars()
    }
}
