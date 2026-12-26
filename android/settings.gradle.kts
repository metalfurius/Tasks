pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose") {
                useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:" + requested.version)
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
check(gradle.gradleVersion == "9.6.0") { "Use the documented Gradle 9.6.0 distribution" }
rootProject.name = "TaskifyNativeDemo"
include(":app", ":clientCore", ":firebaseClient", ":firebaseSandbox", ":taskify", ":googleIdentity", ":taskifyPersonal")
