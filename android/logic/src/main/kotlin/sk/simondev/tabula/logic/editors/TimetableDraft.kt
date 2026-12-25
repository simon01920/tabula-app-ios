package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.BellScheduleTemplate
import sk.simondev.tabula.core.support.IDGenerator
import sk.simondev.tabula.core.support.next
import sk.simondev.tabula.core.support.trimBlank
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * Edit state of the timetable settings editor. Guards derived from the data model's validation (errors reject the whole change):
 * - lessons use weekday keys without a day cycle and cycle-day keys with one, so the rotation cannot switch between "day cycle" and "none/week
 *   cycle" while the timetable has lessons;
 * - a cycle cannot become shorter than the highest cycle day / week its lessons use.
 */
data class TimetableDraft(
    val name: String,
    val emoji: String,
    val enabledDays: Set<Weekday>,
    val rotationKind: RotationKind,
    val rotationWeekStart: Weekday,
    // Week cycle
    val weekLength: Int,
    val anchorKind: AnchorKind,
    val parityOffset: Int,
    val referenceDate: LocalDate,
    val referenceWeek: Int,
    val weekLabels: List<String>,
    // Day cycle
    val dayLength: Int,
    val dayAnchorDate: LocalDate,
    val dayAnchorIndex: Int,
    val daySchoolDays: Set<Weekday>,
    val daySkipsBreaks: Boolean,
    val dayLabels: List<String>,
    // Time structure
    val timeKind: TimeKind,
    val freeMinutes: Int,
    // Presentation
    val visibleFields: Set<LessonField>,
    val defaultView: TimetableViewKind,
    val density: Density,
    /** Null = the app-wide palette pack. */
    val palettePackID: PalettePackID?,
    internal val base: Timetable,
) {
    enum class RotationKind { none, dayCycle, weekCycle }

    /** How a week cycle is anchored. */
    enum class AnchorKind { strictParity, continuousParity, referenceWeek }

    enum class TimeKind { bellSchedule, freeForm }

    /** A problem that blocks saving. */
    enum class Issue {
        noName, noDays, noSchoolDays;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "editor.timetable.issue.$name"
    }

    val timetableID: EntityID<Timetable> get() = base.id

    /** Problems that block saving. */
    val issues: List<Issue>
        get() = listOfNotNull(
            if (EditorText.trimmedOrNil(name) == null) Issue.noName else null,
            if (enabledDays.isEmpty()) Issue.noDays else null,
            if (rotationKind == RotationKind.dayCycle && daySchoolDays.isEmpty()) Issue.noSchoolDays else null,
        )

    val canSave: Boolean get() = issues.isEmpty()

    /** The rotation scheme to store (labels are dropped when all are blank). */
    val rotation: RotationScheme
        get() {
            fun cleaned(labels: List<String>, length: Int): List<String>? =
                List(length) { labels.getOrNull(it)?.trimBlank().orEmpty() }.takeIf { padded -> padded.any { it.isNotEmpty() } }
            return when (rotationKind) {
                RotationKind.none -> RotationScheme.None
                RotationKind.weekCycle -> {
                    val anchor = when (anchorKind) {
                        AnchorKind.strictParity -> WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, parityOffset)
                        AnchorKind.continuousParity -> WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.continuous, parityOffset)
                        AnchorKind.referenceWeek -> WeekCycleAnchor.ReferenceWeek(referenceDate, minOf(maxOf(1, referenceWeek), weekLength))
                    }
                    RotationScheme.WeekCycle(WeekCycle(weekLength, anchor, cleaned(weekLabels, weekLength)))
                }
                RotationKind.dayCycle -> RotationScheme.DayCycle(
                    DayCycle(
                        dayLength, dayAnchorDate, minOf(maxOf(1, dayAnchorIndex), dayLength), daySchoolDays, daySkipsBreaks,
                        cleaned(dayLabels, dayLength),
                    ),
                )
            }
        }

    /**
     * The timetable to store. [timeStructure] comes from [resolveTimeStructure]. [onto] is the timetable as stored NOW: nested sheets (bell
     * schedule, terms) save while this editor is open, so everything this editor does not edit comes from there.
     */
    fun makeTimetable(timeStructure: TimeStructure, onto: Timetable? = null): Timetable? = EditorText.trimmedOrNil(name)?.let {
        (onto ?: base).copy(
            name = it, emoji = EditorText.firstCharacter(emoji), enabledDays = enabledDays, rotation = rotation,
            rotationWeekStart = rotationWeekStart, timeStructure = timeStructure, fieldVisibility = FieldVisibility(visibleFields),
            defaultView = defaultView, density = density, palettePackID = palettePackID,
        )
    }

    /** A time structure and the mutations that must run before the timetable is stored. */
    data class ResolvedStructure(val structure: TimeStructure, val extra: List<DatabaseMutation> = emptyList())

    /**
     * The time structure for the chosen kind: kept as stored in [current] (the timetable as stored now) when the kind did not change, a new
     * default schedule when switching to bell schedules without an existing one.
     */
    fun resolveTimeStructure(
        existingSchedules: List<BellSchedule>, scheduleName: String, ids: IDGenerator, current: Timetable? = null,
    ): ResolvedStructure {
        val stored = (current ?: base).timeStructure
        if (timeKind == TimeKind.freeForm) {
            val isUntouched = stored is TimeStructure.FreeForm &&
                (base.timeStructure as? TimeStructure.FreeForm)?.defaultDurationMinutes == freeMinutes
            return ResolvedStructure(if (isUntouched) stored else TimeStructure.FreeForm(freeMinutes.coerceIn(1, LocalTime.minutesPerDay - 1)))
        }
        if (stored is TimeStructure.BellSchedule) return ResolvedStructure(stored)
        existingSchedules.firstOrNull { !it.isDeleted && it.timetableID == timetableID }
            ?.let { return ResolvedStructure(TimeStructure.BellSchedule(it.id)) }
        val periods = BellScheduleTemplate.secondary.makePeriods(ids)
        val schedule = BellSchedule(ids.next(), EditorEntities.placeholderMeta, timetableID, scheduleName, periods)
        return ResolvedStructure(TimeStructure.BellSchedule(schedule.id), listOf(DatabaseMutation.upsert(schedule)))
    }

    companion object {
        /** Edits [timetable]. [today] seeds anchor dates of rotations that have none yet. */
        fun of(timetable: Timetable, today: LocalDate): TimetableDraft {
            val week = (timetable.rotation as? RotationScheme.WeekCycle)?.cycle
            val day = (timetable.rotation as? RotationScheme.DayCycle)?.cycle
            val parity = week?.anchor as? WeekCycleAnchor.IsoWeekParity
            val reference = week?.anchor as? WeekCycleAnchor.ReferenceWeek
            val freeForm = timetable.timeStructure as? TimeStructure.FreeForm
            return TimetableDraft(
                name = timetable.name, emoji = timetable.emoji.orEmpty(), enabledDays = timetable.enabledDays,
                rotationKind = if (week != null) RotationKind.weekCycle else if (day != null) RotationKind.dayCycle else RotationKind.none,
                rotationWeekStart = timetable.rotationWeekStart,
                weekLength = week?.length ?: 2,
                anchorKind = when {
                    reference != null -> AnchorKind.referenceWeek
                    parity?.policy?.effective == ISOWeekParityPolicy.continuous -> AnchorKind.continuousParity
                    else -> AnchorKind.strictParity
                },
                parityOffset = parity?.offset ?: 0, referenceDate = reference?.date ?: today, referenceWeek = reference?.cycleWeek ?: 1,
                weekLabels = week?.labels.orEmpty(),
                dayLength = day?.length ?: 2, dayAnchorDate = day?.anchorDate ?: today, dayAnchorIndex = day?.anchorIndex ?: 1,
                daySchoolDays = day?.schoolDays ?: Weekday.workweek, daySkipsBreaks = day?.skipsBreaks ?: true, dayLabels = day?.labels.orEmpty(),
                timeKind = if (freeForm != null) TimeKind.freeForm else TimeKind.bellSchedule, freeMinutes = freeForm?.defaultDurationMinutes ?: 45,
                visibleFields = timetable.fieldVisibility.visibleFields, defaultView = timetable.defaultView, density = timetable.density,
                palettePackID = timetable.palettePackID, base = timetable,
            )
        }

        /** Can the rotation switch between a day cycle and weekdays? (Not while lessons exist.) */
        fun canChangeRotationFamily(lessonCount: Int): Boolean = lessonCount == 0

        /** True when the rotation kinds are in different families (day-cycle keys vs weekday keys). */
        fun isFamilyChange(from: RotationKind, to: RotationKind): Boolean = (from == RotationKind.dayCycle) != (to == RotationKind.dayCycle)

        /** The shortest length of a day cycle that still holds every cycle day used by [lessons]. */
        fun minimumDayCycleLength(lessons: List<Lesson>, timetableID: EntityID<Timetable>): Int =
            (live(lessons, timetableID).maxOfOrNull { (it.occurrence.day as? DayKey.CycleDay)?.index ?: 0 } ?: 0).coerceIn(DayCycle.validLengths)

        /** The shortest length of a week cycle that still holds every week used by [lessons]. */
        fun minimumWeekCycleLength(lessons: List<Lesson>, timetableID: EntityID<Timetable>): Int =
            (live(lessons, timetableID).maxOfOrNull { it.occurrence.cycleWeeks?.maxOrNull() ?: 0 } ?: 0).coerceIn(WeekCycle.validLengths)

        /** Lessons that sit in bell-schedule periods: with a free-form time structure they have no period to resolve against. */
        fun periodLessonCount(lessons: List<Lesson>, timetableID: EntityID<Timetable>): Int =
            live(lessons, timetableID).count { it.slot is LessonSlot.Period }

        private fun live(lessons: List<Lesson>, timetableID: EntityID<Timetable>) = lessons.filter { !it.isDeleted && it.timetableID == timetableID }
    }
}
