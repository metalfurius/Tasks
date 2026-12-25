plugins {
    id("com.android.application") version "9.5.3" apply false
    // Match AGP 9.5's built-in Kotlin runtime/compiler; do not apply kotlin-android again.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10" apply false
}
