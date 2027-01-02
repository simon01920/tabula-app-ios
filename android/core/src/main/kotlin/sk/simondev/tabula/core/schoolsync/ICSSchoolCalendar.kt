package sk.simondev.tabula.core.schoolsync

import java.time.ZoneId
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

// A calendar file as a `SchoolSnapshot` (SCHOOL_SYNC_MAIS §1): the general part, used by MAIS exports and by refreshing calendar
// links. ICSImport's reader and expansion find the dated occurrences (repeats, exceptions, time zones); here they become weekly
// lessons with date ranges. A week without the lesson ends its range (the snapshot has no "No school" breaks), so the lessons
// resolve to exactly the file's occurrences. IDs come from the content, never from the UID, which is new in every export.

/** The text of one event that says what it is (already unescaped). */
data class ICSEventText(
    val summary: String, val description: String = "", val location: String = "",
    /** CATEGORIES, comma-separated. */
    val categories: String = "",
)

/** What an event is. `exam != null` makes every date of it an exam instead of a lesson. */
data class ICSEventInfo(
    val subject: String,
    /** The subject's code at the school ("2619611"); it identifies the subject when given. */
    val code: String? = null,
    val lessonType: LessonType? = null,
    /** The groups the event is for; empty = everybody. */
    val groups: List<String> = emptyList(),
    val teacher: String? = null,
    val room: String? = null,
    val building: String? = null,
    val exam: ExamKind? = null,
    /** The exam's title ("Priebežný test 2"); the subject's name when null. */
    val examTitle: String? = null,
) {
    companion object {
        /**
         * Any calendar: subject and type from SUMMARY as the calendar import reads them (else the type from CATEGORIES), the room
         * from LOCATION, a group ("2. skupina") or a teacher ("Ing. …") from DESCRIPTION when it is clearly one, an exam when
         * SUMMARY or CATEGORIES says so as a whole word.
         */
        fun standard(text: ICSEventText, languages: List<String>): ICSEventInfo? {
            val title = ICSExpansion.cleanAsWritten(text.summary)
            val (subject, type) = ICSExpansion.splitTitle(title, languages)
            if (subject.isEmpty()) return null
            val exam = ICSSchoolText.examKind(text.summary) ?: ICSSchoolText.examKind(text.categories)
            return ICSEventInfo(
                subject, lessonType = type ?: text.categories.parts(',').firstNotNullOfOrNull { ImportVocabulary.lessonType(it, bracketed = false, languages) },
                groups = listOfNotNull(ICSSchoolText.group(text.description)), teacher = ICSSchoolText.teacher(text.description),
                room = ICSExpansion.cleanAsWritten(text.location).ifEmpty { null }, exam = exam, examTitle = if (exam == null) null else title,
            )
        }
    }
}

/** A snapshot made from a calendar file, with what was left out. */
data class ICSSchoolCalendarResult(
    val snapshot: SchoolSnapshot,
    /** Notices of the calendar import (left-out events, converted time zones, cut periods). */
    val notices: List<ICSImportNotice>,
    /** Events of other groups than the chosen one. */
    val otherGroups: Int,
    /**
     * **Pass this as `SchoolSyncPlanner.plan(previous = …)`** (calendar links and MAIS; EduPage has no such result and passes its own
     * last snapshot): the `previous` given to `snapshot`, or, on a phone without one, [snapshot] with the lessons recognised in
     * `database` in place of the file's. The planner then treats the first sync of a second phone as a refresh: stored runs the file
     * now splits differently end yesterday or go, instead of staying beside the new ones. Null = nothing known.
     */
    val plannerPrevious: SchoolSnapshot? = null,
) {
    /** No lesson and no exam: apply nothing and keep the previous snapshot. */
    val isEmpty: Boolean get() = snapshot.timetable == null && snapshot.exams == null

    /** Everything to show, in order. */
    val texts: List<LocalizedText>
        get() = notices.map { it.text } +
            if (otherGroups > 0) listOf(LocalizedText(ICSSchoolCalendar.otherGroupsKey, listOf(LocalizedArgument.Integer(otherGroups)))) else emptyList()
}

/** A read calendar file: pick a group from [groups], then make the snapshot. */
class ICSSchoolCalendar internal constructor(
    internal val file: ICSFile,
    internal val infos: List<ICSEventInfo?>,
    /** Every group named in the file, in natural order ("2. skupina" before "10. skupina"). */
    val groups: List<String>,
) {
    /** Events in the file. */
    val eventCount: Int get() = file.events.size

    /**
     * The snapshot for [group] (null = every event). Events for everybody are always in. [timeZone] is the zone of floating times and
     * of the result; [today] fixes the imported period (`ICSImport.period`). Throws [ICSImportError].
     *
     * [window]: the dates a feed covers when it holds only part of the timetable ("today and the next 14 days", one term); lessons and
     * exams outside it are never deleted by the planner, and a lesson that left it keeps its earlier weeks. Null = the file is the
     * whole timetable: whatever left it is gone.
     *
     * A calendar without any lesson or exam (holidays, an empty window) gives a snapshot with `timetable` and `exams` null: it changes
     * nothing, and the caller keeps its previous snapshot ([ICSSchoolCalendarResult.isEmpty]).
     *
     * [previous]: the last snapshot of this feed. A run that continues one of its lessons (same slot, overlapping or adjacent dates)
     * keeps that lesson's external ID, so neither a moving window nor a dropped week renames a lesson (and loses the user's notes on
     * it). Pass it on every refresh.
     *
     * [database]: without a saved [previous] (a second phone, a reinstall) the lessons the timetable already has are recognised by
     * their derived IDs and used in its place, so they are not shown twice. **Pass it whenever [previous] is null**, the first connect
     * included (this phone cannot know whether another one connected the feed already): left out, every lesson another phone made is
     * added a second time beside it. Then plan with the result's `plannerPrevious`, not [previous].
     */
    fun snapshot(
        source: String, scope: String, name: String, group: String?, timeZone: ZoneId, today: LocalDate, window: LocalDateRange? = null,
        previous: SchoolSnapshot? = null, database: TabulaDatabase? = null,
    ): ICSSchoolCalendarResult {
        // Each kept event's SUMMARY becomes the index of its info, so the expansion keeps what tells lessons apart.
        val kept = ArrayList<ICSEvent>()
        val keys = ArrayList<ICSEventInfo>()
        val keyIndex = HashMap<ICSEventInfo, Int>()
        val titles = HashMap<String, Pair<String, LessonType?>>()
        var otherGroups = 0
        for ((event, found) in file.events.zip(infos)) {
            if (found == null) {
                kept += event.named("")
                continue
            }
            if (group != null && found.groups.isNotEmpty() && group !in found.groups) {
                otherGroups += 1
                continue
            }
            val info = found.copy(groups = emptyList())
            val summary = keyIndex.getOrPut(info) { keys += info; keys.size - 1 }.toString()
            titles[summary] = summary to null
            kept += event.named(summary)
        }
        val expansion = ICSExpansion(file.with(kept), timeZone, ICSImport.period(today), emptyList(), titles)
        expansion.run()
        if (expansion.occurrences.isEmpty()) return ICSSchoolCalendarResult(SchoolSnapshot(source, scope, name), expansion.notices, otherGroups)

        val known = previous?.timetable?.lessons ?: database?.let {
            val slots = HashSet<String>()
            for (occurrence in expansion.occurrences) {
                val info = keys[occurrence.subject.toInt()]
                if (info.exam == null) {
                    // Swift compares text by its characters: another spelling of an accent ("ň", "n" + "ˇ") is the same place.
                    slots += nfc(
                        slotKey(subjectID(info), info.lessonType, occurrence.date.weekday, occurrence.start, occurrence.end, info.room, info.building),
                    )
                }
            }
            recovered(it, source, scope, keys.map(::subjectID), slots)
        }.orEmpty()
        val isRefreshing = previous != null || known.isNotEmpty()
        val slots = HashMap<Slot, MutableList<LocalDate>>()
        val exams = HashMap<String, SchoolExam>()
        // In file order (the key index), so two exams sharing an ID keep the first one's kind every run.
        for (occurrence in expansion.occurrences.sortedWith(compareBy({ it.subject.toInt() }, { it.date }, { it.start }, { it.end }))) {
            val key = occurrence.subject.toInt()
            val info = keys[key]
            if (info.exam != null) {
                val id = listOf(
                    subjectID(info), occurrence.date.isoString, occurrence.start.isoString, occurrence.end.isoString, info.examTitle.orEmpty(),
                ).joinToString("|")
                val notes = listOfNotNull("${occurrence.start.isoString}–${occurrence.end.isoString}", info.room, info.building)
                exams.getOrPut(id) { SchoolExam(id, subjectID(info), info.examTitle ?: info.subject, info.exam, occurrence.date, notes.joinToString(" · ")) }
            } else if (!isRefreshing || occurrence.date >= today) {
                // On a refresh the past is frozen (SCHOOL_SYNC §2): runs are built from today on, so a week dropped from the past can
                // neither split a run nor turn a weekly lesson into an A/B one.
                slots.getOrPut(Slot(key, occurrence.date.weekday, occurrence.start, occurrence.end)) { ArrayList() } += occurrence.date
            }
        }

        val storedAnchor = database?.let { cycleAnchor(it, source, scope) }
        val (lessons, cycle) = lessons(slots, keys, known, today, anchor = previous?.timetable?.weekCycle?.anchorDate ?: storedAnchor)
        val subjects = LinkedHashMap<String, SchoolSubject>()
        for (info in keys.sortedWith(comparing<ICSEventInfo> { it.subject }.thenByCanonical { it.code.orEmpty() })) {
            subjects.getOrPut(subjectID(info)) { SchoolSubject(subjectID(info), info.subject) }
        }
        val used = lessons.mapTo(HashSet()) { it.subjectID } + exams.values.mapNotNull { it.subjectID }
        val snapshot = SchoolSnapshot(
            source, scope, name,
            subjects.values.filter { it.externalID in used }.sortedWith(comparing<SchoolSubject> { it.name }.thenByCanonical { it.externalID }),
            // Only exams in the file (an exam window): the lessons were not read, so they stay as they are.
            timetable = if (lessons.isEmpty()) null
            else SchoolTimetable(emptyList(), Weekday.workweek + lessons.map { it.weekday }, cycle, lessons, window),
            // No exam in the file: not read (an empty part would ask the user about a "suspicious" answer every time).
            exams = if (exams.isEmpty()) null
            else SchoolPart(exams.values.sortedWith(compareBy<SchoolExam> { it.date }.thenByCanonical { it.externalID }), window),
        )
        // What the stored timetable already has: its lessons, days and cycle (so a cycle found now is written).
        val storedID = SchoolSyncPlanner.timetableID(source, scope)
        val recognised = snapshot.copy(
            timetable = snapshot.timetable?.copy(
                lessons = known, days = database?.timetables?.firstOrNull { it.id == storedID }?.enabledDays ?: snapshot.timetable.days,
                weekCycle = storedAnchor?.let { SchoolWeekCycle(2, null, it, 1) },
            ),
        )
        return ICSSchoolCalendarResult(snapshot, expansion.notices, otherGroups, previous ?: recognised.takeIf { known.isNotEmpty() })
    }

    private data class Slot(val key: Int, val weekday: Weekday, val start: LocalTime, val end: LocalTime)

    companion object {
        internal const val otherGroupsKey = "schoolSync.calendar.notice.otherGroups"
        val allL10nKeys: List<String> get() = listOf(otherGroupsKey)

        /** Reads [data]; [describe] says what each event is (null = not readable, counted as such). Throws [ICSImportError]. */
        fun read(data: ByteArray, describe: (ICSEventText) -> ICSEventInfo?): ICSSchoolCalendar {
            val file = ICSReader.read(data)
            val infos = file.events.map { describe(ICSEventText(it.summary, it.description, it.location, it.categories)) }
            return ICSSchoolCalendar(file, infos, naturallySorted(infos.flatMapTo(HashSet()) { it?.groups.orEmpty() }))
        }

        /** Group names with numbers compared as numbers, ignoring case. */
        internal fun naturallySorted(names: Set<String>): List<String> =
            names.sortedWith { a, b -> compareNumeric(a, b, ignoreCase = true).let { if (it == 0) compareCanonical(a, b) else it } }

        private fun <T> comparing(selector: (T) -> String): Comparator<T> = Comparator { a, b -> compareCanonical(selector(a), selector(b)) }

        // Lessons

        private val endings = listOf("") + (2..6).map { "#$it" }
        private val generations = listOf("", "|again", "|again|again")

        /**
         * The lessons of this feed's timetable in [database], with the external IDs they were made from: each candidate (slot, "ab",
         * first date, "#2"…, "|again" generations) is hashed and compared with the lesson's ID. The first date is the lesson's start
         * or up to 8 turns (7 or 14 days) before or after it: a run keeps its ID when the file drops its first weeks or adds weeks
         * before them. Only lessons in one of [slots] (the file's) are tried. A lesson the user changed in room, building or time is
         * not found (it stays; the feed's run is then added next to it), nor one whose start moved more than 8 turns.
         */
        internal fun recovered(database: TabulaDatabase, source: String, scope: String, subjects: List<String>, slots: Set<String>): List<SchoolLesson> {
            val timetableID = SchoolSyncPlanner.timetableID(source, scope)
            val subjectByID = subjects.toSet().associateBy { SchoolSyncPlanner.id<Subject>("subject", it, source, scope) }
            val turns = listOf(0) + (1..8).flatMap { listOf(it, -it) }
            return database.lessons.filter { !it.isDeleted && it.timetableID == timetableID }.mapNotNull { lesson ->
                val subject = subjectByID[lesson.subjectID] ?: return@mapNotNull null
                val time = lesson.slot as? LessonSlot.Time ?: return@mapNotNull null
                val range = (lesson.validity as? LessonValidity.Range)?.range ?: return@mapNotNull null
                val weekday = (lesson.occurrence.day as? DayKey.Weekday)?.weekday ?: return@mapNotNull null
                val slot = slotKey(subject, lesson.lessonType, weekday, time.start, time.end, lesson.room, lesson.building)
                if (nfc(slot) !in slots) return@mapNotNull null
                val isWeekly = lesson.occurrence.cycleWeeks == null
                val step = if (isWeekly) 7 else 14
                val external = turns.asSequence().map { slot + "|" + (if (isWeekly) "" else "ab") + range.start.adding(days = -step * it).isoString }
                    .flatMap { base -> endings.map { base + it } }
                    .firstOrNull { external -> generations.any { SchoolSyncPlanner.id<Lesson>("lesson", external + it, source, scope) == lesson.id } }
                    ?: return@mapNotNull null
                SchoolLesson(
                    external, subject, weekday, lesson.occurrence.cycleWeeks, start = time.start, end = time.end, validity = range, room = lesson.room,
                    building = lesson.building, teacher = lesson.teacher, lessonType = lesson.lessonType,
                )
            }.sortedWith(comparing { it.externalID })
        }

        /** Week 1 of the stored timetable's A/B cycle, so a second phone counts the same weeks. */
        internal fun cycleAnchor(database: TabulaDatabase, source: String, scope: String): LocalDate? {
            val id = SchoolSyncPlanner.timetableID(source, scope)
            val rotation = database.timetables.firstOrNull { it.id == id && !it.isDeleted }?.rotation as? RotationScheme.WeekCycle
            return (rotation?.cycle?.anchor as? WeekCycleAnchor.ReferenceWeek)?.takeIf { it.cycleWeek == 1 }?.date
        }

        internal fun slotKey(
            subject: String, type: LessonType?, weekday: Weekday, start: LocalTime?, end: LocalTime?, room: String?, building: String?,
        ): String = listOf(
            subject, type?.rawValue.orEmpty(), weekday.rawValue.toString(), start?.isoString.orEmpty(), end?.isoString.orEmpty(), room.orEmpty(),
            building.orEmpty(),
        ).joinToString("|")

        private fun slotKey(lesson: SchoolLesson) =
            slotKey(lesson.subjectID, lesson.lessonType, lesson.weekday, lesson.start, lesson.end, lesson.room, lesson.building)

        internal fun subjectID(info: ICSEventInfo): String = info.code?.let { "code:$it" } ?: ("name:" + ImportText.fold(info.subject))

        private class Pair3(val reachesToday: Int, val overlap: Int, val end: LocalDate, val old: String, val index: Int)

        /**
         * Weekly lessons that resolve to exactly the dates of each slot: a run of every week, or of every second week (A/B, at least
         * three dates), ends where a week is missing. Week 1 of the cycle is the week of the first lesson.
         *
         * The ID is the slot (subject, type, weekday, times, place) and the run's first date, so a lesson that moves or is renamed is a
         * new one (the old one leaves). A run that continues a lesson of [previous] (the same slot, dates overlapping or within one
         * step) keeps that lesson's ID instead: IDs never depend on where a window starts. When a dropped week split it, the ID goes to
         * the run that reaches today, else to the run in the past (the planner keeps the past and adds no past-only lesson), else to the
         * future run it overlaps most.
         * [anchor]: week 1 of an A/B cycle found earlier, so the cycle does not move with a window (else the week of the first lesson).
         */
        private fun lessons(
            slots: Map<Slot, List<LocalDate>>, keys: List<ICSEventInfo>, previous: List<SchoolLesson>, today: LocalDate, anchor: LocalDate?,
        ): Pair<List<SchoolLesson>, SchoolWeekCycle?> {
            val first = slots.values.flatten().minOrNull() ?: return emptyList<SchoolLesson>() to null
            val monday = anchor ?: first.adding(days = -(first.weekday.rawValue - 1))
            fun cycleWeek(date: LocalDate) = Math.floorMod(monday.days(to = date) / 7, 2) + 1

            val found = ArrayList<SchoolLesson>()
            var isAlternating = false
            for ((slot, dates) in slots) {
                val info = keys[slot.key]
                val remaining = dates.toHashSet()
                for (date in dates.sorted()) {
                    if (date !in remaining) continue
                    fun chain(step: Int): List<LocalDate> =
                        generateSequence(date) { last -> last.adding(days = step).takeIf { it != last && it in remaining } }.toList()
                    val weekly = chain(7)
                    val alternate = chain(14)
                    val alternates = alternate.size > weekly.size && alternate.size >= 3
                    val run = if (alternates) alternate else weekly
                    remaining -= run.toSet()
                    isAlternating = isAlternating || alternates
                    val lesson = SchoolLesson(
                        "", subjectID(info), slot.weekday, if (alternates) setOf(cycleWeek(date)) else null, start = slot.start, end = slot.end,
                        validity = LocalDateRange(date, run.last()), room = info.room, building = info.building, teacher = info.teacher,
                        lessonType = info.lessonType,
                    )
                    // Every second week is another lesson than every week (the past of one must not turn into the other).
                    found += lesson.copy(externalID = slotKey(lesson) + "|" + (if (alternates) "ab" else "") + date.isoString)
                }
            }
            // Lessons that differ only in the teacher share an ID: the later ones get "#2", "#3".
            val seen = HashMap<String, Int>()
            val carried = found.sortedWith(comparing<SchoolLesson> { it.externalID }.thenByCanonical { it.teacher.orEmpty() }.thenBy { it.validity!!.end })
                .mapTo(ArrayList()) { lesson ->
                    val count = seen.merge(lesson.externalID, 1, Int::plus)!!
                    if (count > 1) lesson.copy(externalID = "${lesson.externalID}#$count") else lesson
                }
            // Continuations keep the ID they had: the best pairs of a lesson of `previous` and a run of the same slot go first.
            val bySlot = carried.indices.groupBy { nfc(slotKey(carried[it])) }
            val taken = HashSet<String>()
            val carriedIndices = HashSet<Int>()
            val pairs = ArrayList<Pair3>()
            for (old in previous) {
                val had = old.validity ?: continue
                val step = if (old.cycleWeeks == null) 7 else 14
                for (index in bySlot[nfc(slotKey(old))].orEmpty()) {
                    val lesson = carried[index]
                    val range = lesson.validity!!
                    if (lesson.cycleWeeks != old.cycleWeeks || range.start.adding(days = -step) > had.end || had.start.adding(days = -step) > range.end) continue
                    // A lesson that already took place continues only into a run that goes on from today (the planner joins the two; a
                    // later run would make the weeks between show the lesson).
                    if (had.start < today && range.start >= today.adding(days = step)) continue
                    val overlap = maxOf(range.start, had.start).days(to = minOf(range.end, had.end))
                    pairs += Pair3(if (range.start < today) 1 else 0, overlap, range.end, old.externalID, index)
                }
            }
            val best = compareByDescending<Pair3> { it.reachesToday }.thenByDescending { it.overlap }.thenByDescending { it.end }
                .thenByCanonical { it.old }.thenBy { it.index }
            for (pair in pairs.sortedWith(best)) {
                if (pair.old in taken || pair.index in carriedIndices) continue
                carried[pair.index] = carried[pair.index].copy(externalID = pair.old)
                taken += pair.old
                carriedIndices += pair.index
            }
            // A fresh ID never takes one of `previous`: the planner would read that as the old lesson going on.
            val used = previous.mapTo(HashSet()) { it.externalID }
            for (index in carried.indices) {
                if (index in carriedIndices) continue
                val base = carried[index].externalID
                var id = base
                var counter = 2
                while (id in used) id = "$base#${counter++}"
                carried[index] = carried[index].copy(externalID = id)
                used += id
            }
            val sorted = carried.sortedWith(
                compareBy<SchoolLesson>({ it.weekday }, { it.start }, { it.end }, { it.validity!!.start }).thenByCanonical { it.externalID },
            )
            // A cycle found once stays: dropping it would make the past A/B lessons show every week.
            return sorted to if (isAlternating || anchor != null) SchoolWeekCycle(2, null, monday, 1) else null
        }
    }
}

/** Small readers of event text shared by the calendar formats. */
internal object ICSSchoolText {
    private val groupNames = setOf("skupina", "sk", "group", "gruppe", "grupa", "csoport", "kruzok")

    /** "2. skupina", "skupina 2", "Group B", "1 sk." → the text as written; anything else → null. */
    fun group(text: String): String? {
        val line = ICSExpansion.cleanAsWritten(text)
        val words = ImportText.fold(line).split(' ', '.').filter { it.isNotEmpty() }
        if (words.size != 2 || '\n' in text) return null
        fun isNumber(word: String) = word.characterCount in 1..3 && word.characters().all { isNumber(it.codePointAt(0)) }
        fun isLabel(word: String) = word.characterCount in 1..4 && word.characters().all { c -> c.codePointAt(0).let { isLetter(it) || isNumber(it) } }
        return line.takeIf { isNumber(words[0]) && words[1] in groupNames || words[0] in groupNames && isLabel(words[1]) }
    }

    /** One short line that starts with an academic title ("Ing. Jana Nováková, PhD.") → that line. */
    fun teacher(text: String): String? {
        val line = ICSExpansion.cleanAsWritten(text)
        val words = line.parts(' ')
        val isTeacher = words.size in 2..8 && line.characterCount <= 80 && '\n' !in text && ';' !in line &&
            ImportText.fold(words[0]).trim { it in ".," } in ImportVocabulary.teacherTitles
        return line.takeIf { isTeacher }
    }

    private val examKinds = listOf(
        ExamKind.quiz to setOf("kviz", "quiz"), ExamKind.midterm to setOf("midterm"), ExamKind.test to setOf("test", "pisomka", "previerka"),
        ExamKind.oral to setOf("kolokvium", "colloquium"),
        ExamKind.final to setOf("skuska", "zkouska", "exam", "examen", "prufung", "egzamin", "vizsga"),
    )

    /** The exam kind a text names as a whole word ("Priebežný test 2", "Skúška"); null when it names none. */
    fun examKind(text: String): ExamKind? {
        val words = ImportText.fold(text).partsWhere { !isLetter(it) }
        return examKinds.firstOrNull { (_, names) -> words.any { it in names } }?.first
    }

    private class Suggestion(val kind: ExamKind, words: String, unspaced: String = "") {
        val words = words.parts(' ').mapTo(HashSet(), ImportText::fold)
        /** Japanese and Chinese, written without spaces: found anywhere in the text. */
        val unspaced = unspaced.parts(' ').map(ImportText::fold)
    }

    private val suggestions = listOf(
        Suggestion(ExamKind.quiz, "kartkówka interro", "小テスト 测验 小测"),
        Suggestion(ExamKind.midterm, "partiel", "中間試験 期中考试 期中考試"),
        Suggestion(
            ExamKind.test,
            "zápočet písemka sprawdzian zaliczenie kolokwium zárthelyi dolgozat klassenarbeit залік контрольна тест контролни kontrolni", "テスト",
        ),
        Suggestion(ExamKind.oral, "colocviu колоквијум kolokvijum"),
        Suggestion(ExamKind.written, "klausur"),
        Suggestion(ExamKind.final, "examination іспит екзамен испит ispit", "試験 考试 考試 期末"),
    )

    /**
     * [examKind], else more words of the app's languages that only **suggest** an exam in the calendar import's preview (the student confirms
     * each, STUDENT_TOOLS.md §4.1); a calendar link files exams by itself and keeps [examKind]'s list.
     */
    fun suggestedExamKind(text: String): ExamKind? {
        examKind(text)?.let { return it }
        val folded = ImportText.fold(text)
        val words = folded.partsWhere { !isLetter(it) }
        return suggestions.firstOrNull { item -> words.any { it in item.words } || item.unspaced.any { it in folded } }?.kind
    }
}
