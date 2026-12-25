package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer

/** The repetition of a task as display lines ("Every 2 weeks on Mon, Wed", "Until Jan 31, 2027"). */
data class TaskRepeatSummary(val frequency: RepeatFrequency, val interval: Int, val weekdays: List<Weekday>, val until: LocalDate?) {
    /** The rule on ONE line: "Weekly on Tuesday", "Every 2 weeks on Monday and Wednesday", "Every day". */
    fun line(renderer: LocalizedTextRenderer): String {
        if (frequency != RepeatFrequency.weekly || weekdays.isEmpty()) return everyText(frequency, interval, renderer).orEmpty()
        val days = renderer.formatter.list(weekdays.map { renderer.formatter.weekdayName(it) })
        return if (interval == 1) renderer.format("tasks.repeat.summary.weeklyOn", days)
        else renderer.format("tasks.repeat.summary.everyWeeksOn", interval, days)
    }

    /** "Until Jan 31, 2027" (null without an end date). */
    fun untilText(renderer: LocalizedTextRenderer): String? =
        until?.let { renderer.format("tasks.repeat.until", renderer.formatter.date(it)) }

    companion object {
        /** Null when the task does not repeat or the frequency is from a newer app version. */
        fun of(rule: RepeatRule?): TaskRepeatSummary? = rule?.takeIf { it.frequency.isKnown }?.let {
            TaskRepeatSummary(
                it.frequency, maxOf(1, it.interval), if (it.frequency == RepeatFrequency.weekly) it.weekdays.sorted() else emptyList(), it.until,
            )
        }

        /** "Every day" / "Every 3 weeks" (null for a frequency from a newer app version). */
        fun everyText(frequency: RepeatFrequency, interval: Int, renderer: LocalizedTextRenderer): String? {
            if (!frequency.isKnown) return null
            val key = TaskL10nKeys.repeatEvery(frequency, interval)
            return if (interval == 1) renderer.string(key) else renderer.format(key, interval)
        }
    }
}

/** What the read-only task detail shows. Fields that are empty are absent (null / empty), never placeholders. */
data class TaskDetailModel(
    val row: TaskRowModel,
    /** Catalog key of the kind's name (null for a kind from a newer app version: show [kindRawValue]). */
    val kindKey: String?,
    val kindRawValue: String,
    val notes: String?,
    val subtasks: List<Subtask>,
    val repeatSummary: TaskRepeatSummary?,
    val linkedLessonDate: LocalDate?,
) {
    val isCompleted: Boolean get() = row.isCompleted

    companion object {
        fun of(task: TaskItem, subjects: Map<EntityID<Subject>, Subject>, now: LocalDateTime) = TaskDetailModel(
            TaskRowModel.of(task, subjects, now), TaskL10nKeys.kind(task.kind), task.kind.rawValue, EditorText.trimmedOrNil(task.notes),
            TaskEdits.liveSubtasks(task), TaskRepeatSummary.of(task.repeatRule), task.linkedLesson?.date,
        )
    }
}
