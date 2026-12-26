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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparent = android.graphics.Color.TRANSPARENT
        val initial = if (TaskThemePreferences.read(applicationContext).dark) SystemBarStyle.dark(transparent)
            else SystemBarStyle.light(transparent, transparent)
        enableEdgeToEdge(statusBarStyle = initial, navigationBarStyle = initial)
        setContent {
            TaskifyApp(model) { dark ->
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
        }
    }
}
