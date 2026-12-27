package es.codeoverdose.taskify.personal

import android.os.Bundle
import android.Manifest
import android.content.Intent
import androidx.core.net.toUri
import android.widget.Toast
import android.content.ActivityNotFoundException
import es.codeoverdose.taskify.platform.taskResourceContext
import es.codeoverdose.taskify.platform.taskLocaleContext
import android.os.Build
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import es.codeoverdose.taskify.client.ClientReminderUi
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

/** The personal launcher either validates its install or presents a closed configuration error. */
class PersonalActivity : ComponentActivity() {
    private val reminderController by lazy { (application as PersonalApplication).reminders() }
    private var permissionRequest: String? = null
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionRequest?.let { reminderController.finishEnable(it, granted) }
        permissionRequest = null
    }
    private val remindersUi = object : ClientReminderUi {
        override val state get() = reminderController.state
        override fun enable() {
            val token = reminderController.beginEnable() ?: return
            if (Build.VERSION.SDK_INT >= 33 && !reminderController.permissionGranted()) {
                permissionRequest = token
                try { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                catch (_: Exception) { permissionRequest = null; reminderController.finishEnable(token, false) }
            } else reminderController.finishEnable(token, true)
        }
        override fun disable() = reminderController.disable()
        override fun quietHours(startMinute: Int, endMinute: Int) = reminderController.quietHours(startMinute, endMinute)
        override fun systemSettings() {
            runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
        }
    }

    private val runtime: PersonalRuntime? by lazy {
        runCatching { FlavorComposition.obtain(applicationContext) }.getOrNull()
    }
    private val model: TaskifyViewModel by viewModels {
        viewModelFactory {
            initializer {
                val connection = runtime
                TaskifyViewModel(connection?.profile ?: ClientProfile.PERSONAL_CONFIGURATION_INVALID,
                    existingBackendFactory = connection?.let { it::existing }, reminderHooks = connection?.let { reminderController }) { gate ->
                    checkNotNull(connection).open(gate)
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

    private fun openLanguageSettings() {
        // Android owns the preference and Activity recreation. No custom
        // persisted state, permission, account or network operation is required.
        val intent = if (Build.VERSION.SDK_INT >= 33)
            Intent(Settings.ACTION_APP_LOCALE_SETTINGS, "package:$packageName".toUri())
        else Intent(Settings.ACTION_LOCALE_SETTINGS)
        try { startActivity(intent) }
        catch (_: ActivityNotFoundException) {
            val copy = taskResourceContext(this)
            Toast.makeText(this, copy.getString(if (Build.VERSION.SDK_INT >= 33)
                es.codeoverdose.taskify.client.R.string.language_settings_detail
            else es.codeoverdose.taskify.client.R.string.language_device_detail), Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime?.attach(this)
        darkBars = TaskThemePreferences.read(applicationContext).dark
        applyThemeBars()
        setContent {
            TaskifyApp(model, reminders = runtime?.let { remindersUi }, localeContextFactory = ::taskLocaleContext, onLanguageSettings = ::openLanguageSettings) { dark ->
                if (darkBars != dark) {
                    darkBars = dark
                    applyThemeBars()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        reminderController.refresh()
    }

    override fun onDestroy() {
        runtime?.detach(this)
        super.onDestroy()
    }

    // Dialogs/menus have their own Window. When the app regains focus, restore the
    // current app palette after SystemUI drops the dialog's previous appearance.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyThemeBars()
    }
}
