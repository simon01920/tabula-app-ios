plugins { alias(libs.plugins.android.library) }
android {
    namespace = "sk.simondev.tabula.l10n"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 30 }
}
