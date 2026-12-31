package sk.simondev.tabula

import android.app.Application
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.LocaleList
import androidx.core.content.ContextCompat
import sk.simondev.tabula.environment.AppEnvironment
import sk.simondev.tabula.environment.AppServices
import sk.simondev.tabula.environment.clearTemporaryFiles
import sk.simondev.tabula.logic.launch.LaunchOptions
import sk.simondev.tabula.reminders.PhoneSilence
import sk.simondev.tabula.reminders.ReminderSchedule

/** Owns [AppServices] from before any activity, receiver or worker of the process runs. */
class TabulaApplication : Application() {
    lateinit var services: AppServices
        private set
    /** The pending reminders and alarms; its own, because receivers need it before the timetable is loaded. */
    val schedule by lazy { ReminderSchedule(this) }
    /** Do Not Disturb during lessons; for the same reason its own. */
    val silence by lazy { PhoneSilence(this) }
    /** Language forced by a screenshot run; null = the app's own. */
    var forcedLanguage: String? = null
        private set
    private lateinit var locales: LocaleList

    override fun onCreate() {
        super.onCreate()
        clearTemporaryFiles(this)
        locales = resources.configuration.locales
        services = AppServices(this, AppEnvironment.live(this))
        // After a force stop Android has forgotten the alarms.
        silence.update()
        schedule.arm()
        // Zone, clock, date, 24-hour, language and Do Not Disturb access changes while the process lives.
        val filter = IntentFilter().apply {
            for (action in listOf(Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_DATE_CHANGED, Intent.ACTION_LOCALE_CHANGED,
                NotificationManager.ACTION_NOTIFICATION_POLICY_ACCESS_GRANTED_CHANGED)) addAction(action)
        }
        ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = services.model.refreshEnvironment(forceEnvironment = true)
        }, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Debug builds: replaces the services by ones on sample data, unless they already run with these options. */
    fun useLaunchOptions(options: LaunchOptions, language: String?) {
        if (!BuildConfig.DEBUG || services.environment.launchOptions == options && forcedLanguage == language) return
        forcedLanguage = language
        val seed = options.seed
        services = AppServices(this, if (seed != null) AppEnvironment.seed(this, seed, options, language) else AppEnvironment.live(this, options))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // The app's own language was changed in the system settings.
        if (newConfig.locales == locales) return
        locales = newConfig.locales
        services.model.refreshEnvironment(forceEnvironment = true)
    }
}
