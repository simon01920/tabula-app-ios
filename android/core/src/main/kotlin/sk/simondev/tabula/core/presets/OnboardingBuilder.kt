package sk.simondev.tabula.core.presets

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/**
 * The user's onboarding answers; null answers fall back to the profile preset. Names are user-visible text, so the UI passes them
 * already localised.
 */
data class OnboardingAnswers(
    val profile: UserProfile,
    /** Name of the first timetable. */
    val timetableName: String,
    val timetableEmoji: String? = null,
    /** Name of the generated bell schedule (if one is generated). */
    val bellScheduleName: String,
    val rotation: RotationScheme = RotationScheme.None,
    /** Null = preset (or the secondary template when the preset says "Ask"). */
    val timeStructure: TimeStructureChoice? = null,
    val visibleFields: Set<LessonField>? = null,
    val enabledDays: Set<Weekday>? = null,
    val defaultView: TimetableViewKind? = null,
    /** Optional term/semester. */
    val term: TermAnswer? = null,
    /** Reminder kinds to enable; null = the preset's own flags. Rules for other targets are still created, but disabled. */
    val enabledReminderTargets: Set<ReminderTarget>? = null,
    val weekStartOverride: Weekday? = null,
    /** The locale's first weekday at onboarding. Fixes `rotationWeekStart` = `weekStartOverride ?: localeFirstWeekday`. */
    val localeFirstWeekday: Weekday = Weekday.monday,
    val hourCycle: HourCycle = HourCycle.auto,
    val timeZoneMode: TimeZoneMode = TimeZoneMode.FollowDevice,
    val palettePackID: PalettePackID = PalettePackID.classic,
) {
    /** A term/semester entered during onboarding. */
    data class TermAnswer(val name: String, val range: LocalDateRange)
}

/** Builds the first database from onboarding answers. Deterministic for the same answers, generator state, clock state and `now`. */
object OnboardingBuilder {
    /** The fallback when neither the answers nor the preset choose a time structure. */
    val fallbackTimeStructure: TimeStructureChoice = TimeStructureChoice.BellSchedule(BellScheduleTemplate.secondary)

    /**
     * Creates settings, one timetable, its bell schedule (if any), the optional term and the preset reminder rules. Timestamps are drawn in
     * this order: settings, timetable, bell schedule, term, rules; IDs: timetable, bell schedule + periods, term, rules.
     */
    fun makeInitialDatabase(answers: OnboardingAnswers, ids: IDGenerator, clock: TimestampClock, now: Instant): TabulaDatabase {
        val preset = ProfilePreset.of(answers.profile)
        val timetableID: EntityID<Timetable> = ids.next()
        val settings = makeSettings(answers, timetableID, clock, now)
        val timetableMeta = EntityMeta.created(at = clock.tick(now))

        val choice = answers.timeStructure ?: preset.timeStructure ?: fallbackTimeStructure
        val bellSchedule = (choice as? TimeStructureChoice.BellSchedule)?.let {
            BellSchedule(ids.next(), EntityMeta.created(at = clock.tick(now)), timetableID, answers.bellScheduleName, it.template.makePeriods(ids))
        }
        val timetable = Timetable(
            id = timetableID, meta = timetableMeta, name = answers.timetableName, emoji = answers.timetableEmoji,
            enabledDays = answers.enabledDays ?: preset.enabledDays, rotation = answers.rotation,
            rotationWeekStart = answers.weekStartOverride ?: answers.localeFirstWeekday,
            timeStructure = when (choice) {
                is TimeStructureChoice.BellSchedule -> TimeStructure.BellSchedule(defaultID = bellSchedule!!.id)
                is TimeStructureChoice.FreeForm -> TimeStructure.FreeForm(choice.defaultDurationMinutes)
            },
            fieldVisibility = FieldVisibility(answers.visibleFields ?: preset.visibleFields),
            defaultView = answers.defaultView ?: preset.defaultView,
        )
        val term = answers.term?.let { Term(ids.next(), EntityMeta.created(at = clock.tick(now)), timetableID, it.name, it.range) }
        val rules = preset.reminderRules.map { rule ->
            val enabled = answers.enabledReminderTargets?.contains(rule.target)
            rule.makeRule(ids.next(), EntityMeta.created(at = clock.tick(now)), enabled)
        }
        return TabulaDatabase(
            settings = settings, timetables = listOf(timetable), bellSchedules = listOfNotNull(bellSchedule),
            terms = listOfNotNull(term), reminderRules = rules,
        )
    }

    /**
     * `AppSettings.untouchedDefaults` with the answered fields, stamped at one tick. Only fields that differ from the default get a clock (the
     * same metadata `MutationStamper` writes), so an untouched answer never overwrites another device's edit.
     */
    internal fun makeSettings(
        answers: OnboardingAnswers, activeTimetableID: EntityID<Timetable>, clock: TimestampClock, now: Instant,
    ): AppSettings {
        val defaults = AppSettings.untouchedDefaults
        val settings = defaults.copy(
            profile = answers.profile, onboardingCompletedAt = now, activeTimetableID = activeTimetableID,
            weekStartOverride = answers.weekStartOverride, hourCycle = answers.hourCycle, timeZoneMode = answers.timeZoneMode,
            palettePackID = answers.palettePackID,
        )
        val before = defaults.toJSON().members
        val changed = settings.toJSON().members.filter { (key, value) -> before[key] != value }.keys
        val t = clock.tick(now)
        return settings.copy(meta = EntityMeta(defaults.meta.createdAt, t, fieldClocks = changed.associateWith { t }))
    }
}
