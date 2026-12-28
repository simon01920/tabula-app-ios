package sk.simondev.tabula.logic.imports

import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.support.characterCount
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

// A weekday that ML Kit misreads ("Wontag") takes its whole column with it, because the shared parser starts at the first day it knows. Both rules
// here look only at the row or column of weekday names; the parser stays as it is.

/** A weekday name of the table: [day] is 0 (a week that starts on Sunday) to 7, [at] its place along the row or column of names. */
private class WeekdayLabel(val line: RecognizedLine, val day: Int, val at: Double)

/** [labels]: the names of the first week; [all] has a second week too. */
private class WeekdayAxis(val labels: List<WeekdayLabel>, val all: List<RecognizedLine>, val isAcross: Boolean) {
    val step = (labels.last().at - labels.first().at) / (labels.last().day - labels.first().day)

    fun at(line: RecognizedLine) = place(line, isAcross)
    fun isBehind(line: RecognizedLine, label: RecognizedLine) =
        if (isAcross) line.flatBox.midY > label.flatBox.maxY else line.flatBox.midX > label.flatBox.maxX

    /** Where the name of [day] would stand. */
    fun expected(day: Int): Double {
        val before = labels.lastOrNull { it.day < day } ?: return labels.first().at + (day - labels.first().day) * step
        val after = labels.firstOrNull { it.day > day } ?: return before.at + (day - before.day) * step
        return before.at + (day - before.day) * (after.at - before.at) / (after.day - before.day)
    }

    companion object {
        fun place(line: RecognizedLine, isAcross: Boolean) = if (isAcross) line.flatBox.midX else line.flatBox.midY

        /** Null with fewer than [minimum] names. */
        fun of(lines: List<RecognizedLine>, minimum: Int): WeekdayAxis? {
            val found = ImportVocabulary.dayLabels(lines)
            val labels = ArrayList<WeekdayLabel>()
            for (line in found.labels) {
                val days = ImportVocabulary.days(line.text).map { it.rawValue }
                val day = days.filter { it > (labels.lastOrNull()?.day ?: 0) }.minOrNull()
                    ?: if (labels.size == 1 && labels[0].day == 7) days.min().also { labels[0] = WeekdayLabel(labels[0].line, 0, labels[0].at) } else break
                labels += WeekdayLabel(line, day, place(line, found.areAcross))
            }
            return if (labels.size < maxOf(2, minimum)) null else WeekdayAxis(labels, found.labels, found.areAcross)
        }
    }
}

private val RecognizedLine.flatBox: NormalizedRect get() = flat ?: box

/** The app's languages; names as Unicode prints them, which are the names the parser knows. */
private val locales = listOf("en", "sk", "cs", "pl", "hu", "ro", "de", "fr", "uk", "sr", "sr-Latn", "ja", "zh-Hans").map(Locale::forLanguageTag)

private fun weekday(day: Int) = DayOfWeek.of(if (day == 0) 7 else day)

/** "montag", or when [isShort] "mo", "mon", "mont": the ways a timetable prints [day]. One letter is too little to compare. */
private fun forms(day: Int, locale: Locale, isShort: Boolean): Set<String> {
    val name = ImportText.fold(weekday(day).getDisplayName(TextStyle.FULL, locale))
    if (!isShort) return setOf(name)
    val short = ImportText.fold(weekday(day).getDisplayName(TextStyle.SHORT, locale)).trim('.')
    return ((2..4).map(name::take) + short).filter { it.length >= 2 }.toSet()
}

private fun firstWord(text: String) = ImportText.fold(text.substringBefore('\n')).substringBefore(' ').trim { !it.isLetterOrDigit() }

/** Letters to change, add or leave out. */
private fun distance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1) { i + 1 }
        for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length]
}

/**
 * Reads a weekday name that is a letter or two off. It needs three weekdays that were read, one text (not two) exactly where the missing one belongs
 * and a name of the same language. All texts of that day become doubtful, so its lessons "need checking".
 */
fun RecognizedTable.repairingWeekday(): RecognizedTable {
    val axis = WeekdayAxis.of(lines, minimum = 3) ?: return this
    val labels = axis.labels
    // Short and full names apart: "Nr" beside full names is no "Ne".
    val styles = locales.flatMap { locale -> listOf(false, true).map { isShort -> { day: Int -> forms(day, locale, isShort) } to locale } }
    val matches = styles.map { (forms, _) -> labels.count { firstWord(it.line.text) in forms(it.day) } }
    val best = styles.filterIndexed { index, _ -> matches[index] >= 3 && matches[index] == matches.max() }

    val fixes = HashMap<Int, MutableList<Pair<RecognizedLine, String>>>()
    val missing = (labels.first().day - 1..labels.last().day + 1).filter { day -> day in 0..7 && labels.none { it.day % 7 == day % 7 } }
    for (line in lines) {
        val word = firstWord(line.text)
        if (word.length !in 2..14 || ImportVocabulary.days(line.text).isNotEmpty()) continue
        val isInLine = labels.any { label ->
            val a = label.line.flatBox
            val b = line.flatBox
            if (axis.isAcross) abs(a.midY - b.midY) < a.height else minOf(a.maxX, b.maxX) > maxOf(a.minX, b.minX)
        }
        val day = missing.firstOrNull { abs(axis.at(line) - axis.expected(it)) < .45 * axis.step }
        if (!isInLine || day == null) continue
        val (_, locale) = best.firstOrNull { (forms, _) -> forms(day).any { distance(word, it) <= if (it.length >= 6) 2 else 1 } } ?: continue
        fixes.getOrPut(day) { ArrayList() } += line to weekday(day).getDisplayName(TextStyle.FULL, locale)
    }
    return fixes.values.mapNotNull { it.singleOrNull() }.fold(this) { table, (label, name) ->
        table.copy(lines = table.lines.map { line ->
            when {
                line === label -> line.copy(text = name + line.text.dropWhile { !it.isWhitespace() }, confidence = minOf(line.confidence, doubtful))
                axis.isBehind(line, label) && abs(axis.at(line) - axis.at(label)) < axis.step / 2 -> line.copy(confidence = minOf(line.confidence, doubtful))
                else -> line
            }
        })
    }
}

/** Below the parser's limit [ImportScoring.lowOCR]. */
private const val doubtful = 0.5

/**
 * True when texts that look like the lessons of a day stand beside the weekdays that were read, where no weekday was: the parser leaves such lessons
 * out or gives them to the day next to them. A column of times or a page title is no such day.
 */
fun RecognizedTable.hasLessonsWithoutDay(candidate: ImportCandidate): Boolean {
    val axis = WeekdayAxis.of(lines, minimum = 2) ?: return false
    val lessons = candidate.lessons.mapNotNull { it.box }
    val names = axis.all.map(axis::at).sorted()
    // A title above the row of times is no lesson.
    val times = lines.filter { ImportBellInference.times(it.text).isNotEmpty() }
    val header = times.filter { time -> times.any { it !== time && abs(axis.at(it) - axis.at(time)) < time.flatBox.height / 2 } }
        .map(axis::at).filter { it < names.first() }.maxOrNull() ?: Double.NEGATIVE_INFINITY
    val beside = lines.filter { line ->
        val at = axis.at(line)
        val away = names.minOf { abs(it - at) } / axis.step
        val isAway = if (axis.isAcross) away in .6..1.4 else {
            // Rows differ in height, so there it also matters what the parser made of the text.
            val isInLesson = lessons.any { line.box.midX in it.minX..it.maxX && line.box.midY in it.minY..it.maxY }
            val gap = axis.labels.zipWithNext().firstOrNull { (a, b) -> at in a.at..b.at && b.day - a.day > 1 && b.at - a.at > 1.5 * axis.step }
            when {
                at < names.first() -> away in .6..1.4 && !isInLesson && at > header
                at > names.last() -> away in .8..1.4
                else -> gap != null && minOf(at - gap.first.at, gap.second.at - at) > .3 * (gap.second.at - gap.first.at)
            }
        }
        isAway && axis.isBehind(line, axis.all.minBy { abs(axis.at(it) - at) }) && ImportVocabulary.days(line.text).isEmpty() && line.text.characterCount > 1
    }
    return beside.groupBy { line -> names.count { it < axis.at(line) } }.values.any { group ->
        val headers = group.count { ImportBellInference.isHeaderLike(it.text) }
        group.size - headers >= maxOf(2, headers)
    }
}
