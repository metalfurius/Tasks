plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The public release is a deliberately UNCONFIGURED, unsigned template only.
// No private file, build property, environment variable or secret can configure it.
val enableTemplate = providers.gradleProperty("taskifyPersonalTemplate").orNull == "true"
val upgradeProbe = providers.gradleProperty("taskifyPersonalTemplateUpgradeProbe").orNull
check(upgradeProbe == null || (enableTemplate && upgradeProbe == "13" &&
    providers.environmentVariable("GITHUB_ACTIONS").orNull == "true")) {
    "Only the public synthetic upgrade probe may compile version 13"
}
check(!providers.gradleProperty("taskifyPersonalEnable").isPresent &&
    !providers.gradleProperty("taskifyPersonalConfigFile").isPresent) {
    "Private metadata is not accepted by the template build"
}
val fixedAsset = "assets/task0s/personal-config-v1.json"
for (sourceSet in listOf("main", "personal", "release", "personalRelease", "fixture", "debug", "fixtureDebug")) {
    check(!file("src/" + sourceSet + "/" + fixedAsset).exists()) {
        "The unsigned template must not contain personal configuration"
    }
}

android {
    namespace = "es.codeoverdose.taskify.personal"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "es.codeoverdose.taskify"
        minSdk = 26
        targetSdk = 37
        versionCode = if (upgradeProbe == "13") 13 else 12
        versionName = "0.9.6-locales"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    flavorDimensions += "connection"
    productFlavors {
        create("fixture") {
            dimension = "connection"
            applicationIdSuffix = ".personalfixture"
            buildConfigField("boolean", "PERSONAL_LIVE", "false")
        }
        create("personal") {
            dimension = "connection"
            buildConfigField("boolean", "PERSONAL_LIVE", "true")
        }
    }
    buildTypes {
        getByName("release") {
            isDebuggable = false
            isMinifyEnabled = false
            // No signingConfig. Never substitute a debug key for this template.
            signingConfig = null
        }
    }
    // Every supported language ships offline in this APK; no Play Core downloads.
    bundle { language { enableSplit = false } }
    // AGP's supported locale generation owns the API-33 manifest attribute.
    // Exclude unsupported language families inherited from SDK resources.
    androidResources {
        generateLocaleConfig = true
        localeFilters += listOf("es", "en", "fr")
    }
    sourceSets.getByName("main").kotlin.directories.add("../platformLocale/src/main/kotlin")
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
    // A monolithic unconfigured release is explicitly enabled only for the public template.
    // AGP release has no signing configuration; the owner signs offline after asset injection.
    beforeVariants(selector().withFlavor("connection" to "personal")) {
        if (!enableTemplate || it.buildType != "release") it.enable = false
    }
}
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(project(":clientCore"))
    implementation(project(":firebaseClient"))
    implementation(project(":googleIdentity"))
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    androidTestImplementation("androidx.work:work-testing:2.12.0")
    // The Activity Result permission contract requires a compatible Fragment
    // transitively brought by credential/Google SDKs; do not suppress that lint.
    implementation("androidx.fragment:fragment:1.9.2")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    // The genuine selected-day semantics test uses the same bundled Material3
    // formatter. clientCore's implementation dependency is not exposed to tests.
    androidTestImplementation("androidx.compose.material3:material3")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
