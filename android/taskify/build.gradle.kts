plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "es.codeoverdose.taskify"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "es.codeoverdose.taskify"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.3-candidate-unconfigured"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Every supported language ships offline in this APK; no Play Core downloads.
    bundle { language { enableSplit = false } }
    sourceSets.getByName("main").kotlin.directories.add("../platformLocale/src/main/kotlin")
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { animationsDisabled = true }
    lint { abortOnError = true; warningsAsErrors = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
// No production configuration or release artifact can be built in this slice.
androidComponents { beforeVariants(selector().withBuildType("release")) { it.enable = false } }
dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation(project(":clientCore"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.activity:activity-ktx:1.13.1")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
