package sk.simondev.tabula.reminders

import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.service.notification.Condition
import android.service.notification.ZenPolicy
import android.util.Log
import androidx.core.content.edit
import sk.simondev.tabula.MainActivity
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.l10n.l10n
import java.time.Duration
import java.time.Instant

/** What Do Not Disturb should be at a moment, and when that changes ([next], null = not in the planned time). */
data class SilenceState(val isOn: Boolean, val next: Instant?) {
    companion object {
        /** [windows]: `LessonIntervals.merged`, `[start, end)`. */
        fun at(now: Instant, windows: List<DateInterval>): SilenceState {
            val current = windows.firstOrNull { it.start <= now && now < it.end }
            return SilenceState(current != null, current?.end ?: windows.map { it.start }.filter { it > now }.minOrNull())
        }
    }
}

/**
 * "Silence this phone" (STUDENT_TOOLS.md §2): a Do Not Disturb rule of our own, switched by alarms at the lesson boundaries. The windows are kept
 * here, so a switch works without loading the timetable. Whatever makes the state uncertain (no access, no exact alarms, no windows) means off.
 * The rule belongs to the user once it exists: it is never changed, and a rule deleted or disabled in the system settings turns the switch off.
 */
class PhoneSilence(private val context: Context) {
    private val preferences = context.devicePreferences
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val alarmManager = context.getSystemService(AlarmManager::class.java)

    val isWanted: Boolean get() = preferences.getBoolean(wantedKey, false)
    val hasAccess: Boolean get() = manager.isNotificationPolicyAccessGranted
    val isExact: Boolean get() = alarmManager.canScheduleExactAlarms()

    fun setWanted(value: Boolean) {
        preferences.edit { putBoolean(wantedKey, value) }
        update()
    }

    /** The lessons of the next days; an empty list turns the silence off. */
    fun plan(windows: List<DateInterval>) {
        preferences.edit { putString(windowsKey, windows.joinToString(",") { "${it.start.toEpochMilli()}-${it.end.toEpochMilli()}" }) }
        update()
    }

    /** Puts the rule into the state of this moment and arms the next switch. Safe to call at any time. */
    @Synchronized
    fun update(now: Instant = Instant.now()) {
        val next = try {
            apply(now)
        } catch (error: SecurityException) {   // the access was taken away this moment
            Log.w("Tabula", "Do Not Disturb", error)
            null
        }
        arm(next)
        if (isWanted || preferences.contains(ruleKey)) Log.i("Tabula", "silence ${next ?: "off"}, access $hasAccess, exact $isExact")
    }

    private fun apply(now: Instant): SilenceState? {
        if (!hasAccess) {   // the rule may still exist (only the Settings page deletes it with the access), but it cannot be reached
            preferences.edit { remove(ruleKey) }
            return null
        }
        // `automaticZenRules` holds only our own. After "Clear data" nothing else remembers one.
        val rules = manager.automaticZenRules
        var id = preferences.getString(ruleKey, null)
        if (isWanted && id != null && rules[id]?.isEnabled != true) preferences.edit { putBoolean(wantedKey, false) }
        val wanted = isWanted
        for (other in rules.keys) if (!wanted || other != id) manager.removeAutomaticZenRule(other)
        if (!wanted) {
            preferences.edit { remove(ruleKey) }
            return null
        }
        if (id == null) {
            id = manager.addAutomaticZenRule(rule()) ?: return null
            preferences.edit { putString(ruleKey, id) }
        }
        val state = if (isExact) SilenceState.at(now, windows()) else SilenceState(false, null)
        // Repeating the same state does not undo what the user switched by hand; the opposite state ends that.
        manager.setAutomaticZenRuleState(id, Condition(conditionID, context.l10n("settings.quiet.rule.name"), if (state.isOn) Condition.STATE_TRUE else Condition.STATE_FALSE))
        return state
    }

    private fun rule(): AutomaticZenRule {
        val name = context.l10n("settings.quiet.rule.name")
        val settings = ComponentName(context, MainActivity::class.java)
        val policy = ZenPolicy.Builder().allowAlarms(true).build()   // the rest as the user set Do Not Disturb up
        return if (Build.VERSION.SDK_INT >= 35) AutomaticZenRule.Builder(name, conditionID).setType(AutomaticZenRule.TYPE_SCHEDULE_TIME)
            .setTriggerDescription(context.l10n("settings.quiet.rule.trigger")).setConfigurationActivity(settings)
            .setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY).setZenPolicy(policy).build()
        else AutomaticZenRule(name, null, settings, conditionID, policy, NotificationManager.INTERRUPTION_FILTER_PRIORITY, true)
    }

    private fun arm(state: SilenceState?) {
        val exact = context.deliverIntent("silence")
        // Android 12 drops exact alarms when the user takes that permission away. This one stays and ends the silence.
        val backup = context.deliverIntent("silence-end")
        alarmManager.cancel(exact)
        alarmManager.cancel(backup)
        val next = state?.next ?: return
        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), exact)
        if (state.isOn) alarmManager.setWindow(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), Duration.ofMinutes(10).toMillis(), backup)
    }

    private fun windows(): List<DateInterval> = preferences.getString(windowsKey, null).orEmpty().split(',').filter { it.isNotEmpty() }.map {
        val (start, end) = it.split('-')
        DateInterval(Instant.ofEpochMilli(start.toLong()), Instant.ofEpochMilli(end.toLong()))
    }

    companion object {
        /** Far more than the background refresh needs to plan again. */
        val horizon: Duration = Duration.ofDays(14)

        private val conditionID: Uri = Uri.parse("condition://sk.simondev.tabula/lessons")
        private const val wantedKey = "tabula.silence.wanted"
        private const val ruleKey = "tabula.silence.rule"
        private const val windowsKey = "tabula.silence.windows"
    }
}
