plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "sk.simondev.tabula.design"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 31 }
    buildFeatures { compose = true }
}
dependencies {
    api(project(":logic"))
    api(project(":l10n"))
    api(platform(libs.compose.bom))
    api(libs.compose.ui)
    api(libs.compose.foundation)
    api(libs.compose.animation)
    api(libs.activity.compose)
    api(libs.haze)
    implementation(libs.haze.glass)
    implementation(libs.haze.blur)
}
