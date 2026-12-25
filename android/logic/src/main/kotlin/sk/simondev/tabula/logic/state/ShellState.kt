package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.AppSettings
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.support.compareScalars
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

/** What the root of the app shows. */
sealed interface ShellPhase {
    data object Loading : ShellPhase
    /** No data or onboarding not completed. */
    data object Onboarding : ShellPhase
    /** The tab bar. */
    data object Main : ShellPhase
    /** Nothing can be shown; never offers onboarding (it would overwrite recoverable data). */
    data class Blocked(val problem: StoreProblem) : ShellPhase

    companion object {
        /** The phase for a load state and the current database. */
        fun derive(isLoading: Boolean, problem: StoreProblem?, database: TabulaDatabase?): ShellPhase = when {
            problem != null -> Blocked(problem)
            isLoading -> Loading
            database?.settings?.onboardingCompletedAt == null || database.timetables.all { it.isDeleted } -> Onboarding
            else -> Main
        }
    }
}

/** The timetable the app opens with. */
object ActiveTimetable {
    /** Live timetables in display order (`sortIndex`, then name, then ID for a total order). */
    fun ordered(database: TabulaDatabase): List<Timetable> = database.timetables.filter { !it.isDeleted }.sortedWith(
        compareBy<Timetable> { it.sortIndex }.thenComparator { a, b -> compareScalars(a.name, b.name) }.thenBy { it.id },
    )

    /** `settings.activeTimetableID` when it names a live timetable, else the first live timetable in display order. */
    fun resolve(database: TabulaDatabase): Timetable? =
        ordered(database).let { live -> live.firstOrNull { it.id == database.settings.activeTimetableID } ?: live.firstOrNull() }
}

/** Builds [CalendarContext]s from the device environment. */
object CalendarEnvironment {
    private val weekdayKeywords = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    /** The locale's first weekday, including the system's "First day of week" preference (the `fw` keyword, Android 14+). */
    fun firstWeekday(of: Locale): Weekday = Weekday.of(weekdayKeywords.indexOf(of.getUnicodeLocaleType("fw")) + 1)
        ?: Weekday.sunday.takeIf { of.country == "CN" } // as on iOS; newer ICU data says Monday
        ?: Weekday.of(WeekFields.of(of).firstDayOfWeek.value)!!

    /** The context for [settings] on a device in [deviceTimeZone] with [locale]. */
    fun context(settings: AppSettings, deviceTimeZone: ZoneId, locale: Locale): CalendarContext =
        CalendarContext(settings, deviceTimeZone, firstWeekday(of = locale))
}
