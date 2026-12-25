package sk.simondev.tabula

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import sk.simondev.tabula.debug.debugScreens
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.TabulaTheme

/** What a screenshot run asks for (the iOS launch arguments `-TabulaScreen`, `-TabulaSeed`, `-TabulaLanguage`). */
data class LaunchOptions(val screen: String?, val seed: String?, val language: String?)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        // Only debug builds obey the extras: any app can start an exported activity.
        val options = if (BuildConfig.DEBUG) LaunchOptions(intent.getStringExtra("TabulaScreen"), intent.getStringExtra("TabulaSeed"), intent.getStringExtra("TabulaLanguage"))
            else LaunchOptions(null, null, null)
        setContent {
            TabulaTheme(language = options.language) {
                val screen = debugScreens[options.screen]
                if (screen != null) screen() else NavigationPage("Tabula") {}
            }
        }
    }
}
