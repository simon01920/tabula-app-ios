package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.model.RepeatFrequency
import sk.simondev.tabula.core.model.TaskKind
import sk.simondev.tabula.core.model.TaskPriority

/** Catalog keys of the Tasks feature that are built from enum values. [allKeys] is part of `DynamicL10nKeys.allKeys`. */
object TaskL10nKeys {
    /** Name of a known task kind. Unknown (newer-version) kinds have no key: show the raw value. */
    fun kind(kind: TaskKind): String? = if (kind.isKnown) "tasks.kind.${kind.rawValue}" else null

    fun priority(priority: TaskPriority): String = "tasks.priority.$priority"

    /** "high priority" / "urgent priority" for TalkBack (only High and Urgent are announced). */
    fun priorityAccessibility(priority: TaskPriority): String = "a11y.task.priority.$priority"

    fun dueMode(mode: TaskDraft.DueMode): String = "tasks.editor.due.mode.$mode"

    fun repeatMode(mode: TaskDraft.RepeatMode): String = "tasks.editor.repeat.mode.$mode"

    /** "Every day" (plain, interval 1) or "Every %lld days" (plural on the interval) for a known repeat frequency. */
    fun repeatEvery(frequency: RepeatFrequency, interval: Int): String =
        (if (interval == 1) "tasks.repeat.every1." else "tasks.repeat.every.") + frequency.rawValue

    /** One-line description of a known task type, shown under the type picker. Kinds the picker does not offer have none. */
    fun kindHint(kind: TaskKind): String? = if (kind in TaskKind.selectableValues) "tasks.kind.${kind.rawValue}.hint" else null

    /** All keys of all families. */
    val allKeys: List<String>
        get() = TaskKind.knownValues.flatMap { listOfNotNull(kind(it), kindHint(it)) } + TaskPriority.entries.map(::priority) +
            listOf(TaskPriority.high, TaskPriority.urgent).map(::priorityAccessibility) +
            listOf("tasks.repeat.summary.weeklyOn", "tasks.repeat.summary.everyWeeksOn") + TaskSection.entries.map { it.titleKey } +
            TaskSort.entries.map { it.titleKey } + TaskDraft.DueMode.entries.map(::dueMode) + TaskDraft.RepeatMode.entries.map(::repeatMode) +
            RepeatFrequency.knownValues.flatMap { listOf(repeatEvery(it, 1), repeatEvery(it, 2)) } + TaskDraft.Issue.entries.map { it.l10nKey } +
            TaskDueDescription.allKeys
}
