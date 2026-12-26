plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "sk.simondev.tabula.wear"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "sk.simondev.tabula" // must equal the phone app's id for the Data Layer
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes { release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.all { it.useJUnitPlatform() } }
    buildFeatures { compose = true; buildConfig = true }
    bundle { language { enableSplit = false } } // the watch shows the phone app's language, which may not be its own
}
dependencies {
    implementation(project(":design")) // colours, fonts, symbols, NowMarker, SubjectBadge, catalog texts
    implementation(libs.wear.compose.material3)
    implementation(libs.wear.complications)
    implementation(libs.wear.tiles) // the Smart Stack card of the Apple Watch
    implementation(libs.wear.protolayout)
    implementation(libs.concurrent.futures) // the ListenableFuture a tile returns
    implementation(libs.play.wearable)
    testImplementation(libs.junit)
    testRuntimeOnly(libs.junit.launcher)
}
