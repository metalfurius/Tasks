package es.codeoverdose.taskify.client

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import java.util.Locale

/** Presentation only. Never changes process defaults, writes a preference or
 * translates stored task/history text. The first supported Android preference
 * wins; Spanish is the explicit fallback when none is supported. */
internal val SPANISH_LOCALE: Locale = Locale.forLanguageTag("es-ES")
internal fun supportedTaskLocale(preferences: List<Locale>): Locale =
    preferences.firstOrNull { it.language in setOf("es", "en", "fr") } ?: SPANISH_LOCALE

private fun effectiveLocale(config: Configuration) =
    supportedTaskLocale(List(config.locales.size()) { config.locales[it] })

private fun localizedConfig(config: Configuration, locale: Locale): Configuration =
    if (config.locales[0] == locale) config else Configuration(config).apply {
        setLocales(LocaleList(locale))
    }

/** Used also for generic notification strings in a worker without an Activity. */
fun taskResourceContext(context: Context): Context {
    val config = context.resources.configuration
    val target = localizedConfig(config, effectiveLocale(config))
    return if (target === config) context else context.createConfigurationContext(target)
}

@Composable
internal fun taskUiLocale(): Locale = effectiveLocale(LocalConfiguration.current)

/** Apply the same fallback to Compose/Material resource lookups, not merely our
 * own strings. For supported locales keep the real Activity context and config. */
@Composable
internal fun TaskLocaleContent(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val locale = effectiveLocale(config)
    val target = remember(config, locale) { localizedConfig(config, locale) }
    val presentation = remember(context, target) {
        if (target === config) context else context.createConfigurationContext(target)
    }
    val resources = if (target === config) LocalResources.current else presentation.resources
    CompositionLocalProvider(
        LocalContext provides presentation,
        LocalConfiguration provides target,
        LocalResources provides resources,
        LocalLayoutDirection provides LayoutDirection.Ltr,
        content = content,
    )
}
