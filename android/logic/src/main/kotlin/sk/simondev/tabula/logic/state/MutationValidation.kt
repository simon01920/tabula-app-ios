package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.ValidationIssue

/** The decision for one mutation. */
sealed interface MutationVerdict {
    /** Accepted; [newWarnings] are warnings that did not exist before (show them, never block). */
    data class Accepted(val newWarnings: List<ValidationIssue>) : MutationVerdict
    /** Rejected because of errors the mutation would introduce. */
    data class Rejected(val newErrors: List<ValidationIssue>) : MutationVerdict
}

/**
 * Compares validation results before and after a mutation: one that *introduces* an error is rejected; new warnings are accepted and
 * shown. Errors that existed before never block (otherwise one bad import would make every later edit impossible).
 */
object MutationValidation {
    /** Identity of an issue independent of its order in the result list. */
    private fun key(issue: ValidationIssue) = issue.copy(value = null)

    /**
     * The verdict for [mutation]: a replacing mutation starts from scratch (only its own errors count), and the issues it brings along
     * (`knownIssues`, e.g. a restored backup's) count as known.
     */
    fun verdict(mutation: DatabaseMutation, before: List<ValidationIssue>, after: List<ValidationIssue>): MutationVerdict =
        verdict((if (mutation.replacesDatabase) emptyList() else before) + mutation.knownIssues, after)

    /** The verdict for going from [before] (issues of the stored database) to [after] (issues of the candidate). */
    fun verdict(before: List<ValidationIssue>, after: List<ValidationIssue>): MutationVerdict {
        val known = before.mapTo(HashSet(), ::key)
        val introduced = after.filter { key(it) !in known }
        val errors = introduced.filter { it.severity == ValidationIssue.Severity.error }
        if (errors.isNotEmpty()) return MutationVerdict.Rejected(errors)
        return MutationVerdict.Accepted(introduced.filter { it.severity == ValidationIssue.Severity.warning })
    }
}
