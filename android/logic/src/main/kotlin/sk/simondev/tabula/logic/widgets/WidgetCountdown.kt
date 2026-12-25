package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.characters
import sk.simondev.tabula.core.support.prefixCharacters
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import java.time.Duration
import java.time.Instant
import java.util.Locale
import kotlin.math.ceil

/**
 * A widget / live update countdown, ready for a view.
 * - It always carries a unit word ("left" while something runs, "until start" before it), never a bare "25:00" that reads as a clock time.
 * - Under 60 minutes remaining the value is a live timer; at 60 minutes or more it is minutes only, "1 h 30 min", no seconds.
 * - Exam countdowns never show seconds.
 */
data class WidgetCountdown(
    val mode: Mode,
    val kind: Kind,
    val start: Instant,
    /** The target. */
    val end: Instant,
    /** "left" / "until start" (the unit word shown beside the value). */
    val unitLabel: String,
    /** "25 min" / "1 h 30 min" at the instant the presenter ran (rounded up to a whole minute). */
    val durationText: String,
    /** One phrase for static text and TalkBack: "25 min left" / "in 1 h 30 min". */
    val phrase: String,
) {
    enum class Mode {
        /** Live `mm:ss` (under [timerLimit] remaining, lessons only). */
        timer,
        /** Minutes only ("25 min", "1 h 30 min"). */
        minutes,
    }

    enum class Kind {
        /** To the end of something in progress ("left"). */
        left,
        /** To the start of something ("until start"). */
        untilStart,
    }

    companion object {
        /** Remaining seconds at or above which the minutes mode is used. */
        const val timerLimit = 3600.0
    }
}

/** Builds [WidgetCountdown] values. */
class WidgetCountdownBuilder(val renderer: LocalizedTextRenderer) {
    /** The countdown from [start] to [end] at [now]. Without [allowsSeconds] (exams) always in the minutes mode. */
    fun make(start: Instant, end: Instant, now: Instant, kind: WidgetCountdown.Kind, allowsSeconds: Boolean): WidgetCountdown {
        val remaining = maxOf(0.0, Duration.between(maxOf(now, start), end).toMillis() / 1000.0)
        val duration = durationText(remaining)
        val isLeft = kind == WidgetCountdown.Kind.left
        return WidgetCountdown(
            if (allowsSeconds && remaining < WidgetCountdown.timerLimit) WidgetCountdown.Mode.timer else WidgetCountdown.Mode.minutes,
            kind, start, end, renderer.string(if (isLeft) "widget.countdown.left" else "widget.countdown.untilStart"), duration,
            renderer.format(if (isLeft) "widget.countdown.leftPhrase" else "widget.countdown.inPhrase", duration),
        )
    }

    /** "5 min", "1 h", "1 h 30 min" for [remaining] seconds: whole minutes rounded up (20 s left still has "1 min"). */
    fun durationText(remaining: Double): String {
        val minutes = maxOf(0, ceil(remaining / 60).toInt())
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> renderer.format("widget.duration.min", rest)
            rest == 0 -> renderer.format("widget.duration.h", hours)
            else -> renderer.format("widget.duration.hm", hours, rest)
        }
    }
}

/** Short subject names for the Lock Screen ("25 min · SJL" instead of "Slovenský jazyk a literatúra"). */
object SubjectAbbreviation {
    /** Longest derived abbreviation. */
    const val maxLength = 3

    /** The subject's short name when it has one, else [derived] from its name. */
    fun short(subject: SubjectSummary): String = EditorText.trimmedOrNil(subject.shortName) ?: derived(subject.name)

    /**
     * The initials of the words of [name] (words of one or two letters, such as "a" or "of", skipped; "Slovenský jazyk a literatúra" →
     * "SJL"), or the first three letters of a single word ("Mathematics" → "MAT"); upper-cased.
     */
    fun derived(name: String): String {
        val words = name.split(Regex("[^\\p{L}\\p{M}\\p{N}]+")).filter { it.isNotEmpty() }
        val source = if (words.size == 1) words else words.filter { it.characterCount > 2 }.ifEmpty { words }
        val letters = source.singleOrNull()?.prefixCharacters(maxLength) ?: source.take(maxLength).joinToString("") { it.characters().first() }
        return letters.uppercase(Locale.ROOT)
    }
}
