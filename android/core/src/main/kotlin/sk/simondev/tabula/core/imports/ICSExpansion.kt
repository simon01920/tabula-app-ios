package sk.simondev.tabula.core.imports

import java.text.Normalizer
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.ExamKind
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.schoolsync.ICSSchoolText
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.share.ShareText
import sk.simondev.tabula.core.support.*

/**
 * Turns the events of a file into dated occurrences in the timetable's time zone. [titles]: subject and type already known for a
 * SUMMARY text (school sync names its events itself). [findsExams]: only the one-time import ([ICSImport]) looks for exams; school sync
 * reads them itself.
 */
internal class ICSExpansion(
    private val file: ICSFile, timeZone: ZoneId, private val period: LocalDateRange, private val languages: List<String>,
    titles: Map<String, Pair<String, LessonType?>> = emptyMap(), private val findsExams: Boolean = false,
) {
    private val target = CalendarContext(timeZone, Weekday.monday)
    val occurrences = HashSet<ICSOccurrence>()
    private var allDay = 0
    private var overMidnight = 0
    private var unreadable = 0
    private var unsupported = 0
    private var hasUnknownZone = false
    private var isCut = false
    private var convertedZone: String? = null
    private var steps = 0
    private val zones = HashMap<String, CalendarContext?>()
    private val titles = HashMap(titles)
    /**
     * Occurrences whose SUMMARY or CATEGORIES suggests an exam: the first such event's kind and how many occurrences that event itself
     * has (a one-off exam at a weekly lesson's slot is 1; a weekly "Test Driven Development" is 13).
     */
    val examKinds = HashMap<ICSOccurrence, NamedExam>()
    /** One-day, non-repeating all-day events that suggest an exam, in file order (not counted as all-day). */
    val examDays = ArrayList<ICSSingleEvent>()

    val notices: List<ICSImportNotice>
        get() = listOfNotNull(
            if (isCut) ICSImportNotice.OnlyPeriod(period) else null,
            if (hasUnknownZone) ICSImportNotice.UnknownTimeZone else null,
            convertedZone?.let(ICSImportNotice::ConvertedTimeZone),
            if (unsupported > 0) ICSImportNotice.UnsupportedRepeat(unsupported) else null,
            if (allDay > 0) ICSImportNotice.AllDay(allDay) else null,
            if (overMidnight > 0) ICSImportNotice.OverMidnight(overMidnight) else null,
            if (unreadable > 0) ICSImportNotice.Unreadable(unreadable) else null,
        )

    fun run() {
        // A RECURRENCE-ID event takes the place of one instance of the series with its UID; of several for the same instance the
        // newest revision counts.
        val replaced = HashMap<String, ArrayList<ICSValue>>()
        val newest = HashMap<Pair<String, ICSValue>, Int>()
        file.events.forEachIndexed { index, event ->
            val value = event.replaces ?: return@forEachIndexed
            val other = newest[event.uid to value]
            if (other == null) replaced.getOrPut(event.uid) { ArrayList() } += value
            if (other == null || file.events[other].sequence <= event.sequence) newest[event.uid to value] = index
        }
        file.events.forEachIndexed { index, event ->
            val value = event.replaces
            if (value != null && newest[event.uid to value] != index || event.isCancelled) return@forEachIndexed
            add(event, if (value == null) replaced[event.uid].orEmpty() else emptyList())
        }
    }

    // One event

    private class Instance(val instant: Instant, val seconds: Long)

    /** Bounds the work for hostile files. */
    private fun countSteps(count: Int) {
        steps += count
        if (steps > ICSImport.maxSteps) throw ICSImportError.TooLarge
    }

    private fun add(event: ICSEvent, replaced: List<ICSValue>) {
        val start = event.start
        if (start == null) {
            unreadable += 1
            return
        }
        val exam = if (findsExams) ICSSchoolText.suggestedExamKind(event.summary) ?: ICSSchoolText.suggestedExamKind(event.categories) else null
        // Wall clock and zone of the start.
        val (first, zone) = when (start) {
            is ICSValue.Day -> {
                val examDay = exam?.let { examDay(event, start.date, it) }
                if (examDay != null) examDays += examDay else allDay += 1
                return
            }
            is ICSValue.UTC -> start.value to utc
            is ICSValue.Local -> start.value to (start.zone?.let(::zone) ?: target)
        }
        val (subject, type) = title(event.summary)
        val firstInstant = zone.date(first.date, first.time)
        val length = if (subject.isEmpty()) null else length(firstInstant, event.end, event.duration, zone)
        if (length == null || length <= 0) {
            unreadable += 1
            return
        }
        if (start is ICSValue.Local && start.zone != null && convertedZone == null &&
            zone.timeZone.rules.getOffset(firstInstant) != target.timeZone.rules.getOffset(firstInstant)
        ) convertedZone = zone.timeZone.id

        // An EXDATE without a zone means the zone of the event; one without a time means the whole day.
        val excludedInstants = HashSet<Instant>()
        val excludedDays = HashSet<LocalDate>()
        // Each exclusion and replacement is work too: thousands of events may share one UID.
        countSteps(event.excluded.size + replaced.size + 1)
        for (value in event.excluded + replaced) {
            if (value is ICSValue.Day) excludedDays += value.date else excludedInstants += instant(value, zone)!!
        }

        val instances = ArrayList<Instance>()
        val rule = if (event.rules.size == 1 && !event.hasUnsupported) Rule.of(event.rules[0], first.date) else null
        if (event.hasUnsupported || event.rules.isNotEmpty() && rule == null) unsupported += 1
        val dates = if (rule == null) listOf(first.date) else dates(rule, first, zone)
        for (date in dates) if (date !in excludedDays) instances += Instance(zone.date(date, first.time), length)
        for (extra in event.extra) {
            val instant = instant(extra.start, zone) ?: continue
            instances += Instance(instant, length(instant, extra.end, extra.duration, zone) ?: length)
        }

        val room = clean(event.location).ifEmpty { null }
        var crossesMidnight = false
        val produced = HashSet<ICSOccurrence>()
        for (instance in instances) {
            if (instance.instant in excludedInstants) continue
            val from = target.local(instance.instant)
            val to = target.local(instance.instant.plusSeconds(instance.seconds))
            if (from.date !in period) {
                isCut = true
                continue
            }
            if (from.date != to.date || from.time >= to.time) {
                crossesMidnight = true
                continue
            }
            val occurrence = ICSOccurrence(from.date, from.time, to.time, subject, type, room)
            occurrences += occurrence
            if (exam != null) produced += occurrence
            if (occurrences.size > ICSImport.maxOccurrences) throw ICSImportError.TooLarge
        }
        if (exam != null) for (occurrence in produced) examKinds.putIfAbsent(occurrence, NamedExam(exam, produced.size))
        if (crossesMidnight) overMidnight += 1
    }

    /**
     * An all-day event offered as an exam: one day (no end, an end the next day, or a duration of one day), no repetition, a name, in the
     * period. Anything else stays left out and counted.
     */
    private fun examDay(event: ICSEvent, day: LocalDate, kind: ExamKind): ICSSingleEvent? {
        val isOneDay = when (val end = event.end) {
            null -> event.duration == null || event.duration == 1440L
            is ICSValue.Day -> end.date == day.adding(days = 1)
            else -> false
        }
        val (subject, type) = title(event.summary)
        if (!isOneDay || event.rules.isNotEmpty() || event.extra.isNotEmpty() || event.hasUnsupported || subject.isEmpty() || day !in period) return null
        return ICSSingleEvent(day, subject = subject, lessonType = type, room = clean(event.location).ifEmpty { null }, examKind = kind, suggestion = ICSSingleChoice.exam)
    }

    /** The seconds of an event. The same exact length applies to every instance (§3.8.5.3). */
    private fun length(start: Instant, end: ICSValue?, duration: Long?, zone: CalendarContext): Long? {
        end?.let { instant(it, zone) }?.let { return Duration.between(start, it).seconds }
        // A crafted length beyond the range of `Instant` would throw; anything over a day is left out anyway.
        return duration?.let { minOf(it * 60, 1_000_000_000L) }
    }

    /** [eventZone] applies to a time without a zone of its own. */
    private fun instant(value: ICSValue, eventZone: CalendarContext): Instant? = when (value) {
        is ICSValue.Day -> null
        is ICSValue.UTC -> utc.date(value.value.date, value.value.time)
        is ICSValue.Local -> (value.zone?.let(::zone) ?: eventZone).date(value.value.date, value.value.time)
    }

    // Repetition

    /** A DAILY or WEEKLY rule (§3.3.10). */
    private class Rule(
        val isWeekly: Boolean, val interval: Int, val count: Long?, val until: ICSValue?, val days: Set<Weekday>, val weekStart: Weekday,
    ) {
        companion object {
            private val names = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
            private fun weekday(name: String): Weekday? = Weekday.of(names.indexOf(name) + 1)

            /** Null for everything else, including BYMONTH, BYSETPOS and "1MO". */
            fun of(text: String, start: LocalDate): Rule? {
                var frequency = ""
                var interval = 1
                var count: Long? = null
                var until: ICSValue? = null
                val days = LinkedHashSet<Weekday>()
                var weekStart = Weekday.monday
                for (part in text.uppercase().parts(';')) {
                    val pair = part.pairAt('=') ?: return null
                    val value = pair.second.trimSpaces()
                    when (pair.first.trimSpaces()) {
                        "FREQ" -> frequency = value
                        "INTERVAL" -> interval = value.swiftInt()?.takeIf { it in 1..1000 }?.toInt() ?: return null
                        "COUNT" -> count = value.swiftInt()?.takeIf { it > 0 } ?: return null
                        "UNTIL" -> until = ICSValue.of(value, null) ?: return null
                        "WKST" -> weekStart = weekday(value) ?: return null
                        "BYDAY" -> for (name in value.parts(',')) days += weekday(name) ?: return null
                        else -> return null
                    }
                }
                if (frequency != "DAILY" && frequency != "WEEKLY") return null
                val isWeekly = frequency == "WEEKLY"
                return Rule(isWeekly, interval, count, until, days.ifEmpty { if (isWeekly) setOf(start.weekday) else Weekday.entries.toSet() }, weekStart)
            }
        }
    }

    /** The dates of [rule] near the imported period, ascending. DTSTART always is the first one (§3.8.5.3). */
    private fun dates(rule: Rule, first: LocalDateTime, zone: CalendarContext): List<LocalDate> {
        val start = first.date
        // Sources can be a day off the timetable's zone.
        val window = LocalDateRange(period.start.adding(days = -1), period.end.adding(days = 1))
        val result = ArrayList<LocalDate>()
        if (start in window) result += start
        if (start < period.start) isCut = true
        var count = 1
        fun offset(day: Weekday) = Math.floorMod(day.rawValue - rule.weekStart.rawValue, 7)
        val offsets = if (rule.isWeekly) rule.days.map(::offset).sorted() else listOf(0)
        var base = if (rule.isWeekly) start.adding(days = -offset(start.weekday)) else start
        while (true) {
            for (offset in offsets) {
                countSteps(1)
                val date = base.adding(days = offset)
                if (date <= start || date.weekday !in rule.days) continue
                if (rule.count != null && count >= rule.count) return result
                if (rule.until is ICSValue.Day) {
                    if (date > rule.until.date) return result
                } else if (rule.until != null && date >= window.start && zone.date(date, first.time) > instant(rule.until, zone)!!) {
                    return result
                }
                if (date > window.end) {
                    isCut = true
                    return result
                }
                count += 1
                if (date in window) result += date
            }
            // A rule whose day never comes ("DAILY;INTERVAL=7;BYDAY=TU" from a Monday) ends here.
            if (base > window.end) return result
            base = base.adding(days = rule.interval * if (rule.isWeekly) 7 else 1)
        }
    }

    // Time zones

    /** The zone a TZID names; the timetable's own (and a notice) when nobody knows it. */
    private fun zone(name: String): CalendarContext {
        if (name !in zones) zones[name] = timeZone(name, file.zoneLocations[name])?.let { CalendarContext(it, Weekday.monday) }
        zones[name]?.let { return it }
        hasUnknownZone = true
        return target
    }

    // Text

    private fun title(summary: String): Pair<String, LessonType?> = titles.getOrPut(summary) { splitTitle(clean(summary), languages) }

    companion object {
        private val utc = CalendarContext(ZoneOffset.UTC, Weekday.monday)

        /** Zone names Foundation knows and `java.time` does not, with the same offsets ("EST" has no daylight saving there). */
        private val abbreviations = mapOf(
            "EST" to "America/Panama", "MST" to "America/Phoenix", "HST" to "Pacific/Honolulu", "PST" to "America/Los_Angeles",
            "CST" to "America/Chicago", "IST" to "Asia/Kolkata",
        )

        fun timeZone(name: String, location: String?): ZoneId? {
            (WindowsTimeZones.identifiers[name.lowercase()] ?: abbreviations[name])?.let { return sk.simondev.tabula.core.calendar.timeZone(it) }
            // "/freeassociation.sourceforge.net/Europe/Prague", "/mozilla.org/20050126_1/America/Argentina/Ushuaia"
            val parts = name.take(200).parts('/')
            for (length in listOf(parts.size, 3, 2)) {
                if (length !in 1..minOf(3, maxOf(1, parts.size))) continue
                sk.simondev.tabula.core.calendar.timeZone(parts.takeLast(length).joinToString("/"))?.let { return it }
            }
            return if (location == null || location == name) null else timeZone(location, null)
        }

        /** One line within the share limits. NFC, so that equal names are one subject, as Swift strings compare. */
        fun clean(text: String): String = shortened(Normalizer.normalize(words(text), Normalizer.Form.NFC))

        /** [clean] that keeps the form of accents as written, as Swift does: school sync hashes these texts into IDs. */
        fun cleanAsWritten(text: String): String = shortened(words(text))

        private fun words(text: String) = ShareText.sanitize(text, ShareLimits.maxNotesLength).text.collapsed()

        private fun shortened(text: String) = ShareText.sanitize(text, ShareLimits.maxNameLength).text.trimSpaces()

        /**
         * Takes the lesson type out of a title: "Physics (Lecture)", "Lecture: Physics", "Fyzika - cvičenie", "VL Analysis",
         * "Physics Lab". A word that merely starts a name ("Labor Economics", "Seminar Skills") stays.
         */
        fun splitTitle(title: String, languages: List<String>): Pair<String, LessonType?> {
            fun type(text: String, bracketed: Boolean = false) = ImportVocabulary.lessonType(text.trimSpaces(), bracketed, languages)
            fun result(from: Int, until: Int, type: LessonType): Pair<String, LessonType?> {
                val rest = title.removeRange(from, until).parts(' ').joinToString(" ").trim { it in " -–—:,;|/•·_" }
                return rest.ifEmpty { title } to type
            }
            var open = -1
            title.forEachIndexed { index, c ->
                if (c in "([") open = index
                if (c in ")]" && open >= 0) {
                    val found = if (open + 1 < index) type(title.substring(open + 1, index), bracketed = true) else null
                    if (found != null) return result(open, index + 1, found)
                    open = -1
                }
            }
            // Parts between separators; a hyphen only separates beside a space ("E-Lab" is one word).
            var start = 0
            for (index in 0..title.length) {
                val isEnd = index == title.length
                val isSeparator = isEnd || title[index] in ":,;|/•·_–—" ||
                    title[index] == '-' && (title.getOrNull(index - 1) == ' ' || title.getOrNull(index + 1) == ' ')
                if (!isSeparator) continue
                val next = if (isEnd) index else index + 1
                if (start > 0 || !isEnd) type(title.substring(start, index))?.let { return result(start, next, it) }
                start = next
            }
            val words = title.parts(' ')
            if (words.size > 1) {
                fun isCode(word: String) = word.characterCount <= 4 && word.characters().all { it[0].isUpperCase() }
                val last = words.last()
                val first = words.first()
                if (last.characterCount > 2 || isCode(last)) type(last)?.let { return result(title.lastIndexOf(last), title.lastIndexOf(last) + last.length, it) }
                if (isCode(first)) type(first)?.let { return result(title.indexOf(first), title.indexOf(first) + first.length, it) }
            }
            return title to type(title)
        }
    }
}
