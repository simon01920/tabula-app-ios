plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "sk.simondev.tabula"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "sk.simondev.tabula"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Google Drive sync needs an OAuth client: docs/GOOGLE_DRIVE_SETUP.md. Until it exists the settings say "Not Available".
        buildConfigField("boolean", "GOOGLE_DRIVE_SYNC", "false")
        buildConfigField("String", "DRIVE_TEST_SERVER", "\"\"")
    }
    buildTypes { debug { buildConfigField("String", "DRIVE_TEST_SERVER", "\"${providers.gradleProperty("driveTestServer").getOrElse("")}\"") } }
    buildTypes { release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }   // as :logic, for its inline functions
    testOptions { unitTests.all { it.useJUnitPlatform() } }
    buildFeatures { compose = true; buildConfig = true }
}
dependencies {
    implementation(project(":design"))
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)
    implementation(libs.play.auth) // Google Drive sync: AuthorizationClient
    implementation(libs.play.wearable) // the snapshot for a Wear OS watch
    implementation(libs.mlkit.text)
    implementation(libs.mlkit.text.japanese)
    implementation(libs.mlkit.text.chinese)
    implementation(libs.mlkit.barcode)
    implementation(libs.mlkit.docscan)
    implementation(libs.zxing.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.compose)
    implementation(libs.glance.appwidget)
    implementation(libs.work.runtime)
    testImplementation(libs.junit)
    testRuntimeOnly(libs.junit.launcher)
}
