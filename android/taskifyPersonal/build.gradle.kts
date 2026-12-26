import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.File
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// No real configuration is read by ordinary public CI. A private release build must
// explicitly opt in and supply a validated file outside the whole checkout.
val enablePersonal = providers.gradleProperty("taskifyPersonalEnable").orNull == "true"
val suppliedPath = providers.gradleProperty("taskifyPersonalConfigFile").orNull
check(enablePersonal == (suppliedPath != null)) { "Personal release requires explicit enable and external private configuration" }
check(!enablePersonal || (providers.environmentVariable("GITHUB_ACTIONS").orNull != "true" &&
    providers.environmentVariable("CI").orNull.isNullOrBlank())) {
    "Private personal configuration is unavailable in CI"
}
val personalJson = if (enablePersonal) {
    val file = File(checkNotNull(suppliedPath))
    require(file.isAbsolute && file.isFile && file.length() in 1L..16_384L) { "Invalid external personal configuration" }
    val canonical = file.canonicalFile
    require(!canonical.toPath().startsWith(rootProject.rootDir.parentFile.canonicalFile.toPath())) {
        "Personal configuration must be outside the repository"
    }
    // Malformed parser diagnostics may quote the private JSON. Never propagate them.
    val values = try { JsonSlurper().parseText(canonical.readText()) as? Map<*, *> }
        catch (_: Exception) { null } ?: error("Invalid personal configuration")
    val fields = setOf("schemaVersion", "applicationId", "projectId", "projectNumber", "firebaseApplicationId",
        "webOAuthClientId", "apiKey", "ownerFirebaseUid", "ownerGoogleSubject", "signingSha256")
    require(values.keys == fields && values["schemaVersion"] == 1) { "Invalid personal configuration schema" }
    fun field(key: String): String = (values[key] as? String)?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
        ?: error("Invalid personal configuration field")
    val project = field("projectId")
    val number = field("projectNumber")
    require(field("applicationId") == "es.codeoverdose.taskify" &&
        project.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")) && !project.startsWith("demo-") &&
        number.matches(Regex("[0-9]{1,30}")) &&
        field("firebaseApplicationId").matches(Regex("1:" + number + ":android:[A-Za-z0-9]+")) &&
        field("webOAuthClientId").matches(Regex(number + "-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com")) &&
        field("apiKey").length in 20..256 && field("apiKey").none(Char::isWhitespace) &&
        field("ownerFirebaseUid").length <= 128 && field("ownerGoogleSubject").length <= 256 &&
        field("signingSha256").matches(Regex("[a-fA-F0-9]{64}"))
    ) { "Personal configuration identity fields do not match registration contract" }
    // Client metadata is injected only into a local authorised build, never printed or committed.
    JsonOutput.toJson(values)
} else ""

android {
    namespace = "es.codeoverdose.taskify.personal"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "es.codeoverdose.taskify"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.4-personal"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    flavorDimensions += "connection"
    productFlavors {
        create("fixture") {
            dimension = "connection"
            applicationIdSuffix = ".personalfixture"
            buildConfigField("boolean", "PERSONAL_LIVE", "false")
            buildConfigField("String", "PERSONAL_CONFIGURATION", "\"\"")
        }
        create("personal") {
            dimension = "connection"
            buildConfigField("boolean", "PERSONAL_LIVE", "true")
            buildConfigField("String", "PERSONAL_CONFIGURATION", JsonOutput.toJson(Base64.getEncoder().encodeToString(personalJson.toByteArray(Charsets.UTF_8))))
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { animationsDisabled = true }
    lint { abortOnError = true; warningsAsErrors = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
androidComponents {
    beforeVariants(selector().withFlavor("connection" to "fixture")) { if (it.buildType != "debug") it.enable = false }
    // Release is deliberately unsigned. Actual stable signing/custody is a separate private gate.
    beforeVariants(selector().withFlavor("connection" to "personal")) {
        if (!enablePersonal || it.buildType != "release") it.enable = false
    }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(project(":clientCore"))
    implementation(project(":firebaseClient"))
    implementation(project(":googleIdentity"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
