package sk.simondev.tabula.logic.editors

/** The kind of a validation message. */
enum class ValidationSeverity {
    /** Something required is still missing (secondary text, always visible, so the user knows why Save is off). */
    hint,
    /** A value is wrong (correction colour, after the first edit). */
    error,
}

/** When an editor shows a validation message: never a red error on a form nobody has touched. */
object ValidationVisibility {
    fun errorsVisible(hasEdited: Boolean): Boolean = hasEdited

    fun isShown(severity: ValidationSeverity, hasEdited: Boolean): Boolean = severity == ValidationSeverity.hint || errorsVisible(hasEdited)
}
