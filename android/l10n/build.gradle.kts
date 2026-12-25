plugins { alias(libs.plugins.android.library) }
android {
    namespace = "sk.simondev.tabula.l10n"
    compileSdk { version = release(37) }
    defaultConfig { minSdk = 30 }
}
