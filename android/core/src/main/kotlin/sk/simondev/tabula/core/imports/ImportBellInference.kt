package sk.simondev.tabula.core.imports

import kotlin.math.abs
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.support.asciiInt

object ImportBellInference {
    data class Header(val number: Int? = null, val start: LocalTime? = null, val end: LocalTime? = null)

    // "8h00" is French; "1:00 p.m." / "1:00PM" / "1 PM" is 12-hour ("302 Pm" is a room and a teacher). The lookarounds are
    // Unicode word boundaries (no break inside "3.30" or "a.b"), which `\b` of java.util.regex is not.
    // Ideographs and hiragana are words of one character: "10 AM第3节" has a boundary after AM.
    private const val wordCharacter = """[[\p{L}\p{M}\p{Nd}\p{Nl}_]&&[^\p{script=Han}\p{script=Hiragana}]]"""
    private const val wordStart = """(?<!$wordCharacter)(?<!\p{Nd}[.,;'])"""
    private const val wordEnd = """(?!$wordCharacter)(?![.'’·][\p{L}&&[^\p{script=Han}\p{script=Hiragana}]])"""
    private val timePattern = Regex(
        """($DIGIT{1,2})[:.h]($DIGIT{2})(?!$DIGIT)(?:$WS?([AaPp])\.?$WS?[Mm]$wordEnd\.?)?""" +
            """|$wordStart($DIGIT{1,2})$WS?(AM|PM|am|pm|a\.m|p\.m)$wordEnd\.?""",
    )

    private val periodWords: Set<String> = listOf(
        "hod", "hodina", "h", "period", "lesson", "hour", "std", "stunde", "lekcja", "lekce", "lekc", "ora", "heure",
        "cours", "ura", "урок", "час", "пара", "节", "節", "限", "時限", "时", "第", "óra", "tiet",
    ).map(ImportText::fold).toSet()

    private class Clock(val hour: Int, val minute: Int, val meridiem: Char?)

    private fun clockTimes(text: String): List<Clock> = timePattern.findAll(text).mapNotNull { match ->
        fun group(n: Int) = match.groups[n]?.value
        val hour = (group(1) ?: group(4))?.asciiInt() ?: return@mapNotNull null
        Clock(hour, group(2)?.asciiInt() ?: 0, (group(3) ?: group(5))?.first()?.lowercaseChar())
    }.toList()

    private fun time(clock: Clock, meridiem: Char? = clock.meridiem): LocalTime? {
        var hour = clock.hour
        if (meridiem != null && hour !in 1..12) return null
        if (meridiem == 'p' && hour < 12) hour += 12
        if (meridiem == 'a' && hour == 12) hour = 0
        return LocalTime.of(hour, clock.minute)
    }

    fun times(text: String): List<LocalTime> = clockTimes(text).mapNotNull { time(it) }

    fun withoutTimes(text: String): String = timePattern.replace(text, " ")

    fun header(text: String): Header {
        val clocks = clockTimes(text)
        val number = withoutTimes(text).split(nonDigits).firstNotNullOfOrNull { part -> part.toIntOrNull()?.takeIf { it in 0..20 } }
        val first = clocks.firstOrNull() ?: return Header(number)
        var start = time(first)
        var end: LocalTime? = null
        if (clocks.size >= 2) {
            val second = clocks[1]
            end = time(second)
            // "1:00–1:50 p.m.": the end's marker also applies to the start when that keeps start < end.
            if (first.meridiem == null) {
                val marked = time(first, second.meridiem)
                if (marked != null && end != null && marked < end) start = marked
            }
            // "11:30–12:20" is fine; "12:30–1:15" means 1:15 p.m.
            if (start != null && end != null && end <= start && end.minuteOfDay < 720) {
                val later = end.adding(minutes = 720)
                if (later != null && start < later) end = later
            }
            if (start != null && end != null && end <= start) end = null
        }
        return Header(number, start, end)
    }

    private val nonDigits = Regex("[^0-9]+")

    fun isHeaderLike(text: String): Boolean {
        if (text.none { it in '0'..'9' }) return false
        return ImportText.fold(withoutTimes(text)).split(nonLetters).filter { it.isNotEmpty() }
            // CJK words are not space-separated: "第3节" → "第", "节".
            .flatMap { word -> if (word.length <= 2 || word.all { it < '\u0080' }) listOf(word) else word.map(Char::toString) }
            .all { it in periodWords }
    }

    private val nonLetters = Regex("""[^\p{L}\p{M}\p{Nl}]+""")

    private val standardLengths = listOf(45, 90, 60, 50, 40, 30, 120, 100, 80, 75, 55, 35)

    fun periods(numbers: List<Int>, headers: List<Header>): Pair<List<ImportPeriod>, List<ImportNotice>> {
        val starts = headers.map { it.start }.toMutableList()
        val ends = headers.map { it.end }.toMutableList()
        // A start just after noon printed in 12 hours ("12:00" then "1:00") moves on by 12 h; any other start
        // before the previous one is a misread, dropped and interpolated below.
        var last: LocalTime? = null
        for (index in starts.indices) {
            var start = starts[index] ?: continue
            val previous = last
            if (previous != null && start <= previous && previous.minuteOfDay >= 660 && start.minuteOfDay < 720) {
                val later = start.adding(minutes = 720)
                if (later != null && previous < later && previous.minutes(later) <= 180) {
                    start = later
                    starts[index] = later
                    ends[index]?.let { if (it.minuteOfDay < 720) ends[index] = it.adding(minutes = 720) }
                }
            }
            if (previous != null && start <= previous) { starts[index] = null; ends[index] = null } else last = start
        }
        val known = starts.indices.filter { starts[it] != null }
        if (known.isEmpty()) return assumed(numbers) to listOf(ImportNotice.timesAssumed)
        val step = known.zipWithNext { a, b -> starts[a]!!.minutes(starts[b]!!) / (b - a) }.minOrNull() ?: 55
        val length = mostCommon(starts.indices.mapNotNull { index -> ends[index]?.let { starts[index]?.minutes(it) } })
            ?: standardLengths.firstOrNull { it in step - 20..step } ?: maxOf(5, step - 5)
        // Interpolate missing starts from the nearest known start.
        val source = MutableList(starts.size) { ImportTimeSource.printed }
        for (index in starts.indices) {
            if (starts[index] != null) continue
            val anchor = known.minBy { abs(it - index) }
            val minute = starts[anchor]!!.minuteOfDay + (index - anchor) * maxOf(step, length)
            starts[index] = LocalTime.of(minute.coerceIn(0, 1438))
            source[index] = ImportTimeSource.assumed
        }
        val periods = ArrayList<ImportPeriod>()
        for (index in starts.indices) {
            val start = starts[index]!!
            var end = ends[index] ?: run {
                if (source[index] == ImportTimeSource.printed) source[index] = ImportTimeSource.inferredEnd
                start.adding(length) ?: LocalTime.of(1439)!!
            }
            starts.getOrNull(index + 1)?.let { if (it < end) end = it }
            if (end <= start) end = start.adding(minutes = 1) ?: start // keeps one period per column
            periods += ImportPeriod(numbers[index], start, end, source[index])
        }
        // Interpolated starts can run into a printed one or past midnight: push them back to back, and when the day
        // is too short for that, fall back to the assumed schedule (never duplicate or overlapping periods).
        var previousEnd = -1
        for (index in periods.indices) {
            var start = periods[index].start.minuteOfDay
            var end = periods[index].end.minuteOfDay
            if (start < previousEnd) { start = previousEnd; periods[index] = periods[index].copy(timeSource = ImportTimeSource.assumed) }
            if (end <= start) end = start + 1
            if (end >= LocalTime.minutesPerDay) return assumed(numbers) to listOf(ImportNotice.timesAssumed)
            periods[index] = periods[index].copy(start = LocalTime.of(start)!!, end = LocalTime.of(end)!!)
            previousEnd = end
        }
        return periods to listOfNotNull(
            ImportNotice.endTimesInferred.takeIf { periods.any { it.timeSource == ImportTimeSource.inferredEnd } },
            ImportNotice.timesAssumed.takeIf { periods.any { it.timeSource == ImportTimeSource.assumed } },
        )
    }

    fun assumed(numbers: List<Int>): List<ImportPeriod> {
        val step = maxOf(2, minOf(55, (LocalTime.minutesPerDay - 1 - 8 * 60) / maxOf(1, numbers.size)))
        val length = maxOf(1, minOf(45, step - 10))
        return numbers.mapIndexedNotNull { index, number ->
            val start = LocalTime.of(8 * 60 + index * step) ?: return@mapIndexedNotNull null
            val end = start.adding(length) ?: return@mapIndexedNotNull null
            ImportPeriod(number, start, end, ImportTimeSource.assumed)
        }
    }

    private fun mostCommon(values: List<Int>): Int? =
        values.groupingBy { it }.eachCount().maxWithOrNull(compareBy({ it.value }, { -it.key }))?.key
}

/** `\s` of the iOS patterns: Unicode white space (java.util.regex means ASCII on the JVM). */
internal const val WS = """[\s\p{Z}\x0B\x85]"""

/** `\d` of the iOS patterns: everything with a numeric value, also "²", "Ⅳ" and the Chinese numerals. */
internal const val DIGIT =
    "[\\p{N}㐅㒃㠪㭍一七万三两九二五亖京亿什仟仨伍佰俩倆億兆兩八六十千卄卅卌叁参參叄四壱壹幺廾廿弌弍弎弐拐拾捌柒洞漆玖百皕秭肆萬貮貳贰鈎钩阡陆陌陸零]"
