package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.model.ValidationIssue

/** One line of the "saved with warnings" alert. */
data class ApplyWarningLine(
    val messageKey: String,
    /** Catalog key of the entity type's name, or null when the message names its subject itself. */
    val entityKey: String?,
    /** Number of warnings folded into this line. */
    val count: Int,
    /** True when [messageKey] takes the count as its one argument (plural variations). */
    val takesCount: Boolean,
)

/** What an editor tells the user after a change was applied WITH validation warnings (errors reject the change and are shown inline). */
object ApplyWarnings {
    /** Catalog key for lessons that sit in bell-schedule periods of a free-form timetable (the resolver cannot place them). */
    const val periodInFreeFormKey = "editor.warning.periodInFreeForm"

    /** Warning-severity issues folded into lines, in first-seen order. Info issues are not worth an alert. */
    fun lines(issues: List<ValidationIssue>): List<ApplyWarningLine> = issues.filter { it.severity == ValidationIssue.Severity.warning }
        .groupBy { issue ->
            if (issue.code == ValidationIssue.Code.invalidValue && issue.value == "freeForm") periodInFreeFormKey to null
            else issue.code.l10nKey to issue.entityType.l10nKey
        }.map { (keys, same) -> ApplyWarningLine(keys.first, keys.second, same.size, takesCount = keys.second == null) }
}
