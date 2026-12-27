package es.codeoverdose.taskify.client

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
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
fun supportedTaskLocale(preferences: List<Locale>): Locale =
    preferences.firstOrNull { it.language in setOf("es", "en", "fr") } ?: SPANISH_LOCALE

private fun effectiveLocale(config: Configuration) =
    supportedTaskLocale(List(config.locales.size()) { config.locales[it] })

/** Android locale mutation belongs to the installed application, which can
 * guarantee all language resources are packaged together (no language splits). */
typealias TaskLocaleContextFactory = (Context, Configuration, Locale) -> Context

// A Material modal (e.g. an editor sheet) creates a separate Android
// window/Compose owner. Keep the root app-selected formatting locale rather
// than resolving a second, potentially different owner Configuration there.
private val LocalTaskUiLocale = compositionLocalOf<Locale?> { null }

@Composable
internal fun taskUiLocale(): Locale = LocalTaskUiLocale.current ?: effectiveLocale(LocalConfiguration.current)

/** Apply the same fallback to Compose/Material resource lookups, not merely our
 * own strings. For supported locales keep the real Activity context and config. */
@Composable
internal fun TaskLocaleContent(factory: TaskLocaleContextFactory?, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val locale = effectiveLocale(config)
    val needsOverride = config.locales[0] != locale && factory != null
    // All real application entry points supply the shared application
    // platform helper. Supported-locale synthetic compositions need no override.
    val presentation = remember(context, config, locale, factory) {
        if (needsOverride) checkNotNull(factory)(context, config, locale) else context
    }
    val target = if (needsOverride) presentation.resources.configuration else config
    val resources = if (needsOverride) presentation.resources else LocalResources.current
    CompositionLocalProvider(
        LocalTaskUiLocale provides locale,
        LocalContext provides presentation,
        LocalConfiguration provides target,
        LocalResources provides resources,
        LocalLayoutDirection provides LayoutDirection.Ltr,
        content = content,
    )
}
