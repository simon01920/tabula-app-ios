package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.QuietHours
import java.time.Duration

/**
 * A local draft of quiet-hours times, so that a time picker does not save, re-plan and redraw widgets at every stop of its wheel. The rows keep
 * the edited times here and write once: [commitDelay] after the last change, when the rows disappear or when the app goes to the background.
 * Switching quiet hours on or off is written at once.
 */
data class QuietHoursDraft private constructor(
    /** True while an edit waits to be written. */
    val isPending: Boolean,
    private val edited: QuietHours?,
) {
    /** No edit. Also what to go back to after [commit]. */
    constructor() : this(false, null)

    /** What to write. */
    sealed interface Commit {
        data object None : Commit
        data class Write(val value: QuietHours?) : Commit
    }

    /** What the rows show: the draft while one is pending, else the stored value. */
    fun shown(stored: QuietHours?): QuietHours? = if (isPending) edited else stored

    /** Records a time edit. */
    fun editing(value: QuietHours?) = QuietHoursDraft(true, value)

    /** The value to write now ([Commit.None] without an edit or when it equals [stored]). */
    fun commit(stored: QuietHours?): Commit = if (isPending && edited != stored) Commit.Write(edited) else Commit.None

    companion object {
        /** How long after the last time change the draft is written. */
        val commitDelay: Duration = Duration.ofMillis(800)
    }
}
