package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.theme.AppSymbol

/**
 * The state of "Change for this day": builds one [ScheduleOverride] of a chosen kind for one date. "Change a lesson" covers substitute
 * (subject, teacher), room and building changes, a note and a move to another time on the same date. Several overrides on one date apply in a
 * fixed order, so the editor can be used repeatedly for the same day. Change plain fields with `copy`; the lesson with [withLesson] and the
 * move with [withMoves].
 */
data class DayChangeDraft(
    val overrideID: EntityID<ScheduleOverride>,
    val timetableID: EntityID<Timetable>,
    val date: LocalDate,
    val kind: Kind,
    /** The lesson cancelled or changed. */
    val lessonID: EntityID<Lesson>?,
    val substituteSubjectID: EntityID<Subject>? = null,
    val room: String = "",
    val building: String = "",
    val teacher: String = "",
    /** Note for this occurrence ("change a lesson"). */
    val lessonNote: String = "",
    /** True when "change a lesson" also moves the lesson to [movedSlot] on the same date. */
    val moves: Boolean = false,
    val movedSlot: SlotDraft,
    /** Note of "no school". */
    val note: String = "",
    val bellScheduleID: EntityID<BellSchedule>? = null,
    val followDay: DayKey? = null,
    val followCycleWeek: Int? = null,
    val extraSubjectID: EntityID<Subject>? = null,
    val extraSlot: SlotDraft,
    val extraRoom: String = "",
    val extraBuilding: String = "",
    val extraTeacher: String = "",
    val extraNotes: String = "",
) {
    /** What to change. [symbol]: the same symbols as the lesson badges. */
    enum class Kind(val symbol: AppSymbol) {
        cancelLesson(AppSymbol.cancelled), changeLesson(AppSymbol.changed), cancelDay(AppSymbol.cancelledDay), shortDay(AppSymbol.timeChanged),
        followDay(AppSymbol.followsAnotherDay), extraLesson(AppSymbol.extraLesson);

        /** Catalog key of the kind's name. */
        val l10nKey: String get() = "editor.dayChange.kind.$name"
        val symbolName: String get() = symbol.rawValue
    }

    /** A problem that blocks saving. A missing choice is a hint; a timetable without a bell schedule for a short day is an error. */
    enum class Issue(val severity: ValidationSeverity) {
        noLesson(ValidationSeverity.hint), nothingChanged(ValidationSeverity.hint), noBellSchedule(ValidationSeverity.error),
        noFollowDay(ValidationSeverity.hint), noSubject(ValidationSeverity.hint);

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "editor.dayChange.issue.$name"
    }

    /** Turns the move on or off; turning it on starts from the lesson's regular slot. */
    fun withMoves(on: Boolean, lessonSlot: LessonSlot?): DayChangeDraft =
        copy(moves = on, movedSlot = if (on && !moves && lessonSlot != null) SlotDraft.of(lessonSlot) else movedSlot)

    /** Another lesson was chosen: a move started for the previous lesson no longer applies. */
    fun withLesson(id: EntityID<Lesson>?): DayChangeDraft = if (id == lessonID) this else copy(lessonID = id, moves = false)

    /** Problems that block saving. */
    val issues: List<Issue>
        get() = listOfNotNull(
            when (kind) {
                Kind.cancelLesson -> if (lessonID == null) Issue.noLesson else null
                Kind.changeLesson -> if (lessonID == null) Issue.noLesson else if (patch.isEmpty) Issue.nothingChanged else null
                Kind.cancelDay -> null
                Kind.shortDay -> if (bellScheduleID == null) Issue.noBellSchedule else null
                Kind.followDay -> if (followDay == null) Issue.noFollowDay else null
                Kind.extraLesson -> if (extraSubjectID == null) Issue.noSubject else null
            },
        )

    /** The lesson patch of "change lesson": only non-blank values (an empty field keeps the regular value). */
    val patch: LessonPatch
        get() = LessonPatch(
            subjectID = substituteSubjectID, slot = if (moves) movedSlot.slot else null, room = EditorText.trimmedOrNil(room),
            building = EditorText.trimmedOrNil(building), teacher = EditorText.trimmedOrNil(teacher), notes = EditorText.trimmedOrNil(lessonNote),
        )

    /** Problems of the time slot that block saving (the extra lesson's slot, or the moved slot). */
    val slotIssues: List<SlotDraft.Issue>
        get() = when {
            kind == Kind.extraLesson -> extraSlot.issues
            kind == Kind.changeLesson && moves -> movedSlot.issues
            else -> emptyList()
        }

    val canSave: Boolean get() = issues.isEmpty() && slotIssues.isEmpty()

    /** The override to store, or null while input is missing. */
    fun makeOverride(): ScheduleOverride? {
        if (!canSave) return null
        val change = when (kind) {
            Kind.cancelLesson -> OverrideChange.CancelLesson(lessonID!!)
            Kind.changeLesson -> OverrideChange.ModifyLesson(lessonID!!, patch)
            Kind.cancelDay -> OverrideChange.CancelDay(EditorText.trimmedOrNil(note))
            Kind.shortDay -> OverrideChange.UseBellSchedule(bellScheduleID!!)
            Kind.followDay -> OverrideChange.FollowDay(followDay!!, followCycleWeek)
            Kind.extraLesson -> OverrideChange.AddLesson(
                OneOffLesson(
                    extraSubjectID!!, extraSlot.slot!!, EditorText.trimmedOrNil(extraRoom), EditorText.trimmedOrNil(extraBuilding),
                    EditorText.trimmedOrNil(extraTeacher), notes = EditorText.trimmedOrNil(extraNotes),
                ),
            )
        }
        return ScheduleOverride(overrideID, EditorEntities.placeholderMeta, timetableID, date, change)
    }

    companion object {
        /** Kinds that need the day to have at least one lesson to pick from. */
        val kindsNeedingLesson = setOf(Kind.cancelLesson, Kind.changeLesson)

        /**
         * A fresh draft for [date]; [lessonID] pre-selects a lesson (the user tapped one). [kind] defaults to "change lesson" when a lesson is
         * selected, else "cancel day".
         */
        fun new(
            id: EntityID<ScheduleOverride>, timetable: Timetable, date: LocalDate, lessonID: EntityID<Lesson>?, kind: Kind? = null,
            schedule: BellSchedule?,
        ): DayChangeDraft {
            val slot = SlotDraft.default(timetable, schedule)
            val initial = kind ?: if (lessonID == null) Kind.cancelDay else Kind.changeLesson
            return DayChangeDraft(id, timetable.id, date, initial, lessonID, movedSlot = slot, extraSlot = slot)
        }

        /**
         * The lesson to preselect among [available] (the date's lessons that can be cancelled or changed): the tapped one when it is available;
         * none when it is not (already cancelled that day: changing it would silently undo the cancellation); without a tapped lesson, the first.
         */
        fun preselectedLesson(tapped: EntityID<Lesson>?, available: List<EntityID<Lesson>>): EntityID<Lesson>? =
            if (tapped == null) available.firstOrNull() else tapped.takeIf { it in available }

        /** "Shortened lessons" is offered only for a timetable on bell schedules: only that has one to swap. */
        fun offersShortDay(timetable: Timetable): Boolean = timetable.timeStructure is TimeStructure.BellSchedule
    }
}
