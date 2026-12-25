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
    buildFeatures { compose = true }
}
dependencies {
    implementation(project(":logic"))
    implementation(project(":l10n"))
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.wear.compose.material3)
}
