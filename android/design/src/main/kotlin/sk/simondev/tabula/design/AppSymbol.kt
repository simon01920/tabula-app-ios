package sk.simondev.tabula.design

/**
 * One symbol per concept, used app-wide (AppSymbol.swift). [rawValue] is the iOS SF Symbol name; [iconTable] maps it to
 * our own drawing. Subject symbols chosen by the user are user data and stay strings.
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

    /** Tab icons, mapped onto concepts so a tab and the badges of its content always match. */
    object Tab {
        val today = AppSymbol.today
        val timetable = AppSymbol.date
        val tasks = AppSymbol.task
        val exams = AppSymbol.exam
        val settings = AppSymbol.settings
    }

    companion object {
        /** Whether we have a drawing for an SF Symbol name (a synced subject may carry any name). */
        fun exists(name: String): Boolean = name in iconTable
    }
}
