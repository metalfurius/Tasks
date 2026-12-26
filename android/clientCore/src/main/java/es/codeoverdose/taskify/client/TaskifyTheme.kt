package es.codeoverdose.taskify.client

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
)

/** Four actual desktop palettes, with stronger foreground accents/outlines for native contrast. */
enum class TaskTheme(val id: String, val label: Int, val dark: Boolean, val palette: TaskPalette) {
    LIGHT("light", R.string.theme_light, false, TaskPalette(
        primary = 0xFF5C43C9,
        onPrimary = 0xFFFFFFFF,
        background = 0xFFF8F8FB,
        surface = 0xFFFFFFFF,
        surfaceVariant = 0xFFECEFFC,
        onSurface = 0xFF0C0E16,
        onSurfaceVariant = 0xFF454C75,
        outline = 0xFF727A9A,
        error = 0xFFA92C35,
        primaryContainer = 0xFFE6E0FF,
        onPrimaryContainer = 0xFF2C185F,
        secondaryContainer = 0xFFE4DDF9,
        onSecondaryContainer = 0xFF2C2456,
    )),
    DARK("dark", R.string.theme_dark, true, TaskPalette(
        primary = 0xFFB5A4FF,
        onPrimary = 0xFF24144D,
        background = 0xFF141625,
        surface = 0xFF1E2139,
        surfaceVariant = 0xFF252945,
        onSurface = 0xFFF8F8FB,
        onSurfaceVariant = 0xFFDFE3FA,
        outline = 0xFF888EB0,
        error = 0xFFFFA4A4,
        primaryContainer = 0xFF4B3885,
        onPrimaryContainer = 0xFFECE5FF,
        secondaryContainer = 0xFF464155,
        onSecondaryContainer = 0xFFE8DFFB,
    )),
    SEPIA("sepia", R.string.theme_sepia, false, TaskPalette(
        primary = 0xFF8B4513,
        onPrimary = 0xFFFFF7EE,
        background = 0xFFFDF5E6,
        surface = 0xFFF4ECD8,
        surfaceVariant = 0xFFFAEBD7,
        onSurface = 0xFF5C4033,
        onSurfaceVariant = 0xFF6A4D38,
        outline = 0xFF996B46,
        error = 0xFF9B2830,
        primaryContainer = 0xFFEEDAC0,
        onPrimaryContainer = 0xFF4A2510,
        secondaryContainer = 0xFFE9DAC5,
        onSecondaryContainer = 0xFF493326,
    )),
    MIDNIGHT("midnight", R.string.theme_midnight, true, TaskPalette(
        primary = 0xFF82BCFF,
        onPrimary = 0xFF102F4B,
        background = 0xFF13141F,
        surface = 0xFF1A1B2E,
        surfaceVariant = 0xFF222436,
        onSurface = 0xFFE2E8F0,
        onSurfaceVariant = 0xFFC1CEDD,
        outline = 0xFF8393AD,
        error = 0xFFFFA4A4,
        primaryContainer = 0xFF214B78,
        onPrimaryContainer = 0xFFDFEEFF,
        secondaryContainer = 0xFF304057,
        onSecondaryContainer = 0xFFE2E8F0,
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
            inverseSurface = Color(p.onSurface), inverseOnSurface = Color(p.background), inversePrimary = Color(p.primary),
            error = Color(p.error),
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
    fun read(context: Context): TaskTheme = TaskTheme.fromId(runCatching {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
    }.getOrNull())
    fun write(context: Context, theme: TaskTheme) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, theme.id).apply()
    }
}

@Composable
internal fun TaskThemeDialog(theme: TaskTheme, onSelect: (TaskTheme) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.appearance)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().testTag("theme-dialog"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.appearance_local), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}
