pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
check(gradle.gradleVersion == "8.11.1") { "Use the documented Gradle 8.11.1 distribution" }
rootProject.name = "TaskifyNativeDemo"
include(":app")
