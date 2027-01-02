package sk.simondev.tabula.core.rozklad

import java.time.Instant
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.imports.ImportVocabulary
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/**
 * Dated lessons of one group as a `SchoolSnapshot` and the plan for the database (SCHOOL_SYNC_ROZKLAD §3, §4). **The app layer uses only
 * [plan]**: it fixes today once, in Kyiv, for both the stored snapshot it hands the planner and the planner itself, and takes the dates from
 * the request.
 */
object RozkladTimetable {
    /** Part of every derived ID. */
    const val source = "psrozklad"
    const val noTimeKey = "rozklad.notice.noTime"
    const val borrowedTimesKey = "rozklad.notice.borrowedTimes"
    const val leftOutKey = "rozklad.notice.leftOut"
    const val noLessonsInPeriodKey = "rozklad.status.noLessons"
    const val notAffiliatedKey = "rozklad.notAffiliated"
    val allL10nKeys: List<String>
        get() = RozkladError.allCases.map { it.l10nKey } + listOf(noTimeKey, borrowedTimesKey, leftOutKey, noLessonsInPeriodKey, notAffiliatedKey)

    /**
     * What the user chose: the group by ID (the request and the scope) and by name (checked against every answer), and the subgroup or stream
     * texts (`RozkladLesson.group`) they do not attend.
     */
    data class Selection(val groupID: String, val groupName: String, val hiddenGroups: Set<String> = emptySet()) : JSONEncodable {
        constructor(group: RozkladGroup) : this(group.id, group.name)

        override fun toJSON() = jsonObject("groupID" to groupID, "groupName" to groupName, "hiddenGroups" to hiddenGroups)

        companion object : JSONDecodable<Selection> {
            /** A stored selection is checked like an answer: an ID that is not an ID, or an empty name, does not load (choose again). */
            override fun fromJSON(json: JSONValue): Selection {
                val selection = Selection(
                    json.need("groupID", Decode.string), json.need("groupName", Decode.string), json.opt("hiddenGroups", Decode.set(Decode.string)).orEmpty(),
                )
                if (!RozkladRequest.isGroupID(selection.groupID) || RozkladLesson.clean(selection.groupName) != selection.groupName ||
                    selection.hiddenGroups.size > 500
                ) throw DecodingError("not a group")
                return selection
            }
        }
    }

    /** What was left out or filled in, counted for the preview. */
    data class LeftOut(
        /**
         * Lessons without a real time ("00:00-00:00") that no lesson of the same date and pair number gives one, and lessons whose own times are
         * no lesson ("23:00-01:00"): the snapshot has no all-day lesson, so they are not shown.
         */
        val noTime: Int = 0,
        /** Lessons without a real time that took the time of the same pair on the same date. */
        val borrowedTimes: Int = 0,
        /** Rows without a subject or readable date. */
        val unreadable: Int = 0,
        /** Rows dated outside the asked dates (a server that ignores them): not read, no notice. */
        val outsideRange: Int = 0,
        /** Cancelled by the university: kept and shown as cancelled. */
        val cancelled: Int = 0,
        /** Of a subgroup or stream the user hides. */
        val hidden: Int = 0,
    ) {
        /** The notices to show, in order. */
        val texts: List<LocalizedText>
            get() = listOf(noTimeKey to noTime, borrowedTimesKey to borrowedTimes, leftOutKey to unreadable).filter { it.second > 0 }
                .map { (key, count) -> LocalizedText(key, listOf(LocalizedArgument.Integer(count))) }
    }

    /** The result of [plan]. */
    data class Sync(
        /** Apply this (it may be empty). */
        val plan: SchoolSyncPlan,
        /** Store this once the plan is applied, with the selection and the university. */
        val snapshot: SchoolSnapshot,
        val leftOut: LeftOut,
        /** Today at the university, the day this plan was made for. */
        val today: LocalDate,
        /**
         * No lesson from today on in the asked dates, and none stored there (holidays): nothing was written; show [noLessonsInPeriodKey] as the
         * status and keep refreshing as usual. On a first connect the planner asks instead.
         */
        val noLessonsInPeriod: Boolean,
    )

    /**
     * A programming error of the caller: [plan] got a request that was not built for the selection's group, or for the university and group of
     * the stored snapshot. Nothing was written; never shown to the user as a school's answer.
     */
    sealed class Misuse : Exception(null, null, false, false) {
        data object RequestDoesNotMatch : Misuse() { private fun readResolve(): Any = RequestDoesNotMatch }
    }

    /** Numbers as numbers, any case; names equal in that ("підгр. 1", "Підгр. 01") by their characters, so the order never changes. */
    private val byGroupText = Comparator<String> { a, b -> compareNumeric(a, b, ignoreCase = true) }.thenByCanonical { it }

    /** The subgroup and stream texts of an answer, sorted (what the user may hide). */
    fun groupTexts(lessons: RozkladLessons): List<String> = lessons.lessons.mapNotNull { it.group }.distinctBy(::nfc).sortedWith(byGroupText)

    private fun scope(university: RozkladUniversity, selection: Selection) = university.key + "|group:" + selection.groupID

    /**
     * **The one entry point.** [answer] is the answer to [request] (a `RozkladRequest.lessons`; a group-list request is `Unreadable`), [stored]
     * the snapshot stored after the last applied plan (null on a first connect), [now] the moment of the refresh: today is counted in Kyiv
     * (`RozkladRequest.today`), whatever the phone's zone.
     *
     * Throws `RozkladError.GroupRenamed` (the answer names another group: nothing is written, ask) or the planner's `SchoolSyncError`
     * (`suspiciousAnswer`, `noLessons` on a first connect, …; `confirmed = true` applies anyway), or [Misuse] when [request] was not built for
     * `selection.groupID` and the stored snapshot's university.
     */
    fun plan(
        stored: SchoolSnapshot?, answer: RozkladLessons, request: RozkladRequest, selection: Selection, now: Instant, database: TabulaDatabase,
        timetableID: EntityID<Timetable>, confirmed: Boolean = false,
    ): Sync {
        val range = request.range ?: throw RozkladError.Unreadable
        if (request.groupID != selection.groupID || stored != null && (stored.source != source || stored.scope != scope(request.university, selection))) {
            throw Misuse.RequestDoesNotMatch
        }
        val today = RozkladRequest.today(at = now)
        val (current, leftOut) = snapshot(request.university, selection, answer, range, today, stored)
        fun hasUpcoming(snapshot: SchoolSnapshot) = snapshot.timetable?.lessons.orEmpty().any { (it.validity?.end ?: today) >= today }
        if (stored != null && !hasUpcoming(stored) && !hasUpcoming(current)) return Sync(SchoolSyncPlan(), stored, leftOut, today, noLessonsInPeriod = true)
        val plan = SchoolSyncPlanner.plan(stored, current, database, timetableID, confirmed, today)
        return Sync(plan, current.keepingUnread(stored), leftOut, today, noLessonsInPeriod = false)
    }

    /**
     * The snapshot of [answer], the answer to a request for [range]. Throws `GroupRenamed` when the answer names another group than the selection.
     *
     * [previous]: the stored snapshot. Its lessons from [today] on that lie outside [range] were not asked for, so they are kept as they were (a
     * refresh of other weeks never deletes them).
     *
     * A cancelled lesson stays a lesson, with a `cancel` change on its date (the user's notes stay on it). An empty answer gives a timetable
     * without lessons (inside [range]).
     */
    internal fun snapshot(
        university: RozkladUniversity, selection: Selection, answer: RozkladLessons, range: LocalDateRange, today: LocalDate, previous: SchoolSnapshot? = null,
    ): Pair<SchoolSnapshot, LeftOut> {
        answer.`object`?.let { if (ImportText.fold(it) != ImportText.fold(selection.groupName)) throw RozkladError.GroupRenamed }
        // The one time each pair number has on each date in the answer's timed whole-pair lessons, when they all agree there.
        val bells = answer.lessons.filter { it.half == null && it.number != null && it.start != null && it.end != null }
            .groupBy({ it.date to it.number }) { it.start!! to it.end!! }.mapValues { it.value.distinct().singleOrNull() }
        val hiddenGroups = selection.hiddenGroups.mapTo(HashSet(), ::nfc)
        var leftOut = LeftOut(unreadable = answer.unreadable)
        val subjects = HashMap<String, SchoolSubject>()
        val lessons = ArrayList<SchoolLesson>()
        val cancels = ArrayList<SchoolChange>()
        val seen = HashMap<String, Int>()
        for (lesson in answer.lessons) {
            if (lesson.subject == null) {
                leftOut = leftOut.copy(unreadable = leftOut.unreadable + 1)
                continue
            }
            if (lesson.date !in range) {
                leftOut = leftOut.copy(outsideRange = leftOut.outsideRange + 1)
                continue
            }
            if (lesson.group != null && nfc(lesson.group) in hiddenGroups) {
                leftOut = leftOut.copy(hidden = leftOut.hidden + 1)
                continue
            }
            val own = if (lesson.start != null && lesson.end != null) lesson.start to lesson.end else null
            val borrowed = if (own == null && !lesson.badTime && lesson.half == null && lesson.number != null) bells[lesson.date to lesson.number] else null
            if (borrowed != null) leftOut = leftOut.copy(borrowedTimes = leftOut.borrowedTimes + 1)
            val times = own ?: borrowed
            if (times == null) {
                leftOut = leftOut.copy(noTime = leftOut.noTime + 1)
                continue
            }
            val (start, end) = times
            val subjectID = "name:" + ImportText.fold(lesson.subject)
            // Spellings that fold alike ("Вища математика", "вища математика"): the same one whatever the server's order.
            val known = subjects[subjectID]
            if (known == null || compareCanonical(lesson.subject, known.name) < 0) subjects[subjectID] = SchoolSubject(subjectID, lesson.subject)
            val slot = lesson.number?.let { "n$it" } ?: "${start.isoString}-${end.isoString}"
            val content = listOf(lesson.date.isoString, slot, lesson.half.orEmpty(), subjectID, lesson.kind.orEmpty(), lesson.group.orEmpty()).joinToString("|")
            // Rows that differ only in teacher or room (two teachers of one lab): "#2", "#3" by their place in the answer, so a substitution on
            // one of them never swaps the two.
            val count = seen.merge(nfc(content), 1, Int::plus)!!
            val id = if (count > 1) "$content#$count" else content
            lessons += SchoolLesson(
                id, subjectID, lesson.date.weekday, start = start, end = end, validity = LocalDateRange(lesson.date, lesson.date), room = lesson.room,
                teacher = lesson.teacher, lessonType = lesson.kind?.let(::lessonType), groups = lesson.group, link = lesson.link,
            )
            if (lesson.cancelled) {
                leftOut = leftOut.copy(cancelled = leftOut.cancelled + 1)
                cancels += SchoolChange("${lesson.date.isoString}|$id", lesson.date, SchoolChange.Kind.cancel, lessonID = id)
            }
        }
        val scope = scope(university, selection)
        // Weeks not asked for keep what the last answer had there.
        val kept = previous?.takeIf { it.source == source && it.scope == scope }?.timetable?.lessons.orEmpty().filter { lesson ->
            val day = lesson.validity?.start
            day != null && lesson.start != null && day >= today && day !in range
        }
        lessons += kept
        val keptSubjects = kept.mapTo(HashSet()) { it.subjectID }
        val snapshot = SchoolSnapshot(
            source, scope, selection.groupName, subjects.values.sortedWith(Comparator<SchoolSubject> { a, b -> compareCanonical(a.name, b.name) }.thenByCanonical { it.externalID }),
            SchoolTimetable(
                emptyList(), Weekday.workweek + lessons.map { it.weekday },
                lessons = lessons.sortedWith(compareBy<SchoolLesson>({ it.validity!!.start }, { it.start!! }).thenByCanonical { it.externalID }), range = range,
            ),
            SchoolPart(cancels.sortedWith(compareBy<SchoolChange> { it.date }.thenByCanonical { it.externalID }), range = range),
        )
        return snapshot.addingSubjects(previous?.subjects.orEmpty().filter { it.externalID in keptSubjects }) to leftOut
    }

    /** The kinds Ukrainian servers abbreviate (research ua.md §9), else a full word the import knows, else the server's text. */
    internal fun lessonType(text: String): LessonType = when (ImportText.fold(text).trim('.', ' ')) {
        "л", "лк", "лек" -> LessonType.lecture
        "лаб", "лб" -> LessonType.lab
        "пр", "пз", "прс", "прак" -> LessonType.tutorial
        "сем" -> LessonType.seminar
        else -> ImportVocabulary.lessonType(text, bracketed = false, languages = listOf("uk")) ?: LessonType(text)
    }
}
