package es.codeoverdose.taskify.platform

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import es.codeoverdose.taskify.client.supportedTaskLocale
import java.util.Locale

/**
 * Installed APK application boundary. The three APK applications consuming this
 * source disable language splits, ship every locale resource and need no
 * download, permission, preference or change to process-global Locale.
 */
fun taskLocaleContext(context: Context, config: Configuration, locale: Locale): Context =
    if (config.locales[0] == locale) context else context.createConfigurationContext(
        Configuration(config).apply { setLocales(LocaleList(locale)) }
    )

/** Generic notification/local settings copy outside the Compose tree. */
fun taskResourceContext(context: Context): Context {
    val config = context.resources.configuration
    val locale = supportedTaskLocale(List(config.locales.size()) { config.locales[it] })
    return taskLocaleContext(context, config, locale)
}
