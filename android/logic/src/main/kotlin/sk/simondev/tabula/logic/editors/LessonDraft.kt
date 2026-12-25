package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ConflictDetector
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.support.sortedByScalars

/** A lesson's time slot as the form edits it: period(s) of the bell schedule or explicit start/end times. */
data class SlotDraft(val mode: Mode, val periodID: EntityID<Period>?, val span: Int, val start: LocalTime, val end: LocalTime) {
    enum class Mode { period, time }

    /** A problem that blocks saving. */
    enum class Issue {
        noPeriod, endBeforeStart;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "editor.slot.issue.$name"
    }

    /** The largest span that still fits behind [periodID] in [schedule] (at least 1). */
    fun maxSpan(schedule: BellSchedule?): Int {
        val periods = lessonPeriods(schedule)
        val index = periods.indexOfFirst { it.id == periodID }
        return if (index < 0) 1 else periods.size - index
    }

    /** The stored slot, or null while a period is still missing. */
    val slot: LessonSlot?
        get() = when (mode) {
            Mode.period -> periodID?.let { LessonSlot.Period(it, maxOf(1, span)) }
            Mode.time -> LessonSlot.Time(start, end)
        }

    /** Problems that block saving. */
    val issues: List<Issue>
        get() = when {
            mode == Mode.period && periodID == null -> listOf(Issue.noPeriod)
            mode == Mode.time && end <= start -> listOf(Issue.endBeforeStart)
            else -> emptyList()
        }

    /** Switches the entry mode, carrying the current times over. */
    fun withMode(newMode: Mode, schedule: BellSchedule?): SlotDraft {
        if (newMode == mode) return this
        val periods = lessonPeriods(schedule)
        if (newMode == Mode.period) return copy(mode = newMode, periodID = (periods.firstOrNull { it.start == start } ?: periods.firstOrNull())?.id, span = 1)
        val index = periods.indexOfFirst { it.id == periodID }
        if (index < 0) return copy(mode = newMode)
        val last = periods[minOf(periods.size - 1L, index + maxOf(1L, span.toLong()) - 1).toInt()]
        return copy(mode = newMode, start = periods[index].start, end = last.end)
    }

    companion object {
        /** Default times when nothing else is known. */
        val defaultStart: LocalTime = LocalTime.of(8, 0)!!
        val defaultEnd: LocalTime = LocalTime.of(8, 45)!!

        /** Edits an existing slot. */
        fun of(slot: LessonSlot): SlotDraft = when (slot) {
            is LessonSlot.Period -> SlotDraft(Mode.period, slot.periodID, maxOf(1, slot.span), defaultStart, defaultEnd)
            is LessonSlot.Time -> SlotDraft(Mode.time, null, 1, slot.start, slot.end)
        }

        /** A fresh slot: the first lesson period of [schedule], or default times in a free-form timetable. */
        fun default(timetable: Timetable, schedule: BellSchedule?): SlotDraft {
            val first = if (timetable.timeStructure is TimeStructure.BellSchedule) lessonPeriods(schedule).firstOrNull() else null
            return SlotDraft(if (first == null) Mode.time else Mode.period, first?.id, 1, defaultStart, defaultEnd)
        }

        /** Lesson periods of [of] in time order. */
        fun lessonPeriods(of: BellSchedule?): List<Period> = of?.lessonPeriods.orEmpty().sortedWith(compareBy({ it.start }, { it.end }))
    }
}

/** Where a "new lesson" starts (the timetable grid tells the editor which empty cell was tapped). */
data class NewLessonContext(
    val day: DayKey? = null, val slot: LessonSlot? = null, val subjectID: EntityID<Subject>? = null, val cycleWeek: Int? = null,
)

/** How long a lesson applies. */
enum class ValidityMode {
    always, terms, range,
    /** Written by a newer app version: shown read-only and preserved. */
    unknown,
}

/** The lesson editor's state. Change it with `copy`; choose a subject with [selecting]. */
data class LessonDraft(
    val isNew: Boolean,
    val subjectID: EntityID<Subject>?,
    val day: DayKey,
    /** Selected cycle weeks; empty (or all weeks) = every week. Only used with a week rotation. */
    val cycleWeeks: Set<Int>,
    val slot: SlotDraft,
    val validityMode: ValidityMode,
    val termIDs: Set<EntityID<Term>>,
    val rangeStart: LocalDate,
    val rangeEnd: LocalDate,
    val room: String,
    val building: String,
    val teacher: String,
    val lessonType: LessonType?,
    val notes: String,
    val bringList: List<String>,
    /** The stored lesson (or a skeleton): an unknown validity is taken from here. */
    internal val base: Lesson,
) {
    /** A problem that blocks saving. */
    enum class Issue {
        noSubject, noTerms, emptyRange, noCycleWeeks;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "editor.lesson.issue.$name"
    }

    val lessonID: EntityID<Lesson> get() = base.id
    val timetableID: EntityID<Timetable> get() = base.timetableID

    /** Fills room/building/teacher from [subject] where they are still empty (never overwrites what was typed). */
    fun applyingSubjectDefaults(subject: Subject): LessonDraft {
        fun filled(text: String, default: String?) = if (EditorText.trimmedOrNil(text) == null) default.orEmpty() else text
        return copy(
            room = filled(room, subject.defaultRoom), building = filled(building, subject.defaultBuilding),
            teacher = filled(teacher, subject.defaultTeacher),
        )
    }

    /** Selects [subject] as the subject picker does: a new lesson also takes its defaults. */
    fun selecting(subject: Subject): LessonDraft =
        copy(subjectID = subject.id).let { if (isNew) it.applyingSubjectDefaults(subject) else it }

    /** True when "More details" should start expanded (some optional field holds a value). */
    val hasOptionalDetails: Boolean
        get() = EditorFieldPolicy.moreDetailsStartsExpanded(listOf(room, building, teacher, notes), lessonType, bringList)

    /** Problems that block saving. */
    val issues: List<Issue>
        get() = listOfNotNull(
            if (subjectID == null) Issue.noSubject else null,
            if (validityMode == ValidityMode.terms && termIDs.isEmpty()) Issue.noTerms else null,
            if (validityMode == ValidityMode.range && rangeEnd < rangeStart) Issue.emptyRange else null,
        )

    /** Problems of the time slot. */
    val slotIssues: List<SlotDraft.Issue> get() = slot.issues

    val canSave: Boolean get() = issues.isEmpty() && slotIssues.isEmpty()

    /** The lesson to store, or null while required input is missing. Every optional field is written, whatever the display setting. */
    fun makeLesson(timetable: Timetable): Lesson? {
        val storedSlot = slot.slot
        if (!canSave || subjectID == null || storedSlot == null) return null
        // Without a week cycle the stored A/B restriction is kept (the resolver ignores it until A/B returns).
        val weeks = when (val rotation = timetable.rotation) {
            is RotationScheme.WeekCycle -> CycleWeekSelection.normalized(cycleWeeks, rotation.cycle.length).ifEmpty { null }
            else -> base.occurrence.cycleWeeks
        }
        return base.copy(
            subjectID = subjectID, occurrence = LessonOccurrenceRule(day, weeks), slot = storedSlot,
            validity = when (validityMode) {
                ValidityMode.always -> LessonValidity.Always
                ValidityMode.terms -> LessonValidity.Terms(termIDs)
                ValidityMode.range -> LessonValidity.Range(LocalDateRange(rangeStart, rangeEnd))
                ValidityMode.unknown -> base.validity
            },
            room = EditorText.trimmedOrNil(room), building = EditorText.trimmedOrNil(building), teacher = EditorText.trimmedOrNil(teacher),
            lessonType = lessonType, notes = EditorText.trimmedOrNil(notes), bringList = EditorText.cleanedList(bringList),
        )
    }

    companion object {
        /** Edits [lesson]. [today] seeds the validity range of lessons that have none (today until 30 days later). */
        fun of(lesson: Lesson, today: LocalDate): LessonDraft = of(lesson, today, isNew = false)

        private fun of(lesson: Lesson, today: LocalDate, isNew: Boolean): LessonDraft {
            val validity = lesson.validity
            val range = (validity as? LessonValidity.Range)?.range ?: LocalDateRange(today, today.adding(days = 30))
            return LessonDraft(
                isNew, lesson.subjectID, lesson.occurrence.day, lesson.occurrence.cycleWeeks.orEmpty(), SlotDraft.of(lesson.slot),
                when (validity) {
                    LessonValidity.Always -> ValidityMode.always
                    is LessonValidity.Terms -> ValidityMode.terms
                    is LessonValidity.Range -> ValidityMode.range
                    is LessonValidity.Unknown -> ValidityMode.unknown
                },
                (validity as? LessonValidity.Terms)?.termIDs.orEmpty(), range.start, range.end, lesson.room.orEmpty(), lesson.building.orEmpty(),
                lesson.teacher.orEmpty(), lesson.lessonType, lesson.notes.orEmpty(), lesson.bringList, base = lesson,
            )
        }

        /** A new lesson in [timetable]. The defaults of [subject] are applied. */
        fun new(
            id: EntityID<Lesson>, timetable: Timetable, context: NewLessonContext, schedule: BellSchedule?, subject: Subject?,
            firstWeekday: Weekday, today: LocalDate,
        ): LessonDraft {
            val day = context.day ?: DayChoices.keys(timetable, firstWeekday).firstOrNull() ?: DayKey.Weekday(Weekday.monday)
            val subjectID = context.subjectID ?: subject?.id
            val skeleton = Lesson(
                // The subject is a placeholder until one is chosen; `makeLesson` replaces it.
                id, EditorEntities.placeholderMeta, timetable.id, subjectID ?: EntityID(id.uuid),
                LessonOccurrenceRule(day, context.cycleWeek?.let(::setOf)), LessonSlot.Time(SlotDraft.defaultStart, SlotDraft.defaultEnd),
            )
            val draft = of(skeleton, today, isNew = true).copy(
                subjectID = subjectID, slot = context.slot?.let(SlotDraft::of) ?: SlotDraft.default(timetable, schedule),
                base = skeleton.copy(occurrence = LessonOccurrenceRule(day)),
            )
            return if (subject == null) draft else draft.applyingSubjectDefaults(subject)
        }
    }
}

/** An overlap the lesson being edited would cause. */
data class LessonConflictInfo(
    val dayKey: DayKey,
    val cycleWeek: Int?,
    /** Subject names of the other lessons it overlaps with (sorted, may repeat). */
    val otherSubjectNames: List<String>,
)

/** Live conflict detection for the lesson editor ("warn, never block"). */
object LessonConflicts {
    /** The overlaps involving [lesson] if it were stored into [database] (replacing the stored lesson with the same ID, if any). */
    fun conflicts(lesson: Lesson, database: TabulaDatabase, context: CalendarContext): List<LessonConflictInfo> {
        val candidate = database.copy(lessons = database.lessons.filter { it.id != lesson.id } + lesson)
        val resolver = ScheduleResolver.of(candidate, lesson.timetableID, context) ?: return emptyList()
        return ConflictDetector.templateConflicts(resolver).filter { lesson.id in it.lessonIDs }.map { conflict ->
            val names = (conflict.lessonIDs - lesson.id).mapNotNull { id ->
                candidate.lessons.firstOrNull { it.id == id }?.let { other -> candidate.subjects.firstOrNull { it.id == other.subjectID }?.name }
            }
            LessonConflictInfo(conflict.dayKey, conflict.cycleWeek, names.sortedByScalars())
        }
    }
}
