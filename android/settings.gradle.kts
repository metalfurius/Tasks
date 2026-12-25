pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
check(gradle.gradleVersion == "9.6.0") { "Use the documented Gradle 9.6.0 distribution" }
rootProject.name = "TaskifyNativeDemo"
include(":app")
