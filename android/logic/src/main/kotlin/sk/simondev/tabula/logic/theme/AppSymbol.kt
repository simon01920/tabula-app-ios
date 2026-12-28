package sk.simondev.tabula.logic.theme

import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.model.ResolvedLesson

/**
 * One symbol per concept, used app-wide: a concept has exactly one symbol, and a symbol has exactly one meaning. [rawValue] is the iOS
 * symbol name, which `:design` maps to our own drawing. Subject symbols chosen by the user are user data and stay strings.
 */
enum class AppSymbol(val rawValue: String) {
    room("mappin.and.ellipse"),
    building("building.2"),
    teacher("person"),
    lessonType("tag"),
    notes("note.text"),
    bringList("backpack"),
    time("clock"),
    timeChanged("clock.badge.exclamationmark"),
    roomChanged("arrow.right.square"),
    substitute("person.2.badge.gearshape"),
    subjectChanged("arrow.left.arrow.right"),
    changed("asterisk.circle"),
    cancelled("xmark.circle.fill"),
    extraLesson("plus.circle.fill"),
    cancelledDay("calendar.badge.minus"),
    followsAnotherDay("arrow.turn.up.right"),
    dayHasChanges("exclamationmark.circle"),
    task("checklist"),
    exam("graduationcap.fill"),
    study("book"),
    grade("chart.bar"),
    overdue("exclamationmark.triangle.fill"),
    date("calendar"),
    repeats("repeat"),
    attachment("paperclip"),
    subtasks("list.bullet.indent"),
    topics("list.bullet"),
    priorityHigh("exclamationmark.2"),
    priorityUrgent("exclamationmark.3"),
    completed("checkmark.circle.fill"),
    notCompleted("circle"),
    countdown("hourglass"),
    holiday("beach.umbrella"),
    absent("person.fill.xmark"),
    absenceLimitReached("gauge.with.dots.needle.100percent"),
    absenceLimitExceeded("exclamationmark.octagon"),
    reminder("bell"),
    /** Reminders wait ("Quiet During Lessons"). */
    quiet("moon"),
    alarm("alarm"),
    today("sun.max"),
    settings("gearshape"),
    proLocked("lock.fill"),
    add("plus"),
    edit("pencil"),
    delete("trash"),
    warning("exclamationmark.triangle"),
    error("xmark.octagon.fill"),
    info("info.circle"),
    ;

    companion object {
        /** The symbol of a lesson's change status; null for a regular lesson. */
        fun status(status: ResolvedLesson.Status, reasons: List<ModificationReason>): AppSymbol? = when (status) {
            ResolvedLesson.Status.scheduled -> null
            ResolvedLesson.Status.cancelled -> cancelled
            ResolvedLesson.Status.added -> extraLesson
            ResolvedLesson.Status.modified -> change(reasons)
        }

        /** The symbol for a set of change reasons (one reason → its own symbol; none or several → [changed]). */
        fun change(reasons: List<ModificationReason>): AppSymbol = when (reasons.singleOrNull()) {
            ModificationReason.timeChanged -> timeChanged
            ModificationReason.roomChanged, ModificationReason.buildingChanged -> roomChanged
            ModificationReason.teacherChanged -> substitute
            ModificationReason.subjectChanged -> subjectChanged
            else -> changed
        }
    }

    /** Tab icons, mapped onto concepts so a tab and the badges of its content always match. */
    object Tab {
        val today = AppSymbol.today
        val timetable = AppSymbol.date
        val tasks = AppSymbol.task
        val exams = AppSymbol.exam
        val settings = AppSymbol.settings
    }
}
