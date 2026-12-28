package sk.simondev.tabula

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import sk.simondev.tabula.appshell.AppRootView
import sk.simondev.tabula.design.TabulaTheme
import sk.simondev.tabula.environment.AppServices
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.logic.LaunchArguments
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.logic.routing.ItemLinkURL
import sk.simondev.tabula.routing.RouteRegistry
import sk.simondev.tabula.logic.sharing.ShareInbound
import sk.simondev.tabula.sharing.parsedShare
import sk.simondev.tabula.widgets.TabulaWidget

class MainActivity : ComponentActivity() {
    private val services: AppServices get() = (application as TabulaApplication).services

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The system would fade its icon out first and leave a blank frame before LaunchView's identical mark.
        splashScreen.setOnExitAnimationListener { it.animate().alpha(0f).setDuration(150).withEndAction(it::remove) }
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        val app = application as TabulaApplication
        // Only debug builds obey the extras: any app can start an exported activity.
        val options = LaunchOptions.of(
            LaunchArguments(LaunchOptions.keys.flatMap { key -> intent.getStringExtra(key)?.let { listOf("-$key", it) }.orEmpty() }), BuildConfig.DEBUG,
        )
        if (BuildConfig.DEBUG) app.useLaunchOptions(options, intent.getStringExtra("TabulaLanguage"))
        val services = services
        val route = RouteRegistry.resolve(options.screen)
        lifecycleScope.launch { services.model.load() }
        if (services.environment.seed == null) lifecycleScope.launch(Dispatchers.Default) { TabulaWidget.publishPreviews(applicationContext) }
        if (savedInstanceState == null) open(intent)
        setContent {
            TabulaTheme(language = app.forcedLanguage) {
                CompositionLocalProvider(LocalServices provides services) { AppRootView(route) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    /** Widget, notification and shortcut taps (`tabula://open/…`) and share links. Anything else is ignored: every app can send us a link. */
    private fun open(intent: Intent) {
        // Reopened from the list of recent apps: the link was already handled.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val url = intent.dataString ?: return
        val inbound = ShareInbound.parseAppLink(url) ?: if (url.startsWith("https:")) parsedShare(url) else null
        if (inbound != null) services.navigation.openImport(inbound) else services.navigation.open(ItemLinkURL.link(url))
    }

    override fun onResume() {
        super.onResume()
        services.liveActivities.isAppActive = true
        services.model.sceneDidBecomeActive()
    }

    override fun onPause() {
        super.onPause()
        services.liveActivities.isAppActive = false
        lifecycleScope.launch { services.model.flush() }
        services.widgets.flushNow()
    }

    override fun onStop() {
        super.onStop()
        services.model.sceneDidEnterBackground()
        services.reminders.sceneDidEnterBackground()
        // The process may be killed any time after this returns, so the last edit must be on disk (nothing to do when onPause saved it).
        runBlocking { services.model.flush() }
        services.cloudSync?.sceneDidEnterBackground()
    }
}
