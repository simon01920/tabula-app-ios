package sk.simondev.tabula.core.optivum

import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.optivum.OptivumTimetable.Selection
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/** `android/golden/optivum.json` (`run.sh optivum`): the Swift core's answer to every address, page and class in it, line by line. */
class OptivumGoldenTests {
    private val sections: Map<String, List<String>> = TabulaJSON.decode(
        Decode.map(Decode.list(Decode.string)), System.getenv("TABULA_OPTIVUM")?.let { File(it).readBytes() } ?: Golden.file("optivum.json"),
    )

    private fun line(tag: String, vararg fields: Any?) = Golden.line(tag, *fields)
    private fun flag(value: Boolean) = if (value) "1" else "0"
    private fun given(text: String?) = text?.let { "=$it" }
    private fun read(body: () -> List<String>): List<String> = try {
        body()
    } catch (error: OptivumError) {
        listOf("E|" + error.rawValue)
    } catch (error: SchoolSyncError) {
        listOf("E|sync." + error.rawValue)
    } catch (_: DecodingError) {
        listOf("E|decoding")
    }

    /** Compares every section of these kinds; [body] gets the rest of the key. */
    private fun check(vararg kinds: String, body: (kind: String, input: String) -> List<String>) {
        val budget = FailureBudget()
        val seen = HashSet<String>()
        for ((key, expected) in sections) {
            val kind = key.substringBefore('|')
            if (kind !in kinds) continue
            seen += kind
            val actual = body(kind, key.substringAfter('|'))
            if (actual != expected) {
                val at = expected.indices.firstOrNull { actual.getOrNull(it) != expected[it] } ?: expected.size
                budget.record("$key\n  line $at\n  Swift:  ${expected.getOrNull(at)}\n  Kotlin: ${actual.getOrNull(at)}")
            }
        }
        budget.verify()
        seen shouldBe kinds.toSet()
    }

    private fun lines(page: OptivumClassPage): List<String> =
        listOf(line("P", page.className, page.days.map { it.rawValue }, page.validFrom, given(page.validityText), page.generated, page.unreadable)) +
            page.rows.map { line("H", it.label, it.start, it.end) } +
            page.cells.flatMap { cell ->
                cell.lessons.map { line("L", cell.weekday.rawValue, cell.row, cell.span, it.subject, given(it.group), given(it.code), given(it.teacher), given(it.room)) }
            }

    private fun json(plan: SchoolSyncPlan): String = Fixture.json(
        jsonObject(
            *listOf(
                "timetables" to plan.timetables, "bellSchedules" to plan.bellSchedules, "subjects" to plan.subjects, "lessons" to plan.lessons,
                "overrides" to plan.overrides, "grades" to plan.grades, "tasks" to plan.tasks, "exams" to plan.exams, "deletedSubjects" to plan.deletedSubjects,
                "deletedLessons" to plan.deletedLessons, "deletedOverrides" to plan.deletedOverrides, "deletedGrades" to plan.deletedGrades,
                "deletedTasks" to plan.deletedTasks, "deletedExams" to plan.deletedExams,
            ).filter { it.second.isNotEmpty() }.toTypedArray(),
            "counts" to plan.counts.entries.associate { (kind, count) -> kind.name to listOf(count.added, count.changed, count.removed, count.kept) },
        ),
    )

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun lines(timetable: OptivumTimetable, today: LocalDate, isFull: Boolean): List<String> {
        val school = OptivumSchool.of("https://plan.example:8443/plan/")
        return timetable.divisions.map { line("G", it.key, it.groups) } + (0 until 4).flatMap { pick ->
            val groups = if (pick == 3) emptyMap() else timetable.divisions.associate {
                it.key to when (pick) { 0 -> it.groups.first(); 1 -> it.groups.last(); else -> "" }
            }
            read {
                val (snapshot, leftOut) = timetable.snapshot(school, Selection(" ${timetable.page.className}  ", groups))
                listOf(line("L", leftOut.unplaced, leftOut.sharedPeriod, leftOut.total), "S|" + Fixture.json(snapshot)) +
                    read { listOf("K|" + json(T.plan(null, snapshot, T.empty, today = today)).let { if (isFull) it else sha(it) }) }
            }
        }
    }

    private fun lines(answer: ByteArray, today: LocalDate = date("2027-01-11"), isFull: Boolean = false): List<String> =
        read { OptivumClassList.read(answer).classes.map { line("C", it.number, it.name) } } + read {
            val page = OptivumClassPage.read(answer)
            lines(page) + read { lines(OptivumTimetable(page), today, isFull) }
        }

    /** ISO-8859-2 and Windows-1250 as Swift decodes them: byte by byte, and all 256 in one page. */
    @Test fun encodings() = check("bytes", "all256") { kind, charset ->
        if (kind == "all256") read { listOf(line("B", OptivumHTML("<$charset>".toByteArray() + ByteArray(256) { it.toByte() }).bytes.decodeToString().map { it.code.toString(16) })) }
        else (0x80..0xFF).flatMap { byte -> read { listOf(line("B", byte, OptivumHTML("<$charset>".toByteArray() + byte.toByte()).bytes.decodeToString())) } }
    }

    @Test fun addresses() = check("address", "owns", "outcome", "request") { kind, input ->
        val parts = input.split('|', limit = if (kind == "outcome") 3 else 2)
        if (kind == "address") return@check read {
            val school = OptivumSchool.of(input)
            listOf(line("K", school.key, Fixture.roundTrip(OptivumSchool, school).key), "J|" + Fixture.json(school))
        }
        val school = OptivumSchool.of(parts[0])
        val list = OptivumRequest.list(school)
        when (kind) {
            "owns" -> listOf(flag(school.owns(parts[1])) + flag(list.following(OptivumRequest.Outcome.Redirect(parts[1])) != null))
            "outcome" -> when (val outcome = list.outcome(parts[1].toInt(), parts[2].takeIf { it != "-" })) {
                OptivumRequest.Outcome.Answer -> listOf("A")
                is OptivumRequest.Outcome.Redirect -> listOf(line("R", outcome.url, list.following(outcome)?.url))
                is OptivumRequest.Outcome.Failure -> listOf("E|" + outcome.error.rawValue)
            }
            else -> read {
                listOf(OptivumRequest.index(school), list, OptivumRequest.classPage(school, OptivumClassList.Entry("2A", parts[1].toInt()))).map { request ->
                    line("Q", request.url, request, request.headers.map { "${it.key}=${it.value}" }, school.owns(request.url), request.maxBytes)
                }
            }
        }
    }

    @Test fun texts() = check("href", "date", "split") { kind, input ->
        listOf(
            when (kind) {
                "href" -> OptivumClassList.page(input)?.let { "${it.kind}${it.number}" } ?: "-"
                "date" -> line("", OptivumClassPage.date(input))
                else -> OptivumClassPage.splitGroup(input).let { (subject, group) -> line("", subject, given(group)) }
            },
        )
    }

    @Test fun storedValues() = check("school", "entry", "selection", "named") { kind, input ->
        read {
            when (kind) {
                "school" -> listOf("J|" + Fixture.json(Fixture.decode(OptivumSchool, input)))
                "entry" -> listOf("J|" + Fixture.json(Fixture.decode(OptivumClassList.Entry, input)))
                "named" -> OptivumClassList.read(OptivumTests.data("lista.html")).entry(named = input).let { listOf(line("N", it.name, it.number)) }
                else -> {
                    val selection = Fixture.decode(Selection, input)
                    listOf("J|" + Fixture.json(selection)) + read {
                        val (snapshot, leftOut) = OptivumTests.timetable().snapshot(OptivumSchool.of("plan.example"), selection)
                        listOf(line("L", leftOut.unplaced, leftOut.sharedPeriod), "S|" + Fixture.json(snapshot))
                    }
                }
            }
        }
    }

    @Test fun pages() = check("answer", "fixture") { kind, input -> lines(if (kind == "fixture") OptivumTests.data(input) else Base64.getDecoder().decode(input)) }

    /** The fixture class connected on other days: the change of year with ISO week 53, both clock changes, a leap day. */
    @Test fun days() = check("days") { _, input -> lines(OptivumTests.data("o3.html"), date(input), isFull = true) }

    /** Random class pages, old encodings and damage. */
    @Test fun fuzz() = check("fuzz") { _, input -> lines(Base64.getDecoder().decode(input)) }
}
