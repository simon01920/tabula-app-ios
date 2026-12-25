package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

// What `AppModel` rebuilds after a change. Rebuilding the calendar context, formatter, renderer and resolvers on every `apply` and every
// return to the app would redraw every tab, so `DerivedStateRebuild.needed` decides what actually changed.

/** The database collections the schedule resolvers are built from. */
data class ScheduleInputs(
    val timetables: List<Timetable>,
    val subjects: List<Subject>,
    val bellSchedules: List<BellSchedule>,
    val lessons: List<Lesson>,
    val terms: List<Term>,
    val breaks: List<CalendarBreak>,
    val overrides: List<ScheduleOverride>,
) {
    constructor(database: TabulaDatabase) : this(
        database.timetables, database.subjects, database.bellSchedules, database.lessons, database.terms, database.breaks, database.overrides,
    )
}

/** What a `TimetableFormatter` depends on (the locale carries the system's 24-hour switch as its `hc` keyword). */
data class FormatterInputs(val locale: Locale, val hourCycle: HourCycle, val timeZone: ZoneId)

/** Every input of `AppModel`'s derived state. [schedule] is null without a database. */
data class DerivedStateInputs(val context: CalendarContext, val formatter: FormatterInputs, val schedule: ScheduleInputs?) {
    companion object {
        fun of(settings: AppSettings, database: TabulaDatabase?, deviceTimeZone: ZoneId, locale: Locale): DerivedStateInputs {
            val context = CalendarEnvironment.context(settings, deviceTimeZone, locale)
            return DerivedStateInputs(context, FormatterInputs(locale, settings.hourCycle, context.timeZone), database?.let(::ScheduleInputs))
        }
    }
}

/** Which derived values to rebuild (and assign). */
data class DerivedStateRebuild(val context: Boolean, val formatter: Boolean, val resolvers: Boolean) {
    companion object {
        val everything = DerivedStateRebuild(context = true, formatter = true, resolvers = true)
        val nothing = DerivedStateRebuild(context = false, formatter = false, resolvers = false)

        /**
         * No [from] (first build) rebuilds everything. [forceEnvironment] rebuilds the context and the formatter even when the inputs
         * compare equal: pass true on a locale change and on a real return from the background (the system's regional preferences are not
         * all part of the locale). Resolvers still follow the comparison: they only read the context's zone and first weekday.
         */
        fun needed(from: DerivedStateInputs?, to: DerivedStateInputs, forceEnvironment: Boolean = false): DerivedStateRebuild {
            if (from == null) return everything
            val context = from.context != to.context
            return DerivedStateRebuild(
                context = forceEnvironment || context,
                formatter = forceEnvironment || from.formatter != to.formatter,
                resolvers = context || from.schedule != to.schedule,
            )
        }
    }
}

/** What the app's environment looked like at a refresh. */
data class EnvironmentFingerprint(
    val deviceTimeZone: ZoneId,
    val secondsFromGMT: Int,
    val formatter: FormatterInputs,
    val context: CalendarContext,
    /** The local day of `now` in [context]. */
    val today: LocalDate,
) {
    companion object {
        fun of(settings: AppSettings, deviceTimeZone: ZoneId, locale: Locale, now: Instant): EnvironmentFingerprint {
            val context = CalendarEnvironment.context(settings, deviceTimeZone, locale)
            return EnvironmentFingerprint(
                deviceTimeZone, deviceTimeZone.rules.getOffset(now).totalSeconds,
                FormatterInputs(locale, settings.hourCycle, context.timeZone), context, context.localDate(now),
            )
        }
    }
}

/** Whether returning to the app should refresh the environment (and fan out to reminders, widgets, live updates). */
object ForegroundRefreshPolicy {
    /** After a blip, refresh anyway once the last refresh is this old. */
    val blipRefreshAge: Duration = Duration.ofMinutes(5)

    /**
     * - [returningFromBackground]: the app was in the background since it was last active (or this is the first activation): always
     *   refreshes (permissions or pending notifications may have changed meanwhile).
     * - Otherwise (a short blip: notification shade, a call): only when the fingerprint changed, nothing was refreshed yet, the last
     *   refresh is at least [blipRefreshAge] old, or the clock went backwards.
     */
    fun shouldRefresh(
        returningFromBackground: Boolean, last: EnvironmentFingerprint?, lastRefreshAt: Instant?, current: EnvironmentFingerprint, now: Instant,
    ): Boolean {
        if (returningFromBackground || last == null || lastRefreshAt == null || last != current) return true
        val age = Duration.between(lastRefreshAt, now)
        return age.isNegative || age >= blipRefreshAge
    }
}
