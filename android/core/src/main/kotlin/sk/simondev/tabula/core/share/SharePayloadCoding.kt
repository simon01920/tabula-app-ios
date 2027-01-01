package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue

// Wire coding of the share DTOs (docs/specs/SHARE_FORMAT.md §4). Rules:
// - short keys, sorted by `TabulaJSON`; null optionals, empty optional lists and default values are omitted;
// - sets are written as ascending arrays; a set written with a repeated element is rejected (`Duplicate`);
// - "exactly one of" key groups (lesson day, slot, validity, colour name, symbol) are rejected when violated
//   (`MalformedPayload`);
// - unknown keys are ignored (forward compatibility within `v` = 1).

/** A decoded JSON object that knows where it stands in the payload, so every error names its path ("l[3].w"). */
internal class WireReader(json: JSONValue, private val path: String) {
    private val members = (json as? JSONValue.Object)?.members ?: throw ShareError.MalformedPayload(path)

    fun path(key: String): String = if (path.isEmpty()) key else "$path.$key"
    fun malformed(key: String): Nothing = throw ShareError.MalformedPayload(path(key))

    fun <T : Any> opt(key: String, type: JSONDecodable<T>): T? =
        members[key].takeIf { it != JSONValue.Null }?.let { decode(it, type, path(key)) }

    fun <T : Any> need(key: String, type: JSONDecodable<T>): T = opt(key, type) ?: malformed(key)

    fun <T> optObject(key: String, read: (WireReader) -> T): T? =
        members[key].takeIf { it != JSONValue.Null }?.let { read(WireReader(it, path(key))) }

    fun <T> needObject(key: String, read: (WireReader) -> T): T = optObject(key, read) ?: malformed(key)

    private fun <T> optList(key: String, read: (JSONValue, String) -> T): List<T>? {
        val member = members[key].takeIf { it != JSONValue.Null } ?: return null
        val items = (member as? JSONValue.Array)?.items ?: malformed(key)
        return items.mapIndexed { index, item -> read(item, "${path(key)}[$index]") }
    }

    fun <T> optObjects(key: String, read: (WireReader) -> T): List<T>? = optList(key) { item, path -> read(WireReader(item, path)) }
    fun <T> objects(key: String, read: (WireReader) -> T): List<T> = optObjects(key, read).orEmpty()
    fun optStrings(key: String): List<String>? = optList(key) { item, path -> decode(item, Decode.string, path) }

    fun <T> set(key: String, type: JSONDecodable<T>): Set<T>? {
        val list = optList(key) { item, path -> decode(item, type, path) } ?: return null
        return list.toSet().also { if (it.size != list.size) throw ShareError.Duplicate(path(key)) }
    }

    private fun <T> decode(json: JSONValue, type: JSONDecodable<T>, path: String): T = try {
        type.fromJSON(json)
    } catch (_: DecodingError) {
        throw ShareError.MalformedPayload(path)
    }

    companion object {
        /** Swift's `Int` is 64-bit: a larger number still decodes, and validation refuses it like any value out of range. */
        val int = JSONDecodable { Decode.long.fromJSON(it).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt() }
    }
}

private val int = WireReader.int
private val text = Decode.string

private fun <T> list(items: List<T>, write: (T) -> JSONValue): JSONValue.Array? =
    if (items.isEmpty()) null else JSONValue.Array(items.map(write))
private fun <T> T.unless(default: T): T? = takeIf { it != default }

// Root

internal fun SharePayloadV1.wire() = jsonObject(
    "v" to SharePayloadV1.version, "t" to timetable.wire(), "s" to list(subjects) { it.wire() },
    "b" to list(bellSchedules) { it.wire() }, "l" to list(lessons) { it.wire() }, "r" to list(terms) { it.wire() },
    "h" to list(breaks) { it.wire() },
    "k" to if (includesTasks) JSONValue.Array(tasks.map { it.wire() }) else null,
    "x" to if (includesTasks) JSONValue.Array(exams.map { it.wire() }) else null,
)

internal fun readPayload(json: JSONValue): SharePayloadV1 {
    val c = WireReader(json, "")
    val version = c.need("v", int)
    if (version > SharePayloadV1.version) throw ShareError.NewerVersion(version)
    if (version < SharePayloadV1.version) throw ShareError.UnsupportedVersion
    val payload = SharePayloadV1(
        c.needObject("t", ::readTimetable), c.objects("s", ::readSubject), c.objects("b", ::readBellSchedule),
        c.objects("l", ::readLesson), c.objects("r", ::readTerm), c.objects("h", ::readBreak),
    )
    val tasks = c.optObjects("k", ::readTask)
    val exams = c.optObjects("x", ::readExam)
    return payload.copy(includesTasks = tasks != null || exams != null, tasks = tasks.orEmpty(), exams = exams.orEmpty())
}

// Timetable

private fun ShareTimetable.wire() = jsonObject(
    "n" to name, "e" to emoji, "d" to enabledDays, "ro" to rotation.unless(RotationScheme.None)?.wire(),
    "ws" to rotationWeekStart.unless(Weekday.monday), "ts" to timeStructure.wire(), "fv" to fieldVisibility.ifEmpty { null },
    "dv" to defaultView, "de" to density, "pp" to palettePackID,
)

private fun readTimetable(c: WireReader) = ShareTimetable(
    name = c.need("n", text),
    emoji = c.opt("e", text),
    enabledDays = c.set("d", Weekday).orEmpty(),
    rotation = c.optObject("ro", ::readRotation) ?: RotationScheme.None,
    rotationWeekStart = c.opt("ws", Weekday) ?: Weekday.monday,
    timeStructure = c.needObject("ts", ::readTimeStructure),
    fieldVisibility = c.set("fv", LessonField).orEmpty(),
    defaultView = c.need("dv", TimetableViewKind),
    density = c.need("de", Density),
    palettePackID = c.opt("pp", PalettePackID),
)

private fun RotationScheme.wire(): JSONValue = when (this) {
    RotationScheme.None -> jsonObject("k" to "n")
    is RotationScheme.WeekCycle -> jsonObject(
        "k" to "w", "n" to cycle.length, "lb" to cycle.labels,
        "a" to when (val anchor = cycle.anchor) {
            is WeekCycleAnchor.IsoWeekParity -> jsonObject("k" to "iso", "p" to anchor.policy, "o" to anchor.offset)
            is WeekCycleAnchor.ReferenceWeek -> jsonObject("k" to "ref", "d" to anchor.date, "w" to anchor.cycleWeek)
        },
    )
    is RotationScheme.DayCycle -> jsonObject(
        "k" to "d", "n" to cycle.length, "d" to cycle.anchorDate, "i" to cycle.anchorIndex, "sd" to cycle.schoolDays,
        "sb" to cycle.skipsBreaks, "lb" to cycle.labels,
    )
}

private fun readRotation(c: WireReader): RotationScheme = when (c.need("k", text)) {
    "n" -> RotationScheme.None
    "w" -> {
        val anchor = c.needObject("a") { a ->
            when (a.need("k", text)) {
                "iso" -> WeekCycleAnchor.IsoWeekParity(a.need("p", ISOWeekParityPolicy), a.opt("o", int) ?: 0)
                "ref" -> WeekCycleAnchor.ReferenceWeek(a.need("d", LocalDate), a.need("w", int))
                else -> a.malformed("k")
            }
        }
        RotationScheme.WeekCycle(WeekCycle(c.need("n", int), anchor, c.optStrings("lb")))
    }
    "d" -> RotationScheme.DayCycle(DayCycle(
        c.need("n", int), c.need("d", LocalDate), c.need("i", int), c.set("sd", Weekday).orEmpty(), c.need("sb", Decode.bool),
        c.optStrings("lb"),
    ))
    else -> c.malformed("k")
}

private fun ShareTimeStructure.wire(): JSONValue = when (this) {
    is ShareTimeStructure.BellSchedule ->
        jsonObject("k" to "b", "d" to defaultIndex, "w" to perWeekday.mapKeys { it.key.rawValue.toString() }.ifEmpty { null })
    is ShareTimeStructure.FreeForm -> jsonObject("k" to "f", "m" to defaultDurationMinutes)
}

private fun readTimeStructure(c: WireReader): ShareTimeStructure = when (c.need("k", text)) {
    "b" -> {
        val perWeekday = c.opt("w", Decode.map(int)).orEmpty().mapKeys { (key, _) ->
            // Canonical keys only: "1"…"7".
            key.singleOrNull()?.let { Weekday.of(it - '0') } ?: throw ShareError.InvalidValue(c.path("w"))
        }
        ShareTimeStructure.BellSchedule(c.need("d", int), perWeekday)
    }
    "f" -> ShareTimeStructure.FreeForm(c.need("m", int))
    else -> c.malformed("k")
}

// Subjects and bell schedules

private fun ShareSubject.wire() = jsonObject(
    "n" to name, "sn" to shortName, "c" to color, "ck" to (colorName as? TextValue.Key)?.value,
    "cl" to (colorName as? TextValue.Literal)?.value, "se" to (symbol as? SubjectSymbol.Emoji)?.value,
    "si" to (symbol as? SubjectSymbol.SystemImage)?.value, "r" to defaultRoom, "bd" to defaultBuilding, "te" to defaultTeacher,
    "no" to notes, "o" to sortIndex, "cr" to creditsHundredths,
)

private fun readSubject(c: WireReader): ShareSubject {
    val name = c.need("n", text)
    val shortName = c.opt("sn", text)
    val color = c.need("c", ColorValue)
    val key = c.opt("ck", text)
    val literal = c.opt("cl", text)
    if (key != null && literal != null) c.malformed("ck")
    val emoji = c.opt("se", text)
    val image = c.opt("si", text)
    if (emoji != null && image != null) c.malformed("se")
    return ShareSubject(
        name, shortName, color, key?.let(TextValue::Key) ?: literal?.let(TextValue::Literal),
        emoji?.let(SubjectSymbol::Emoji) ?: image?.let(SubjectSymbol::SystemImage),
        c.opt("r", text), c.opt("bd", text), c.opt("te", text), c.opt("no", text), c.opt("o", int), c.opt("cr", int),
    )
}

private fun ShareBellSchedule.wire() = jsonObject("n" to name, "p" to list(periods) { it.wire() })
private fun readBellSchedule(c: WireReader) = ShareBellSchedule(c.need("n", text), c.objects("p", ::readPeriod))

private fun SharePeriod.wire() =
    jsonObject("k" to key, "l" to label, "a" to start, "z" to end, "t" to kind.unless(PeriodKind.lesson))
private fun readPeriod(c: WireReader) = SharePeriod(
    c.need("k", int), c.opt("l", text), c.need("a", LocalTime), c.need("z", LocalTime), c.opt("t", PeriodKind) ?: PeriodKind.lesson,
)

// Lessons, terms, breaks

private fun readRange(c: WireReader) = LocalDateRange(c.need("a", LocalDate), c.need("z", LocalDate))

private fun ShareLesson.wire(): JSONValue {
    val period = slot as? ShareLessonSlot.Period
    val time = slot as? ShareLessonSlot.Time
    return jsonObject(
        "s" to subject, "w" to (day as? DayKey.Weekday)?.weekday, "c" to (day as? DayKey.CycleDay)?.index, "cw" to cycleWeeks,
        "p" to period?.key, "n" to period?.span?.unless(1), "a" to time?.start, "z" to time?.end,
        "vt" to (validity as? ShareValidity.Terms)?.terms,
        "vr" to (validity as? ShareValidity.Range)?.let { jsonObject("a" to it.range.start, "z" to it.range.end) },
        "r" to room, "bd" to building, "te" to teacher, "ty" to lessonType, "no" to notes, "br" to bringList.ifEmpty { null },
    )
}

private fun readLesson(c: WireReader): ShareLesson {
    val subject = c.need("s", int)
    val weekday = c.opt("w", Weekday)
    val index = c.opt("c", int)
    if ((weekday == null) == (index == null)) c.malformed("w")
    val cycleWeeks = c.set("cw", int)
    val period = c.opt("p", int)
    val span = c.opt("n", int)
    val start = c.opt("a", LocalTime)
    val end = c.opt("z", LocalTime)
    val slot = when {
        period != null && start == null && end == null -> ShareLessonSlot.Period(period, span ?: 1)
        period == null && start != null && end != null && span == null -> ShareLessonSlot.Time(start, end)
        else -> c.malformed("p")
    }
    val terms = c.set("vt", int)
    val range = c.optObject("vr", ::readRange)
    if (terms != null && range != null) c.malformed("vt")
    return ShareLesson(
        subject, weekday?.let(DayKey::Weekday) ?: DayKey.CycleDay(index!!), cycleWeeks, slot,
        terms?.let(ShareValidity::Terms) ?: range?.let(ShareValidity::Range) ?: ShareValidity.Always,
        c.opt("r", text), c.opt("bd", text), c.opt("te", text), c.opt("ty", LessonType), c.opt("no", text), c.optStrings("br").orEmpty(),
    )
}

private fun ShareTerm.wire() = jsonObject("n" to name, "a" to range.start, "z" to range.end)
private fun readTerm(c: WireReader) = ShareTerm(c.need("n", text), readRange(c))

private fun ShareBreak.wire() =
    jsonObject("n" to name, "a" to range.start, "z" to range.end, "t" to kind.unless(BreakKind.holiday))
private fun readBreak(c: WireReader) = ShareBreak(c.need("n", text), readRange(c), c.opt("t", BreakKind) ?: BreakKind.holiday)

// Tasks and exams

private fun RepeatRule.wire() = jsonObject(
    "f" to frequency, "i" to interval.unless(1), "w" to weekdays.ifEmpty { null }, "u" to until,
)
private fun readRepeat(c: WireReader) = RepeatRule(
    c.need("f", RepeatFrequency), c.opt("i", int) ?: 1, c.set("w", Weekday).orEmpty(), c.opt("u", LocalDate),
)

private fun ShareTask.wire() = jsonObject(
    "n" to title, "t" to kind.unless(TaskKind.homework), "s" to subject, "dd" to due?.date, "dt" to due?.time,
    "ll" to linkedLesson?.let { jsonObject("l" to it.lesson, "d" to it.date) }, "pr" to priority.unless(TaskPriority.normal),
    "no" to notes, "rp" to repeatRule?.wire(), "st" to subtasks.ifEmpty { null },
)

private fun readTask(c: WireReader): ShareTask {
    val title = c.need("n", text)
    val kind = c.opt("t", TaskKind) ?: TaskKind.homework
    val subject = c.opt("s", int)
    val date = c.opt("dd", LocalDate)
    val time = c.opt("dt", LocalTime)
    if (date == null && time != null) c.malformed("dt")
    return ShareTask(
        title, kind, subject, date?.let { if (time != null) TaskDue.DateTime(it, time) else TaskDue.Date(it) },
        c.optObject("ll") { ShareLessonLink(it.need("l", int), it.need("d", LocalDate)) },
        c.opt("pr", Decode.enumeration<TaskPriority>()) ?: TaskPriority.normal, c.opt("no", text), c.optObject("rp", ::readRepeat),
        c.optStrings("st").orEmpty(),
    )
}

private fun ShareExam.wire() = jsonObject(
    "n" to title, "t" to kind.unless(ExamKind.written), "s" to subject, "d" to date, "a" to start, "z" to end, "r" to room,
    "bd" to building, "tp" to topics.ifEmpty { null }, "no" to notes,
)
private fun readExam(c: WireReader) = ShareExam(
    c.need("n", text), c.opt("t", ExamKind) ?: ExamKind.written, c.opt("s", int), c.need("d", LocalDate), c.opt("a", LocalTime),
    c.opt("z", LocalTime), c.opt("r", text), c.opt("bd", text), c.optStrings("tp").orEmpty(), c.opt("no", text),
)
