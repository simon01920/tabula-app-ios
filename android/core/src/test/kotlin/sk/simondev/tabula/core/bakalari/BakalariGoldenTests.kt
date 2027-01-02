package sk.simondev.tabula.core.bakalari

import java.io.File
import java.security.MessageDigest
import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Selection
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekAnchor
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekDetection
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.schedule.RotationResolver
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*

/** `android/golden/bakalari.json` (`run.sh bakalari`): the Swift core's answer to every address, page and class in it, line by line. */
class BakalariGoldenTests {
    private val sections: Map<String, List<String>> = TabulaJSON.decode(
        Decode.map(Decode.list(Decode.string)), System.getenv("TABULA_BAKALARI")?.let { File(it).readBytes() } ?: Golden.file("bakalari.json"),
    )
    private val monday = RotationResolver(RotationScheme.None, Weekday.monday)

    private fun line(tag: String, vararg fields: Any?) = Golden.line(tag, *fields)
    private fun flag(value: Boolean) = if (value) "1" else "0"
    private fun read(body: () -> List<String>): List<String> = try {
        body()
    } catch (error: BakalariError) {
        listOf("E|" + error.rawValue)
    } catch (error: SchoolSyncError) {
        listOf("E|sync." + error.rawValue)
    } catch (_: DecodingError) {
        listOf("E|decoding")
    }

    /** Compares every section of these kinds; [body] gets the rest of the key. */
    private fun check(vararg kinds: String, body: (kind: String, input: String) -> List<String>) {
        val budget = FailureBudget()
        var count = 0
        for ((key, expected) in sections) {
            val kind = key.substringBefore('|')
            if (kind !in kinds) continue
            count += 1
            val actual = body(kind, key.substringAfter('|'))
            if (actual != expected) {
                val at = expected.indices.firstOrNull { actual.getOrNull(it) != expected[it] } ?: expected.size
                budget.record("$key\n  line $at\n  Swift:  ${expected.getOrNull(at)}\n  Kotlin: ${actual.getOrNull(at)}")
            }
        }
        budget.verify()
        expect(count > 0 || System.getenv("TABULA_BAKALARI") != null, kinds.toList())
    }

    private fun lines(page: BakalariPage): List<String> {
        val list = listOf(line("P", page.selectedClassID, page.selectedClassName, page.offeredWeeks?.map { it.rawValue }?.sorted())) +
            page.classes.map { line("C", it.id, it.name) }
        val week = page.week ?: return list
        return list + line("W", week.kind.rawValue, week.unreadable) + week.periods.map { line("H", it.caption, it.start, it.end) } + week.days.flatMap { day ->
            listOf(line("D", day.weekday.rawValue, day.date, day.offName?.let { "=$it" })) + day.atoms.map {
                line("A", it.subject, it.subjectShort, it.teacher, it.room, it.groups, it.cycles, it.start, it.end, it.cancelled, it.changed)
            }
        }
    }

    private fun lines(result: BakalariTimetable.SnapshotResult) = listOf(
        line("L", result.leftOut.unplaced, result.leftOut.unsupportedWeeks, result.leftOut.unreadableChanges), "S|" + Fixture.json(result.snapshot),
    )

    private fun json(plan: SchoolSyncPlan): String = Fixture.json(
        jsonObject(
            *listOf(
                "timetables" to plan.timetables, "bellSchedules" to plan.bellSchedules, "subjects" to plan.subjects, "lessons" to plan.lessons,
                "overrides" to plan.overrides, "grades" to plan.grades, "tasks" to plan.tasks, "exams" to plan.exams, "deletedSubjects" to plan.deletedSubjects,
                "deletedLessons" to plan.deletedLessons, "deletedOverrides" to plan.deletedOverrides, "deletedGrades" to plan.deletedGrades,
                "deletedTasks" to plan.deletedTasks, "deletedExams" to plan.deletedExams,
            ).filter { it.second.isNotEmpty() }.toTypedArray(),
            "counts" to plan.counts.entries.associate { (kind, count) -> kind.name to listOf(count.added, count.changed, count.removed) },
        ),
    )

    private fun sha(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun lines(timetable: BakalariTimetable, className: String, dated: List<BakalariPage>, today: LocalDate, isFull: Boolean): List<String> {
        val school = BakalariSchool.of("https://zs-vzorov.example:4443/bakaweb/")
        val out = ArrayList<String>()
        out += line("T", timetable.className, timetable.cycleLabels)
        timetable.divisions.mapTo(out) { line("G", it.key, it.groups, it.subjects) }
        for (pick in 0 until 3) {
            val groups = if (pick < 2) timetable.divisions.associate { it.key to it.groups[minOf(pick, it.groups.size - 1)] } else emptyMap()
            var selection = Selection(className, className, groups)   // name = ID: see bakalari.swift
            out += when (val found = timetable.detectWeek(dated, selection)) {
                WeekDetection.NotNeeded -> "N|notNeeded"
                WeekDetection.Unclear -> "N|unclear"
                is WeekDetection.Found -> line("N", found.anchor.date, found.anchor.week, found.anchor.isoWeekParityOffset)
            }
            if (pick == 1) selection = selection.copy(weekAnchor = WeekAnchor(today, 1))
            val refreshed = timetable.refreshed(selection, dated)
            val anchor = refreshed.weekAnchor
            out += line("R", timetable.needsWeekCycle(selection), anchor?.date, anchor?.week, anchor?.isoWeekParityOffset, refreshed.weekShift)
            out += read {
                val result = timetable.snapshot(school, refreshed, dated, today)
                lines(result) + read { listOf("K|" + json(T.plan(null, result.snapshot, T.empty, today = today)).let { if (pick == 0 && isFull) it else sha(it) }) }
            }
        }
        return out
    }

    private fun lines(trio: List<ByteArray>, today: LocalDate, isFull: Boolean): List<String> {
        val pages = ArrayList<BakalariPage>()
        val out = trio.zip(BakalariWeekKind.entries).flatMap { (data, kind) -> read { BakalariPage.read(data, kind, today).let { pages += it; lines(it) } } }
        return out + read {
            val (permanent, dated) = pages.partition { it.week?.kind == BakalariWeekKind.permanent }
            if (permanent.isEmpty()) emptyList() else lines(BakalariTimetable(permanent[0]), permanent[0].selectedClassName.orEmpty(), dated, today, isFull)
        }
    }

    private fun moved(name: String, from: LocalDate, to: LocalDate): ByteArray {
        var page = BakalariTimetableTests.text(name)
        for (offset in 0 until 5) {
            val old = from.adding(days = offset)
            val new = to.adding(days = offset)
            page = page.replace("\"Date\":\"${old.day}.${old.month}.\"", "\"Date\":\"~${new.day}.${new.month}.\"")
        }
        return page.replace("\"Date\":\"~", "\"Date\":\"").toByteArray()
    }

    private fun base64(text: String): ByteArray = Base64.getDecoder().decode(text)
    private fun kind(name: String) = BakalariWeekKind.entries.firstOrNull { it.rawValue == name }

    @Test fun addresses() = check("address", "host", "owns", "outcome", "request", "town") { kind, input ->
        val parts = input.split('|', limit = if (kind == "outcome") 3 else 2)
        when (kind) {
            "address" -> read { listOf(line("K", BakalariSchool.of(input).key)) }
            "host" -> listOf(flag(BakalariSchool.isPublicHost(input)))
            "owns" -> listOf(flag(BakalariSchool.of(parts[0]).owns(parts[1])) + flag(BakalariFinder.owns(parts[1])))
            "outcome" -> {
                val request = if (parts[0].isEmpty()) BakalariRequest.towns else BakalariRequest.timetable(BakalariSchool.of(parts[0]), BakalariWeekKind.permanent, "ZB")
                when (val outcome = request.outcome(parts[1].toInt(), parts[2].takeIf { it != "-" })) {
                    BakalariRequest.Outcome.Answer -> listOf("A")
                    is BakalariRequest.Outcome.Redirect -> listOf("R|" + outcome.url)
                    is BakalariRequest.Outcome.Failure -> listOf("E|" + outcome.error.rawValue)
                }
            }
            "request" -> read {
                val school = BakalariSchool.of(parts[0])
                (listOf(BakalariRequest.classList(school)) + BakalariWeekKind.entries.map { BakalariRequest.timetable(school, it, parts[1]) }).map { request ->
                    line("Q", request.url, request, request.headers.entries.sortedBy { it.key }.map { "${it.key}=${it.value}" }, school.owns(request.url))
                }
            }
            else -> BakalariRequest.schools(inTown = input).let { listOf(line("Q", it.url, it, BakalariFinder.owns(it.url))) }
        }
    }

    @Test fun storedValues() = check("school", "selection") { kind, input ->
        if (kind == "school") read { listOf("J|" + Fixture.json(Fixture.decode(BakalariSchool, input))) } else read {
            val selection = Fixture.decode(Selection, input)
            val today = date("2027-01-11")
            val page = BakalariPage.read(BakalariTimetableTests.text("permanent.html").toByteArray(), BakalariWeekKind.permanent, today)
            listOf("J|" + Fixture.json(selection)) + read { lines(BakalariTimetable(page).snapshot(BakalariSchool.of("skola.example"), selection, today = today)) }
        }
    }

    @Test fun textsTimesAndDates() = check("html", "time", "date") { kind, input ->
        listOf(
            when (kind) {
                "html" -> BakalariPage.htmlText(input)
                "time" -> line("", BakalariWeek.time(input))
                else -> line("", BakalariWeek.date(input.substringAfter('|'), near = date(input.substringBefore('|'))))
            },
        )
    }

    @Test fun finder() {
        fun fixture(name: String) = BakalariTimetableTests.text(name).toByteArray()
        val towns = BakalariFinder.towns(fixture("municipality.json"))
        val schools = BakalariFinder.schools(fixture("town.json"))
        check("search", "finder") { kind, input ->
            if (kind == "search") {
                BakalariFinder.search(input, towns) { it.name }.map { it.name } + "-" + BakalariFinder.search(input, schools) { it.name + " " + it.town }.map { it.id }
            } else {
                read { BakalariFinder.towns(base64(input)).map { line("T", it.name, it.schoolCount) } } +
                    read { BakalariFinder.schools(base64(input)).map { line("S", it.id, it.name, it.town, it.address) } }
            }
        }
    }

    @Test fun pages() = check("page", "fixture") { section, input ->
        val (name, second, third) = input.split('|')
        read {
            if (section == "page") lines(BakalariPage.read(base64(third), kind(name), date(second)))
            else lines(BakalariPage.read(BakalariTimetableTests.text(name).toByteArray(), kind(second), date(third)))
        }
    }

    /** The fixture class on other days: the change of year with ISO week 53, both clock changes, a leap day. */
    @Test fun days() = check("days") { _, input ->
        val today = date(input)
        val week = monday.startOfWeek(containing = today)
        val pages = listOf(
            BakalariTimetableTests.text("permanent.html").toByteArray(), moved("actual.html", date("2027-01-11"), week),
            moved("next.html", date("2027-01-18"), week.adding(days = 7)),
        )
        lines(pages, today, isFull = true)
    }

    /** Random classes, groups, cycles and damage. */
    @Test fun fuzz() = check("fuzz") { _, input ->
        val parts = input.split('|')
        lines(parts.drop(1).map(::base64), date(parts[0]), isFull = false)
    }
}
