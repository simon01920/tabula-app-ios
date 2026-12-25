package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.CatalogArgument
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer

// What the read-only task detail shows. Fields that are empty are absent (null / empty), never placeholders.

/** The repetition of a task as display lines ("Every 2 weeks", "On Mon, Wed", "Until Jan 31, 2027"). */
data class TaskRepeatSummary(val frequency: RepeatFrequency, val interval: Int, val weekdays: List<Weekday>, val until: LocalDate?) {
    /**
     * The rule on ONE line: "Weekly on Tuesday", "Every 2 weeks on Monday and Wednesday", "Every day". Each variant is one complete
     * catalog phrase; the weekday list comes from the formatter (no concatenated fragments).
     */
    fun line(renderer: LocalizedTextRenderer): String {
        if (frequency != RepeatFrequency.weekly || weekdays.isEmpty()) return everyText(frequency, interval, renderer).orEmpty()
        val days = CatalogArgument.Text(renderer.formatter.list(weekdays.map { renderer.formatter.weekdayName(it) }))
        if (interval == 1) return renderer.format("tasks.repeat.summary.weeklyOn", listOf(days))
        return renderer.format("tasks.repeat.summary.everyWeeksOn", listOf(CatalogArgument.Integer(interval.toLong()), days))
    }

    /** "Until Jan 31, 2027" (null without an end date). */
    fun untilText(renderer: LocalizedTextRenderer): String? =
        until?.let { renderer.format("tasks.repeat.until", listOf(CatalogArgument.Text(renderer.formatter.date(it)))) }

    companion object {
        /** Null when the task does not repeat or the frequency is from a newer app version. */
        fun of(rule: RepeatRule?): TaskRepeatSummary? {
            if (rule == null || !rule.frequency.isKnown) return null
            val weekdays = if (rule.frequency == RepeatFrequency.weekly) rule.weekdays.sorted() else emptyList()
            return TaskRepeatSummary(rule.frequency, maxOf(1, rule.interval), weekdays, rule.until)
        }

        /** "Every day" / "Every 3 weeks" (null for a frequency from a newer app version). */
        fun everyText(frequency: RepeatFrequency, interval: Int, renderer: LocalizedTextRenderer): String? {
            if (!frequency.isKnown) return null
            val arguments = if (interval == 1) emptyList() else listOf(CatalogArgument.Integer(interval.toLong()))
            return renderer.format(TaskL10nKeys.repeatEvery(frequency, interval), arguments)
        }
    }
}

/** The detail view's data. */
data class TaskDetailModel(
    val row: TaskRowModel,
    /** Catalog key of the kind's name (null for a kind from a newer app version: show [kindRawValue]). */
    val kindKey: String?,
    val kindRawValue: String,
    val notes: String?,
    val subtasks: List<Subtask>,
    val repeatSummary: TaskRepeatSummary?,
    val linkedLessonDate: LocalDate?,
    val isCompleted: Boolean,
) {
    constructor(task: TaskItem, subjects: Map<EntityID<Subject>, Subject>, now: LocalDateTime) : this(
        row = TaskRowModel(task, subjects, now), kindKey = TaskL10nKeys.kind(task.kind), kindRawValue = task.kind.rawValue,
        notes = EditorText.trimmedOrNull(task.notes), subtasks = TaskEdits.liveSubtasks(task),
        repeatSummary = TaskRepeatSummary.of(task.repeatRule), linkedLessonDate = task.linkedLesson?.date, isCompleted = task.isCompleted,
    )
}
