package sk.simondev.tabula.core.schoolsync

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.support.*

// What a school system said, in Tabula's terms (docs/specs/SCHOOL_SYNC.md §2). No school system is named here: EduPage, MAIS and AIS
// each map their answers to this. Every item has an `externalID`, stable at that system, which `SchoolSyncPlanner` turns into a
// derived entity ID. A null part means "not asked or not allowed" and changes nothing; an empty list means "there are none".

/** One answer of a school system, ready for [SchoolSyncPlanner]. Also kept on the device as the `previous` of the next refresh. */
data class SchoolSnapshot(
    /** The system, e.g. "edupage". Part of every derived ID. */
    val source: String,
    /** School plus class or pupil, e.g. "school-a|class:-25". Part of every derived ID. */
    val scope: String,
    /** Name of a timetable created from it (cleaned name text). */
    val name: String,
    /** Every subject an item below refers to, in display order. */
    val subjects: List<SchoolSubject> = emptyList(),
    /** The weekly timetable. */
    val timetable: SchoolTimetable? = null,
    /** One-day changes; `range` is required (the days that were read). */
    val changes: SchoolPart<SchoolChange>? = null,
    val grades: SchoolPart<SchoolGrade>? = null,
    val tasks: SchoolPart<SchoolTask>? = null,
    val exams: SchoolPart<SchoolExam>? = null,
    /** Format of this value (the device-local connection file stores it). */
    val version: Int = currentVersion,
    /**
     * The school's last version of items that left the answer ([keepingUnread] fills it). Only a baseline for the planner when such an item comes
     * back: never applied, counted or shown. null in snapshots saved before 2027-01-02 (the fallback then).
     */
    val departed: SchoolDeparted? = null,
) : JSONEncodable {
    /**
     * **Store this as the next `previous`, never the bare answer.** This answer with what it did not read taken from [previous] (same source and
     * scope): a null part is [previous]'s, and items of a read part dated on days it did not read (outside its `range` or `dates`) stay,
     * together with the subjects those items use. So the planner still knows them: one the user deleted stays deleted and one the school
     * withdrew is removed at the next read that covers it. The timetable is kept whole when not read; a read one is taken as it is (its window
     * holds every lesson the planner may still change: the past is frozen).
     */
    fun keepingUnread(previous: SchoolSnapshot?): SchoolSnapshot {
        if (previous == null || previous.source != source || previous.scope != scope) return this
        fun <Item : JSONEncodable> keeping(new: SchoolPart<Item>?, old: SchoolPart<Item>?, id: (Item) -> String, date: (Item) -> LocalDate?): SchoolPart<Item>? {
            if (new == null || old == null) return new ?: old
            val ids = new.items.mapTo(HashSet(), id)
            return new.copy(items = new.items + old.items.filter { item -> id(item) !in ids && date(item)?.let { !new.covers(it) } == true })
        }
        val result = copy(
            timetable = timetable ?: previous.timetable, changes = keeping(changes, previous.changes, { it.externalID }, { it.date }),
            grades = keeping(grades, previous.grades, { it.externalID }, { it.date }), tasks = keeping(tasks, previous.tasks, { it.externalID }, { it.due }),
            exams = keeping(exams, previous.exams, { it.externalID }, { it.date }),
        )
        val used = HashSet<String?>()
        result.timetable?.lessons?.mapTo(used) { it.subjectID }
        result.changes?.items?.mapTo(used) { it.subjectID }
        result.grades?.items?.mapTo(used) { it.subjectID }
        result.tasks?.items?.mapTo(used) { it.subjectID }
        result.exams?.items?.mapTo(used) { it.subjectID }
        // Credits not read this time (a term not read, an unreadable cell) stay as the last answer had them.
        val credits = HashMap<String, SubjectCredits>()
        for (subject in previous.subjects) subject.credits?.let { credits.putIfAbsent(subject.externalID, it) }
        val whole = result.addingSubjects(previous.subjects.filter { it.externalID in used })
        val kept = whole.copy(subjects = whole.subjects.map { if (it.credits == null) it.copy(credits = credits[it.externalID]) else it })
        return kept.copy(departed = SchoolDeparted.of(previous, now = kept))
    }

    /** Adds subjects not in the list yet (by `externalID`), e.g. those of grades read after the timetable. */
    fun addingSubjects(more: List<SchoolSubject>): SchoolSnapshot {
        val known = subjects.mapTo(HashSet()) { it.externalID }
        return copy(subjects = subjects + more.filter { known.add(it.externalID) })
    }

    /** Without the scope, which can hold a student number, and without results. */
    override fun toString(): String = "SchoolSnapshot($source, ${subjects.size} subjects, ${timetable?.lessons?.size ?: 0} lessons)"

    override fun toJSON() = jsonObject(
        "version" to version, "source" to source, "scope" to scope, "name" to name, "subjects" to subjects, "timetable" to timetable,
        "changes" to changes, "grades" to grades, "tasks" to tasks, "exams" to exams, "departed" to departed,
    )

    companion object : JSONDecodable<SchoolSnapshot> {
        const val currentVersion = 1

        override fun fromJSON(json: JSONValue) = SchoolSnapshot(
            json.need("source", Decode.string), json.need("scope", Decode.string), json.need("name", Decode.string),
            json.need("subjects", Decode.list(SchoolSubject)), json.opt("timetable", SchoolTimetable),
            json.opt("changes", SchoolPart.json(SchoolChange)), json.opt("grades", SchoolPart.json(SchoolGrade)),
            json.opt("tasks", SchoolPart.json(SchoolTask)), json.opt("exams", SchoolPart.json(SchoolExam)), json.need("version", Decode.int),
            json.opt("departed", SchoolDeparted),
        )
    }
}

/**
 * Per part, the school's last version of items that left the answer, newest departure last (SCHOOL_SYNC §2, "An item that comes back"). When one
 * returns, the planner merges against it as if it were in `previous`: a field follows the school exactly when the school changed it. Bounded: a
 * record whose own date lies more than [maxAgeDays] before the lower median of the dates its part knows goes, and at most [maxPerPart] stay (the
 * earliest departures go first). Kept in the device-local connection file only. A lesson that left a window feed and started before the window is
 * remembered cut like the planner cut it (to the day before the window): that end is the sync's, so it follows the school when the lesson returns.
 */
data class SchoolDeparted(
    val subjects: List<SchoolSubject> = emptyList(),
    val lessons: List<SchoolLesson> = emptyList(),
    val changes: List<SchoolChange> = emptyList(),
    val grades: List<SchoolGrade> = emptyList(),
    val tasks: List<SchoolTask> = emptyList(),
    val exams: List<SchoolExam> = emptyList(),
) : JSONEncodable {
    override fun toString(): String = "SchoolDeparted(${subjects.size} subjects, ${lessons.size} lessons)"

    override fun toJSON() = jsonObject(
        "subjects" to subjects, "lessons" to lessons, "changes" to changes, "grades" to grades, "tasks" to tasks, "exams" to exams,
    )

    companion object : JSONDecodable<SchoolDeparted> {
        const val maxAgeDays = 400
        const val maxPerPart = 2000

        /** What [now] (the next `previous`) no longer has of [previous] and its remembered records; null when nothing. */
        internal fun of(previous: SchoolSnapshot, now: SchoolSnapshot): SchoolDeparted? {
            fun <Item> remember(kept: List<Item>?, left: List<Item>?, present: List<Item>?, id: (Item) -> String, date: (Item) -> LocalDate?): List<Item> {
                val here = present.orEmpty().mapTo(HashSet(), id)
                val seen = HashSet<String>()
                // The latest version of each, at its latest departure; one back in the answer is no longer remembered.
                val list = (kept.orEmpty() + left.orEmpty()).asReversed().filter { id(it) !in here && seen.add(id(it)) }.asReversed()
                // The reference is the lower median of the dates the part knows (answer and records), not the newest: one item dated 2100 or 1970
                // moves it by one rank at most, so it cannot make the other records go (the snapshot carries no clock).
                val dates = (present.orEmpty() + list).mapNotNull(date).sorted()
                val limit = if (dates.isEmpty()) null else dates[(dates.size - 1) / 2].adding(days = -maxAgeDays)
                return list.filter { item -> limit == null || date(item)?.let { it >= limit } ?: true }.takeLast(maxPerPart)
            }
            val old = previous.departed
            // The planner's window rule (SchoolSyncPlanner `lessons()`): a lesson that left the window and started before it ends the day before the
            // window; remembered so, that cut is not taken for the school's dates when the lesson comes back.
            val window = now.timetable?.range
            val left = previous.timetable?.lessons?.map { lesson ->
                val had = lesson.validity
                if (window == null || had == null || had.start >= window.start || had.end < window.start) lesson
                else lesson.copy(validity = LocalDateRange(had.start, window.start.adding(days = -1)))
            }
            return SchoolDeparted(
                remember(old?.subjects, previous.subjects, now.subjects, { it.externalID }, { null }),
                remember(old?.lessons, left, now.timetable?.lessons, { it.externalID }, { it.validity?.end }),
                remember(old?.changes, previous.changes?.items, now.changes?.items, { it.externalID }, { it.date }),
                remember(old?.grades, previous.grades?.items, now.grades?.items, { it.externalID }, { it.date }),
                remember(old?.tasks, previous.tasks?.items, now.tasks?.items, { it.externalID }, { it.due }),
                remember(old?.exams, previous.exams?.items, now.exams?.items, { it.externalID }, { it.date }),
            ).takeIf { it != SchoolDeparted() }
        }

        override fun fromJSON(json: JSONValue) = SchoolDeparted(
            json.need("subjects", Decode.list(SchoolSubject)), json.need("lessons", Decode.list(SchoolLesson)),
            json.need("changes", Decode.list(SchoolChange)), json.need("grades", Decode.list(SchoolGrade)),
            json.need("tasks", Decode.list(SchoolTask)), json.need("exams", Decode.list(SchoolExam)),
        )
    }
}

/**
 * A list that was read, and the dates it covers: `range == null` = everything the system has. Items outside [range] that are
 * missing from a later answer were simply not asked for, so they are never deleted.
 */
data class SchoolPart<Item : JSONEncodable>(
    val items: List<Item>,
    val range: LocalDateRange? = null,
    /** The days inside [range] that were really read (a day the school did not publish keeps its earlier items); null = all. */
    val dates: Set<LocalDate>? = null,
) : JSONEncodable {
    /** The day was read. */
    internal fun covers(day: LocalDate): Boolean = (range == null || day in range) && (dates == null || day in dates)

    override fun toJSON() = jsonObject("items" to items, "range" to range, "dates" to dates)

    companion object {
        fun <Item : JSONEncodable> json(item: JSONDecodable<Item>) = JSONDecodable { json ->
            SchoolPart(
                json.need("items", Decode.list(item)), json.opt("range", LocalDateRange),
                json.opt("dates", Decode.list(LocalDate))?.toSet(),
            )
        }
    }
}

data class SchoolSubject(
    val externalID: String, val name: String, val shortName: String? = null,
    /** The course's credits and whether the student earned them; null = not read (changes nothing, SCHOOL_SYNC §2). */
    val credits: SubjectCredits? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject("externalID" to externalID, "name" to name, "shortName" to shortName, "credits" to credits)

    companion object : JSONDecodable<SchoolSubject> {
        override fun fromJSON(json: JSONValue) = SchoolSubject(
            json.need("externalID", Decode.string), json.need("name", Decode.string), json.opt("shortName", Decode.string),
            json.opt("credits", SubjectCredits),
        )
    }
}

/**
 * The weekly timetable: bell periods, school days, an optional week cycle and the lessons. With [periods] empty the timetable is
 * free-form (lessons at their own times, no bell schedule); otherwise it uses a bell schedule of these periods.
 */
data class SchoolTimetable(
    /** Ascending, not overlapping. */
    val periods: List<SchoolPeriod>,
    val days: Set<Weekday>,
    val weekCycle: SchoolWeekCycle? = null,
    val lessons: List<SchoolLesson>,
    /**
     * The dates a feed of a window covers (null = the whole timetable). A lesson that left the feed is kept when its dates lie
     * outside, shortened to the days before when it started earlier, and deleted only when it lay inside.
     */
    val range: LocalDateRange? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject("periods" to periods, "days" to days, "weekCycle" to weekCycle, "lessons" to lessons, "range" to range)

    companion object : JSONDecodable<SchoolTimetable> {
        override fun fromJSON(json: JSONValue) = SchoolTimetable(
            json.need("periods", Decode.list(SchoolPeriod)), json.need("days", Decode.set(Weekday)), json.opt("weekCycle", SchoolWeekCycle),
            json.need("lessons", Decode.list(SchoolLesson)), json.opt("range", LocalDateRange),
        )
    }
}

data class SchoolPeriod(
    val externalID: String,
    /** What the school calls it ("0", "1."), null = numbered by the app. */
    val label: String?,
    val start: LocalTime,
    val end: LocalTime,
) : JSONEncodable {
    override fun toJSON() = jsonObject("externalID" to externalID, "label" to label, "start" to start, "end" to end)

    companion object : JSONDecodable<SchoolPeriod> {
        override fun fromJSON(json: JSONValue) = SchoolPeriod(
            json.need("externalID", Decode.string), json.opt("label", Decode.string), json.need("start", LocalTime), json.need("end", LocalTime),
        )
    }
}

/**
 * A cycle of 2…6 weeks. By default the week containing [anchorDate] is [anchorWeek] and weeks count on continuously
 * (`WeekCycleAnchor.ReferenceWeek`). With [isoWeekParityOffset] the cycle follows the printed calendar week number instead
 * (`WeekCycleAnchor.IsoWeekParity`, policy `strict`): cycle week = (ISO week − 1 + offset) mod length + 1, so after a 53-week
 * year (2026) W53 and W01 are the same week; [anchorDate] and [anchorWeek] are then unused.
 */
data class SchoolWeekCycle(
    val length: Int,
    val labels: List<String>?,
    val anchorDate: LocalDate,
    val anchorWeek: Int,
    val isoWeekParityOffset: Int? = null,
) : JSONEncodable {
    /** A cycle by the printed ISO week number (odd/even weeks for length 2). */
    constructor(length: Int, labels: List<String>?, isoWeekParityOffset: Int) : this(length, labels, LocalDate.earliest, 1, isoWeekParityOffset)

    /** The model's anchor. */
    val anchor: WeekCycleAnchor
        get() = isoWeekParityOffset?.let { WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, it) }
            ?: WeekCycleAnchor.ReferenceWeek(anchorDate, anchorWeek)

    override fun toJSON() = jsonObject(
        "length" to length, "labels" to labels, "anchorDate" to anchorDate, "anchorWeek" to anchorWeek, "isoWeekParityOffset" to isoWeekParityOffset,
    )

    companion object : JSONDecodable<SchoolWeekCycle> {
        override fun fromJSON(json: JSONValue) = SchoolWeekCycle(
            json.need("length", Decode.int), json.opt("labels", Decode.list(Decode.string)), json.need("anchorDate", LocalDate),
            json.need("anchorWeek", Decode.int), json.opt("isoWeekParityOffset", Decode.int),
        )
    }
}

/**
 * A weekly lesson in a bell period ([periodID], [span]) or at its own times ([start], [end]): exactly one of the two forms, else
 * the planner leaves it out.
 */
data class SchoolLesson(
    val externalID: String,
    val subjectID: String,
    val weekday: Weekday,
    /** 1-based weeks of `SchoolTimetable.weekCycle`; null = every week. */
    val cycleWeeks: Set<Int>? = null,
    val periodID: String? = null,
    /** Consecutive periods, ≥ 1 (period form only). */
    val span: Int = 1,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    /** Only on these dates (block teaching, part of a term); null = always. */
    val validity: LocalDateRange? = null,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val lessonType: LessonType? = null,
    /** Which part of the class it is for (e.g. sorted group names); not stored, only used to find a lesson that merely moved. */
    val groups: String? = null,
    /** The school's online-lesson link (ПС-Розклад); the planner stores it only through `OnlineLessonLink.validated`. Not part of any ID. */
    val link: String? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "externalID" to externalID, "subjectID" to subjectID, "weekday" to weekday, "cycleWeeks" to cycleWeeks, "periodID" to periodID,
        "span" to span, "start" to start, "end" to end, "validity" to validity, "room" to room, "building" to building, "teacher" to teacher,
        "lessonType" to lessonType, "groups" to groups, "link" to link,
    )

    companion object : JSONDecodable<SchoolLesson> {
        override fun fromJSON(json: JSONValue) = SchoolLesson(
            json.need("externalID", Decode.string), json.need("subjectID", Decode.string), json.need("weekday", Weekday),
            json.opt("cycleWeeks", Decode.set(Decode.int)), json.opt("periodID", Decode.string), json.need("span", Decode.int),
            json.opt("start", LocalTime), json.opt("end", LocalTime), json.opt("validity", LocalDateRange), json.opt("room", Decode.string),
            json.opt("building", Decode.string), json.opt("teacher", Decode.string), json.opt("lessonType", LessonType),
            json.opt("groups", Decode.string), json.opt("link", Decode.string),
        )
    }
}

/**
 * A change on one date. [lessonID] names the weekly lesson for `cancel` and `modify`; for `modify` a non-null field is the new
 * value (an empty room, building or teacher clears it; [periodID] or [start]+[end] moves it); `add` needs [subjectID] and a slot in
 * one of the two forms of [SchoolLesson]; `cancelDay` may carry a [note].
 */
data class SchoolChange(
    val externalID: String,
    val date: LocalDate,
    val kind: Kind,
    val lessonID: String? = null,
    val subjectID: String? = null,
    val periodID: String? = null,
    val span: Int? = null,
    val start: LocalTime? = null,
    val end: LocalTime? = null,
    val room: String? = null,
    val building: String? = null,
    val teacher: String? = null,
    val note: String? = null,
) : JSONEncodable {
    enum class Kind { cancel, modify, add, cancelDay }

    override fun toJSON() = jsonObject(
        "externalID" to externalID, "date" to date, "kind" to kind, "lessonID" to lessonID, "subjectID" to subjectID, "periodID" to periodID,
        "span" to span, "start" to start, "end" to end, "room" to room, "building" to building, "teacher" to teacher, "note" to note,
    )

    companion object : JSONDecodable<SchoolChange> {
        override fun fromJSON(json: JSONValue) = SchoolChange(
            json.need("externalID", Decode.string), json.need("date", LocalDate), json.need("kind", Decode.enumeration<Kind>()),
            json.opt("lessonID", Decode.string), json.opt("subjectID", Decode.string), json.opt("periodID", Decode.string),
            json.opt("span", Decode.int), json.opt("start", LocalTime), json.opt("end", LocalTime), json.opt("room", Decode.string),
            json.opt("building", Decode.string), json.opt("teacher", Decode.string), json.opt("note", Decode.string),
        )
    }
}

/** A grade in hundredths (`Grade`'s scale rules). */
data class SchoolGrade(
    val externalID: String,
    val subjectID: String,
    val title: String,
    val valueHundredths: Int,
    val weightHundredths: Int = 100,
    val date: LocalDate,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "externalID" to externalID, "subjectID" to subjectID, "title" to title, "valueHundredths" to valueHundredths,
        "weightHundredths" to weightHundredths, "date" to date,
    )

    companion object : JSONDecodable<SchoolGrade> {
        override fun fromJSON(json: JSONValue) = SchoolGrade(
            json.need("externalID", Decode.string), json.need("subjectID", Decode.string), json.need("title", Decode.string),
            json.need("valueHundredths", Decode.int), json.need("weightHundredths", Decode.int), json.need("date", LocalDate),
        )
    }
}

/** Homework or an assignment (`TaskKind.homework` / `.assignment`). */
data class SchoolTask(
    val externalID: String,
    val subjectID: String?,
    val title: String,
    val kind: TaskKind,
    val due: LocalDate?,
    val notes: String? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "externalID" to externalID, "subjectID" to subjectID, "title" to title, "kind" to kind, "due" to due, "notes" to notes,
    )

    companion object : JSONDecodable<SchoolTask> {
        override fun fromJSON(json: JSONValue) = SchoolTask(
            json.need("externalID", Decode.string), json.opt("subjectID", Decode.string), json.need("title", Decode.string),
            json.need("kind", TaskKind), json.opt("due", LocalDate), json.opt("notes", Decode.string),
        )
    }
}

data class SchoolExam(
    val externalID: String,
    val subjectID: String?,
    val title: String,
    val kind: ExamKind,
    val date: LocalDate,
    val notes: String? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "externalID" to externalID, "subjectID" to subjectID, "title" to title, "kind" to kind, "date" to date, "notes" to notes,
    )

    companion object : JSONDecodable<SchoolExam> {
        override fun fromJSON(json: JSONValue) = SchoolExam(
            json.need("externalID", Decode.string), json.opt("subjectID", Decode.string), json.need("title", Decode.string),
            json.need("kind", ExamKind), json.need("date", LocalDate), json.opt("notes", Decode.string),
        )
    }
}
