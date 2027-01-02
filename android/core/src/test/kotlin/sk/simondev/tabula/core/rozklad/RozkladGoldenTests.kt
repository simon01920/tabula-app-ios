package sk.simondev.tabula.core.rozklad

import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.rozklad.RozkladTimetable.Selection
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*

/** `android/golden/rozklad.json` (`run.sh rozklad`): the Swift core's answer to every address, answer and step in it, line by line. */
class RozkladGoldenTests {
    private val sections: Map<String, List<String>> = TabulaJSON.decode(
        Decode.map(Decode.list(Decode.string)), System.getenv("TABULA_ROZKLAD")?.let { File(it).readBytes() } ?: Golden.file("rozklad.json"),
    )
    private val selection = Selection("-1021", "КН-21")
    private val range = LocalDateRange(date("2027-03-17"), date("2027-04-27"))

    private fun line(tag: String, vararg fields: Any?) = Golden.line(tag, *fields)
    private fun flag(value: Boolean) = if (value) "1" else "0"
    private fun given(text: String?) = text?.let { "=$it" }
    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun read(body: () -> List<String>): List<String> = try {
        body()
    } catch (error: RozkladError) {
        listOf("E|" + error.rawValue)
    } catch (error: SchoolSyncError) {
        listOf("E|sync." + error.rawValue)
    } catch (_: DecodingError) {
        listOf("E|decoding")
    } catch (_: RozkladTimetable.Misuse) {
        listOf("E|requestDoesNotMatch")
    }

    /** Compares every section of these kinds; [body] gets the rest of the key. */
    private fun check(vararg kinds: String, body: (kind: String, input: String) -> List<String>) {
        val budget = FailureBudget(if (System.getenv("TABULA_ROZKLAD") == null) 5 else 40)
        val seen = HashSet<String>()
        for ((key, expected) in sections) {
            val kind = key.substringBefore('|')
            if (kind !in kinds) continue
            seen += kind
            val actual = body(kind, key.substringAfter('|'))
            if (actual != expected) {
                val at = expected.indices.firstOrNull { actual.getOrNull(it) != expected[it] } ?: expected.size
                val input = if (kind == "answer") String(Base64.getDecoder().decode(key.substringAfter('|'))) else key
                budget.record("${input.take(2_000)}\n  line $at\n  Swift:  ${expected.getOrNull(at)}\n  Kotlin: ${actual.getOrNull(at)}")
            }
        }
        budget.verify()
        seen shouldBe kinds.toSet()
    }

    private fun json(plan: SchoolSyncPlan): String = Fixture.json(
        jsonObject(
            *listOf(
                "timetables" to plan.timetables, "bellSchedules" to plan.bellSchedules, "subjects" to plan.subjects, "lessons" to plan.lessons,
                "overrides" to plan.overrides, "deletedSubjects" to plan.deletedSubjects, "deletedLessons" to plan.deletedLessons,
                "deletedOverrides" to plan.deletedOverrides,
            ).filter { it.second.isNotEmpty() }.toTypedArray(),
            "counts" to plan.counts.entries.associate { (kind, count) -> kind.name to listOf(count.added, count.changed, count.removed, count.kept) },
        ),
    )

    private fun line(leftOut: RozkladTimetable.LeftOut) =
        line("O", leftOut.noTime, leftOut.borrowedTimes, leftOut.unreadable, leftOut.outsideRange, leftOut.cancelled, leftOut.hidden, leftOut.texts.map { it.toString() })

    private fun lines(lessons: RozkladLessons): List<String> =
        listOf(line("A", given(lessons.`object`), lessons.unreadable, RozkladTimetable.groupTexts(lessons))) + lessons.lessons.map {
            line(
                "L", it.date, it.number, it.start, it.end, given(it.half), given(it.subject), given(it.kind), given(it.teacher), given(it.room), given(it.group),
                given(it.link), it.cancelled, it.badTime,
            )
        }

    private fun lines(bytes: ByteArray): List<String> {
        val answer = RozkladAnswer(bytes)
        return read { RozkladGroup.list(answer).map { line("G", it.id, it.name, it.department) } } + read { lines(RozkladLessons.read(answer)) } + read {
            val request = RozkladRequest.lessons(RozkladUniversity.of("https://rozklad.example:1443/"), "-1021", range)
            val sync = RozkladTimetable.plan(
                null, RozkladLessons.read(answer), request, selection, Fixture.utc("2027-03-24", "10:00"), T.empty, SchoolSyncPlanner.timetableID("x", "y"),
            )
            listOf(line(sync.leftOut), "S|" + Fixture.json(sync.snapshot), "K|" + sha(json(sync.plan)))
        }
    }

    @Test fun addresses() = check("address", "owns", "outcome", "group", "range") { kind, input ->
        val parts = input.split('|', limit = if (kind == "outcome") 3 else 2)
        fun described(university: RozkladUniversity, request: RozkladRequest) = line(
            "Q", request.url, request, request.headers.map { "${it.key}=${it.value}" }, university.owns(request.url), request.range?.start, request.range?.end, request.groupID,
        )
        when (kind) {
            "address" -> read { RozkladUniversity.of(input).let { listOf("K|" + it.key, "J|" + Fixture.json(it)) } }
            "owns", "outcome" -> {
                val university = RozkladUniversity.of(parts[0])
                val request = RozkladRequest.lessons(university, "-1021", range)
                if (kind == "owns") return@check listOf(flag(university.owns(parts[1])) + flag(request.following(RozkladRequest.Outcome.Redirect(parts[1])) != null))
                val location = parts[2].takeIf { it != "-" }?.replace("~", request.url.substringAfter('?'))
                when (val outcome = request.outcome(parts[1].toInt(), location)) {
                    RozkladRequest.Outcome.Answer -> listOf("A")
                    is RozkladRequest.Outcome.Redirect -> listOf(line("R", outcome.url, request.following(outcome)?.url))
                    is RozkladRequest.Outcome.Failure -> listOf("E|" + outcome.error.rawValue)
                }
            }
            else -> {
                val university = RozkladUniversity.of("https://rozklad.example:1443/")
                when {
                    kind == "group" -> listOf(flag(RozkladRequest.isGroupID(input))) + read { listOf(described(university, RozkladRequest.lessons(university, input, range))) }
                    input == "|" -> listOf(described(university, RozkladRequest.groupList(university)))
                    else -> listOf(described(university, RozkladRequest.lessons(university, "7", LocalDateRange(date(parts[0]), date(parts[1])))))
                }
            }
        }
    }

    @Test fun texts() = check("table", "date", "times", "kind", "today", "link", "search", "texts", "university", "selection") { kind, input ->
        when (kind) {
            "table" -> RozkladAnswer.windows1251(ByteArray(256) { it.toByte() }).mapIndexed { byte, char -> line("B", byte, char.code) }
            "date" -> listOf(line("", RozkladLessons.date(input)))
            "times" -> listOf(line("", RozkladLessons.times(input)?.first, RozkladLessons.times(input)?.second, RozkladLessons.isBadTime(input)))
            "kind" -> listOf(RozkladTimetable.lessonType(input).rawValue)
            "today" -> RozkladRequest.today(Instant.ofEpochMilli(input.toLong())).let { today -> listOf(line("T", today, RozkladRequest.defaultRange(today).start, RozkladRequest.defaultRange(today).end)) }
            "link" -> listOf(line("", given(OnlineLessonLink.validated(input)), given(OnlineLessonLink.host(input))))
            "search" -> listOf(line("F", RozkladGroup.search(searched, input).map { it.id }))
            "texts" -> RozkladTimetable.groupTexts(
                RozkladLessons(null, Decode.list(Decode.string).fromJSON(TabulaJSON.parse(input.toByteArray())).map { RozkladLesson(range.start, group = it) }),
            )
            "university" -> read { listOf("J|" + Fixture.json(Fixture.decode(RozkladUniversity, input))) }
            else -> read { Fixture.decode(Selection, input).let { listOf(line("Z", it.groupID, it.groupName, it.hiddenGroups.sortedByScalars())) } }
        }
    }

    /** As in `rozklad.swift`. */
    private val searched: List<RozkladGroup> = RozkladGroup.list(RozkladAnswer(RozkladDecodeTests.fixture("groups.json"))) +
        listOf("Й-1", "И\u0306-2", "ІТ-1 ґ", "Café 7", "cafe\u0301 8", "  ", "ŁÓDŹ", "Straße", "STRASSE", "ガ-1", "か\u3099", "a  b", "К-Н 21 КН")
            .mapIndexed { index, name -> RozkladGroup("$index", name, "") }

    @Test fun answers() = check("answer", "fixture") { kind, input -> lines(if (kind == "fixture") RozkladDecodeTests.fixture(input) else Base64.getDecoder().decode(input)) }

    /** Connects, refreshes around Kyiv's midnight, both clock changes and the year end, the student's edits and links. */
    @Test fun plans() = check("plan", "fuzz") { kind, input ->
        val phone = Phone()
        (TabulaJSON.parse(input.toByteArray()) as JSONValue.Array).items.flatMapIndexed { index, step -> listOf("#|$index") + phone.run(step, isFull = kind == "plan" || System.getenv("TABULA_ROZKLAD") != null) }
    }

    /** See `Phone` in `rozklad.swift`. */
    private inner class Phone {
        private var database = TabulaDatabase(settings = AppSettings.untouchedDefaults)
        private val clock = HybridLogicalClock(7u)
        private var stored: SchoolSnapshot? = null

        fun run(step: JSONValue, isFull: Boolean): List<String> {
            val now = Instant.ofEpochMilli((step["now"] as JSONValue.Integer).value)
            fun text(key: String) = step[key]?.stringValue
            fun <E : SyncEntity> List<E>.writing(items: List<E>): List<E> = items.fold(this) { all, item ->
                val index = all.indexOfFirst { it.id == item.id }
                val stamped = MutationStamper.stamp(all.getOrNull(index), item, clock, now)
                if (index < 0) all + stamped else all.with(index) { stamped }
            }
            fun <E : SyncEntity> List<E>.deleting(ids: List<EntityID<E>>): List<E> =
                ids.fold(this) { all, id -> all.withFirst({ it.id == id }) { MutationStamper.delete(this, clock, now) } }
            fun digest() = "D|" + sha(String(database.encoded()))
            val answer = text("answer")
            if (answer == null) {
                val at = (step["at"] as JSONValue.Integer).value.toInt()
                if (text("edit") == "restore") {
                    val changes = database.overrides.filter { !it.isDeleted }.map { it.id }.sortedBy { it.uuidString }
                    if (changes.isNotEmpty()) database = database.copy(overrides = database.overrides.deleting(listOf(changes[at % changes.size])))
                    return listOf(digest())
                }
                val lessons = database.lessons.filter { !it.isDeleted }.sortedBy { it.id.uuidString }
                if (lessons.isEmpty()) return listOf("-")
                val lesson = lessons[at % lessons.size]
                database = database.copy(
                    lessons = when (text("edit")) {
                        "note" -> database.lessons.writing(listOf(lesson.copy(notes = "моя нотатка $at")))
                        "link" -> database.lessons.writing(listOf(lesson.copy(link = text("text"))))
                        else -> database.lessons.deleting(listOf(lesson.id))
                    },
                )
                return listOf(digest())
            }
            var result: RozkladTimetable.Sync? = null
            val out = read {
                val hidden = (step["hidden"] as? JSONValue.Array)?.items.orEmpty().mapTo(HashSet()) { it.stringValue!! }
                val university = RozkladUniversity.of(text("server") ?: "dekanat.example")
                val range = text("from")?.let { LocalDateRange(date(it), date(text("to")!!)) } ?: RozkladRequest.defaultRange(RozkladRequest.today(now))
                val group = text("group") ?: selection.groupID
                val request = if (group == "list") RozkladRequest.groupList(university) else RozkladRequest.lessons(university, group, range)
                val id = SchoolSyncPlanner.timetableID(RozkladTimetable.source, "dekanat.example|group:" + selection.groupID)
                val sync = RozkladTimetable.plan(
                    stored, RozkladLessons.read(RozkladAnswer(answer.toByteArray())), request, selection.copy(hiddenGroups = hidden), now, database, id,
                    confirmed = (step["confirmed"] as? JSONValue.Bool)?.value ?: false,
                )
                result = sync
                val plan = json(sync.plan)
                val snapshot = Fixture.json(sync.snapshot)
                listOf(line("Y", sync.today, sync.noLessonsInPeriod), line(sync.leftOut), "S|" + (if (isFull) snapshot else sha(snapshot)), "K|" + (if (isFull) plan else sha(plan)))
            }
            val sync = result ?: return out
            val plan = sync.plan
            // One after the other: the clock ticks in this order.
            database = database.copy(timetables = database.timetables.writing(plan.timetables))
            database = database.copy(bellSchedules = database.bellSchedules.writing(plan.bellSchedules))
            database = database.copy(subjects = database.subjects.writing(plan.subjects))
            database = database.copy(lessons = database.lessons.writing(plan.lessons))
            database = database.copy(overrides = database.overrides.writing(plan.overrides).deleting(plan.deletedOverrides))
            database = database.copy(lessons = database.lessons.deleting(plan.deletedLessons))
            database = database.copy(subjects = database.subjects.deleting(plan.deletedSubjects))
            stored = sync.snapshot
            return out + digest()
        }
    }
}
