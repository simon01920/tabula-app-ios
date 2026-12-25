package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.QuietHours
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * A local draft of quiet-hours times, so not every stop of a time wheel saves and re-plans. It is written once: [commitDelay] after the last
 * change, when the rows disappear or when the app leaves the foreground. Switching quiet hours on or off is written at once.
 */
class QuietHoursDraft {
    /** What to write. */
    sealed interface Commit {
        data object None : Commit
        data class Write(val value: QuietHours?) : Commit
    }

    private var pending: Commit.Write? = null

    /** True while an edit waits to be written. */
    val isPending: Boolean get() = pending != null

    /** What the rows show: the draft while one is pending, else the stored value. */
    fun shown(stored: QuietHours?): QuietHours? = pending.let { if (it == null) stored else it.value }

    /** Records a time edit (kept until [take]). */
    fun edit(value: QuietHours?) { pending = Commit.Write(value) }

    /** The value to write now (`None` without an edit or when it equals [stored]); clears the draft. */
    fun take(stored: QuietHours?): Commit = (pending?.takeIf { it.value != stored } ?: Commit.None).also { pending = null }

    companion object {
        /** How long after the last time change the draft is written. */
        val commitDelay: Duration = 800.milliseconds
    }
}
