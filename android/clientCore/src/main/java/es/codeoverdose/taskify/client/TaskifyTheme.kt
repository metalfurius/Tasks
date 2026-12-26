package es.codeoverdose.taskify.client

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

data class TaskPalette(
    val primary: Long,
    val onPrimary: Long,
    val background: Long,
    val surface: Long,
    val surfaceVariant: Long,
    val onSurface: Long,
    val onSurfaceVariant: Long,
    val outline: Long,
    val error: Long,
    val primaryContainer: Long,
    val onPrimaryContainer: Long,
    val secondaryContainer: Long,
    val onSecondaryContainer: Long,
    val due: Long,
    val success: Long,
)

/** Task0s Gravity: four coherent native palettes, independent of desktop web CSS. */
enum class TaskTheme(val id: String, val label: Int, val dark: Boolean, val palette: TaskPalette) {
    LIGHT("light", R.string.theme_light, false, TaskPalette(
        primary = 0xFF4C48AC,
        onPrimary = 0xFFFFFFFF,
        background = 0xFFF5F4FC,
        surface = 0xFFFFFFFF,
        surfaceVariant = 0xFFE6E3FB,
        onSurface = 0xFF1B1B33,
        onSurfaceVariant = 0xFF4B4D6A,
        outline = 0xFF797D9A,
        error = 0xFFA92C35,
        primaryContainer = 0xFFE6E3FB,
        onPrimaryContainer = 0xFF1B1B33,
        secondaryContainer = 0xFFE6E3FB,
        onSecondaryContainer = 0xFF1B1B33,
        due = 0xFF875600,
        success = 0xFF17633C,
    )),
    DARK("dark", R.string.theme_dark, true, TaskPalette(
        primary = 0xFFB9B5FF,
        onPrimary = 0xFF211B4D,
        background = 0xFF120B24,
        surface = 0xFF281C40,
        surfaceVariant = 0xFF38264F,
        onSurface = 0xFFF4F3FF,
        onSurfaceVariant = 0xFFB8BEDD,
        outline = 0xFF8288AE,
        error = 0xFFFFACA8,
        primaryContainer = 0xFF38264F,
        onPrimaryContainer = 0xFFF4F3FF,
        secondaryContainer = 0xFF38264F,
        onSecondaryContainer = 0xFFF4F3FF,
        due = 0xFFFFD58A,
        success = 0xFF9EE6BF,
    )),
    SEPIA("sepia", R.string.theme_sepia, false, TaskPalette(
        primary = 0xFF68466D,
        onPrimary = 0xFFFFFFFF,
        background = 0xFFF7F1E5,
        surface = 0xFFFFFBF1,
        surfaceVariant = 0xFFECE1ED,
        onSurface = 0xFF332C32,
        onSurfaceVariant = 0xFF5D4B56,
        outline = 0xFF927A82,
        error = 0xFF9B2830,
        primaryContainer = 0xFFECE1ED,
        onPrimaryContainer = 0xFF332C32,
        secondaryContainer = 0xFFECE1ED,
        onSecondaryContainer = 0xFF332C32,
        due = 0xFF80530B,
        success = 0xFF245F3C,
    )),
    MIDNIGHT("midnight", R.string.theme_midnight, true, TaskPalette(
        primary = 0xFFA5C7FF,
        onPrimary = 0xFF12264A,
        background = 0xFF080C1B,
        surface = 0xFF12182B,
        surfaceVariant = 0xFF1C2947,
        onSurface = 0xFFEFF4FF,
        onSurfaceVariant = 0xFFB7C5E2,
        outline = 0xFF8292B6,
        error = 0xFFFFACA8,
        primaryContainer = 0xFF1C2947,
        onPrimaryContainer = 0xFFEFF4FF,
        secondaryContainer = 0xFF1C2947,
        onSecondaryContainer = 0xFFEFF4FF,
        due = 0xFFFFD58A,
        success = 0xFF8FE1B5,
    ));

    fun colorScheme(): ColorScheme {
        val p = palette
        val base = if (dark) darkColorScheme() else lightColorScheme()
        return base.copy(
            primary = Color(p.primary), onPrimary = Color(p.onPrimary),
            primaryContainer = Color(p.primaryContainer), onPrimaryContainer = Color(p.onPrimaryContainer),
            secondary = Color(p.primary), onSecondary = Color(p.onPrimary),
            secondaryContainer = Color(p.secondaryContainer), onSecondaryContainer = Color(p.onSecondaryContainer),
            tertiary = Color(p.primary), onTertiary = Color(p.onPrimary),
            tertiaryContainer = Color(p.primaryContainer), onTertiaryContainer = Color(p.onPrimaryContainer),
            background = Color(p.background), onBackground = Color(p.onSurface),
            surface = Color(p.surface), onSurface = Color(p.onSurface),
            surfaceVariant = Color(p.surfaceVariant), onSurfaceVariant = Color(p.onSurfaceVariant),
            surfaceTint = Color(p.primary), outline = Color(p.outline), outlineVariant = Color(p.outline).copy(alpha = 0.55f),
            inverseSurface = Color(p.onSurface), inverseOnSurface = Color(p.background), inversePrimary = Color(p.primaryContainer),
            error = Color(p.error), onError = if (dark) Color(0xFF3D121B) else Color.White,
            errorContainer = Color(p.surfaceVariant), onErrorContainer = Color(p.error),
            surfaceContainer = Color(p.surface), surfaceContainerHigh = Color(p.surfaceVariant),
            surfaceContainerHighest = Color(p.surfaceVariant), surfaceContainerLow = Color(p.surface),
            surfaceContainerLowest = Color(p.background), surfaceBright = Color(p.surfaceVariant), surfaceDim = Color(p.background),
        )
    }

    companion object {
        fun fromId(id: String?): TaskTheme = entries.firstOrNull { it.id == id } ?: DARK
    }
}

/** App-private appearance only: no UID, account data, sync, network, or backup transfer. */
object TaskThemePreferences {
    private const val FILE = "taskify_visual_v1"
    private const val KEY = "theme"
    private const val TOUCH_KEY = "touch_feedback"
    fun read(context: Context): TaskTheme = TaskTheme.fromId(runCatching {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
    }.getOrNull())
    fun write(context: Context, theme: TaskTheme) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, theme.id).apply()
    }
    // Enabled means defer to Android's touch feedback setting, not bypass it.
    fun touchFeedback(context: Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(TOUCH_KEY, true)
    }.getOrDefault(false)
    fun writeTouchFeedback(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(TOUCH_KEY, enabled).apply()
    }
    internal fun observeTouchFeedback(context: Context, changed: (Boolean) -> Unit): () -> Unit {
        val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == TOUCH_KEY) changed(touchFeedback(context))
        }
        preferences.registerOnSharedPreferenceChangeListener(observer)
        changed(touchFeedback(context))
        return { preferences.unregisterOnSharedPreferenceChangeListener(observer) }
    }
}

@Composable
internal fun TaskThemeDialog(theme: TaskTheme, touchFeedback: Boolean, onTouchFeedback: (Boolean) -> Unit,
    onSelect: (TaskTheme) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.appearance)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("theme-dialog"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.appearance_local), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.selectableGroup()) {
                for (choice in TaskTheme.entries) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected = choice == theme, onClick = { onSelect(choice) }, role = Role.RadioButton)
                        .testTag("theme-" + choice.id), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == theme, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(choice.label), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (tone in listOf(choice.palette.background, choice.palette.surface, choice.palette.primary)) {
                                Surface(shape = CircleShape, modifier = Modifier.size(18.dp), color = Color(tone), border = androidx.compose.foundation.BorderStroke(1.dp, Color(choice.palette.outline))) {}
                            }
                        }
                    }
                }
                }
                HorizontalDivider(Modifier.padding(top = 6.dp, bottom = 2.dp))
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = touchFeedback, role = Role.Switch, onValueChange = onTouchFeedback)
                    .testTag("touch-feedback"), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.touch_feedback), style = MaterialTheme.typography.bodyLarge)
                        Text(stringResource(R.string.touch_feedback_detail), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = touchFeedback, onCheckedChange = null)
                }
                Text(stringResource(R.string.motion_system), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.testTag("appearance-close")) { Text(stringResource(R.string.close)) } },
    )
}
