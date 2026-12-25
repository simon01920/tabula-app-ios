package sk.simondev.tabula.logic.formatting

import kotlin.math.floor

/** "m:ss" / "h:mm:ss" text of a remaining time. */
object CountdownFormat {
    /** "25:00", "5:07", "1:02:03" for [remaining] seconds; negative values clamp to "0:00". */
    fun string(remaining: Double): String {
        val total = maxOf(0, floor(remaining).toInt())
        val h = total / 3600
        val m = total % 3600 / 60
        fun two(n: Int) = n.toString().padStart(2, '0')
        return if (h > 0) "$h:${two(m)}:${two(total % 60)}" else "$m:${two(total % 60)}"
    }
}
