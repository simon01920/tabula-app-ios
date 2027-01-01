package sk.simondev.tabula.logic.schoolsync

import java.io.File
import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.ais.*
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.edupage.*
import sk.simondev.tabula.core.imports.ICSImportError
import sk.simondev.tabula.core.mais.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.logic.state.DatabaseMutation

/**
 * School connections as the real Swift engine reads, plans and applies them (`tools/golden/…/school.swift`): the same inputs, edits and merges on
 * two phones must give the same snapshots, plans and databases, byte for byte. `TABULA_SCHOOL=<file>` runs a longer list (`run.sh school`).
 */
class SchoolGoldenTests {
    private val file = System.getenv("TABULA_SCHOOL")?.let(::File) ?: File(Golden.folder, "school.json")
    private val scenarios = (TabulaJSON.parse(file.readBytes()) as JSONValue.Array).items

    @Test fun everyStepEqualsSwift() {
        val budget = FailureBudget()
        var steps = 0
        for (scenario in scenarios) {
            val runner = Runner()
            for ((index, step) in (scenario["steps"] as JSONValue.Array).items.withIndex()) {
                val expected = (step["out"] as JSONValue.Object).members
                val found = runner.run(step)
                steps += 1
                for (key in expected.keys + found.keys) {
                    val (swift, kotlin) = expected[key].text() to found[key].text()
                    // Only the fixtures hold the whole database; "sha" stands for it everywhere.
                    if (swift == kotlin || key == "database" && swift == null) continue
                    val at = swift.orEmpty().commonPrefixWith(kotlin.orEmpty()).length
                    fun around(text: String?) = text?.let { it.substring(maxOf(0, at - 150).coerceAtMost(it.length), minOf(it.length, at + 150)) }
                    budget.record("${scenario["name"]?.stringValue} step $index ${step["op"]?.stringValue} $key\nSwift:  ${around(swift)}\nKotlin: ${around(kotlin)}\n")
                }
            }
        }
        budget.verify()
        expect(steps > 400, steps)
    }

    /** The comparison sees another letter in the subjects, lessons on another day and lost lessons. */
    @Test fun theComparisonNoticesADifference() {
        val step = (scenarios.first { it["name"]?.stringValue == "EduPage fixture" }["steps"] as JSONValue.Array).items[0] as JSONValue.Object
        fun sha(from: String, to: String): String? {
            val base = step["base"]!!.stringValue!!
            expect(from in base, from)
            return Runner().run(JSONValue.Object(step.members + ("base" to JSONValue.Text(base.replace(from, to)))))["sha"].text()
        }
        val swift = step["out"]!!["sha"].text()
        sha("Subject", "Subject") shouldBe swift
        for ((from, to) in listOf("\"name\":\"Subject" to "\"name\":\"Súbject", "\"days\":\"10000\"" to "\"days\":\"01000\"", "\"days\":\"10000\"" to "\"days\":\"\"")) {
            expect(sha(from, to) != swift, "$from → $to")
        }
    }

    private fun JSONValue?.text(): String? = this?.let { TabulaJSON.encodeToString(it) }

    private class Phone(node: ULong) {
        var database = DatabaseMutation.emptyBase
        var clock = HybridLogicalClock(node)
        var previous: SchoolSnapshot? = null
    }

    private class Runner {
        private val phones = mapOf("A" to Phone(0xAu), "B" to Phone(0xBu))
        private var count = 0L
        private val now: Instant get() = Instant.ofEpochSecond(1_798_700_000 + count * 60)
        private val out = LinkedHashMap<String, JSONValue>()

        /** The parts the step does not read. */
        private var omitted = emptySet<String>()

        fun run(step: JSONValue): Map<String, JSONValue> {
            out.clear()
            omitted = (step["omit"] as? JSONValue.Array)?.items.orEmpty().mapTo(HashSet()) { it.stringValue!! }
            val error = try {
                perform(step)
                null
            } catch (error: Exception) {
                name(error)
            }
            count += 1
            return if (error != null) mapOf("error" to JSONValue.Text(error)) else out.toMap()
        }

        private fun put(key: String, value: Any) { out[key] = jsonOf(value) }

        private fun name(error: Exception): String = when (error) {
            is ICSImportError -> "ics." + error.rawValue
            is EduPageError -> "edupage." + error.rawValue
            is MAISError -> "mais." + error.rawValue
            is SchoolSyncError -> "sync." + error.rawValue
            is AISError.UnexpectedAnswer -> "ais.unexpectedAnswer " + error.fields.joinToString(" ")
            is AISError -> "ais." + error.rawValue
            else -> throw error
        }

        private fun perform(step: JSONValue) {
            fun text(key: String): String? = step[key]?.stringValue
            fun data(key: String): ByteArray = text(key)!!.toByteArray()
            fun texts(key: String): List<String> = (step[key] as? JSONValue.Array)?.items.orEmpty().map { it.stringValue!! }
            fun answer(key: String): AISAnswer? = text(key)?.let { AISAnswer(200, body = Data(it.toByteArray())) }
            val phone = phones.getValue(text("phone") ?: "A")
            val today = LocalDate.parse(text("today") ?: "2026-12-14")!!
            val weeks = text("oddWeek")?.let { AISWeekAnchor.OddWeek(LocalDate.parse(it)!!, text("weekTerm")) } ?: step["calendarWeeks"]?.let { AISWeekAnchor.CalendarWeeks }
            when (text("op")) {
                "scope" -> put("scope", CalendarLinkConnection.scope(text("link")!!) ?: "-")
                "calendar" -> {
                    val calendar = CalendarLinkFeed.read(data("ics"), listOf("sk"))
                    val result = CalendarLinkFeed.snapshot(
                        calendar, CalendarLinkConnection.scope(text("link")!!)!!, "Kalendár", text("group"), MAISCalendar.timeZone, today, phone.previous,
                        phone.database.takeIf { phone.previous == null },
                    )
                    put("groups", calendar.groups)
                    put("texts", result.texts.map { it.key })
                    apply(result.snapshot, result.plannerPrevious, phone, today, result.isEmpty)
                }
                "edupage" -> eduPage(step, phone, today)
                "mais" -> {
                    val choice = MAISChoice("1", text("term"), groups = emptyList(), fileGroups = step["fileGroups"]?.let { texts("fileGroups") })
                    val calendar = MAISCalendar.read(data("ics"))
                    val levels = MAISCalendar.groups(calendar, choice)
                    put("groups", listOf(levels.studyGroups, levels.subgroups))
                    val result = MAISCalendar.snapshot(
                        calendar, MAISUniversity.all.first { it.id == text("university") }, choice, "C-1", "Rozvrh", today, phone.previous,
                        phone.database.takeIf { phone.previous == null },
                    )
                    put("texts", result.texts.map { it.key })
                    apply(result.snapshot, result.plannerPrevious, phone, today)
                }
                "edupageGrades" -> {
                    val read = EduPageGrades.result(data("page"))
                    put("leftOut", read.leftOut)
                    put("subjects", read.subjects)
                    put("grades", read.grades)
                }
                "universities" -> {
                    val country = CalendarLinkGuide.Country.entries.first { it.regionCode == text("country") }
                    put("found", CalendarLinkGuide.universities(country, text("query")!!).map { it.id + "|" + it.detail })
                }
                "maisPage" -> {
                    val flow = MAISTimetableFlow(MAISUniversity.all.first { it.id == "unipo" }, MAISChoice(faculty = text("faculty")))
                    fun send(request: MAISRequest) = put("send", listOf(request.method, request.url, request.body?.let { String(it) }.orEmpty()))
                    when (val state = flow.read(MAISResponse(200, flow.start().url, body = Data(data("page"))))) {
                        is MAISFlowState.Send -> send(state.request)
                        is MAISFlowState.Ask -> {
                            put("ask", listOf(state.step.name, state.options.map { listOf(it.value, it.label) }, state.selected))
                            state.options.firstOrNull()?.let { send(flow.choose(listOf(it.value))) }
                        }
                        is MAISFlowState.Calendar -> error("no export was asked")
                    }
                }
                "maisStudent" -> {
                    val result = if (text("kind") == "grades") MAISStudentReader.grades(data("page"), text("owner")!!) else MAISStudentReader.exams(data("page"), text("owner")!!)
                    put("leftOut", result.leftOut)
                    put("subjects", result.subjects)
                    result.gradesPart?.let { put("grades", it) }
                    result.examsPart?.let { put("exams", it) }
                }
                "ais2" -> {
                    val sheet = AiS2.latestSheets(AiS2.decodeStudies(answer("studies")!!).part).firstOrNull() ?: throw AISError.WrongPerson
                    val person = AiS2.person(sheet, AISUniversity.named("upjs")!!, text("stored"))
                    val timetable = answer("timetable")?.let { AiS2.decodeTimetable(it, weeks) }
                    val grades = answer("grades")?.let { AiS2.decodeGrades(it, sheet) }
                    val exams = answer("exams")?.let { AiS2.decodeExams(it, today) }
                    put("weekTerm", timetable?.weekTerm ?: "-")
                    apply(AISSnapshot.make(person, "AiS2", timetable, grades = grades, exams = exams), phone, today)
                }
                "uis" -> {
                    val person = UIS.person(text("home")!!, AISUniversity.named("stuba")!!, text("stored"))
                    val timetable = UIS.decodeTimetable(answer("timetable")!!, weeks)
                    val changes = answer("dated")?.let { UIS.decodeDated(it, LocalDateRange(today, today.adding(days = 13)), timetable.part) }
                    put("weekTerm", timetable.weekTerm ?: "-")
                    apply(AISSnapshot.make(person, "UIS", timetable, changes), phone, today)
                }
                "merge" -> {
                    val other = phones.getValue(text("from")!!).database
                    phone.database = SyncMerge.merge(phone.database, other)
                    phone.clock.receive(other.latestTimestamp, now)
                    write(phone.database)
                }
                "edit" -> {
                    edit(text("edit")!!, phone, today)
                    write(phone.database)
                }
                else -> error("$step")
            }
        }

        private fun eduPage(step: JSONValue, phone: Phone, today: LocalDate) {
            fun page(key: String) = step[key]?.stringValue?.toByteArray()
            fun number(value: JSONValue?) = (value as? JSONValue.Integer)?.value?.toInt()
            val school = EduPageSchool.of(step["school"]!!.stringValue!!)
            val base = EduPageBase.read(page("base")!!)
            val dated = (step["dated"] as? JSONValue.Array)?.items.orEmpty().map { EduPageDated.read(it.stringValue!!.toByteArray()) }
            val wanted = step["selection"]!!
            put("classes", base.classes.map { it.name })
            val schoolClass = base.classes.firstOrNull { it.name == wanted["className"]?.stringValue } ?: throw EduPageError.ClassNotFound
            val keyed = base.divisionKeys(schoolClass.id)
            put("divisions", keyed.map { it.key })
            val picks = (step["picks"] as? JSONValue.Array)?.items.orEmpty().map { number(it)!! }
            val groups = keyed.zip(picks).mapNotNull { (entry, pick) -> entry.division.groups.getOrNull(pick)?.let { entry.key to it.name } }.toMap()
            var selection = EduPageBase.Selection(
                schoolClass.name, groups, weekAnchor = number(wanted["week"])?.let { EduPageBase.WeekAnchor(LocalDate.parse(wanted["weekDate"]!!.stringValue!!)!!, it) },
            )
            put("needsWeek", base.needsWeekCycle(selection, today))
            selection = base.refreshed(selection, dated, today)
            put("selection", selection)
            var (snapshot, leftOut) = base.snapshot(school, selection, today)
            if (dated.isNotEmpty()) {
                val added = base.addingChanges(dated, snapshot, selection, EduPageFlow.changeRange(today))
                snapshot = added.snapshot
                leftOut = leftOut.copy(unreadableChanges = added.unreadable)
            }
            put("leftOut", listOf(leftOut.unplaced, leftOut.unsupportedWeeks, leftOut.unreadableChanges))
            page("grades")?.let {
                val read = EduPageGrades.result(it)
                snapshot = snapshot.addingSubjects(read.subjects).copy(grades = SchoolPart(read.grades))
                put("gradesLeftOut", read.leftOut)
            }
            page("homework")?.let {
                val read = EduPageHomework.result(it)
                val range = EduPageFlow.homeworkRange(today)
                snapshot = snapshot.addingSubjects(read.subjects).copy(tasks = SchoolPart(read.tasks, range), exams = SchoolPart(read.exams, range))
                put("homeworkLeftOut", read.leftOut)
            }
            apply(snapshot, phone.previous, phone, today)
        }

        private fun apply(read: AISSnapshot, phone: Phone, today: LocalDate) {
            put("unknownFields", read.unknownFields)
            put("uncertainFields", read.uncertainFields)
            put("leftOut", read.leftOut.mapKeys { it.key.name })
            apply(read.snapshot, phone.previous, phone, today)
        }

        private fun apply(read: SchoolSnapshot, previous: SchoolSnapshot?, phone: Phone, today: LocalDate, isEmpty: Boolean = false) {
            val snapshot = read.copy(
                timetable = read.timetable.takeIf { "timetable" !in omitted }, changes = read.changes.takeIf { "changes" !in omitted },
                grades = read.grades.takeIf { "grades" !in omitted }, tasks = read.tasks.takeIf { "tasks" !in omitted }, exams = read.exams.takeIf { "exams" !in omitted },
            )
            put("snapshot", snapshot)
            // The connection file survives: what is read back equals what was written.
            Fixture.roundTrip(SchoolSnapshot, snapshot) shouldBe snapshot
            if (previous != null && previous != phone.previous) put("recognised", previous)
            if (isEmpty) return
            val id = SchoolSyncPlanner.timetableID(snapshot.source, snapshot.scope)
            try {
                SchoolSyncPlanner.plan(previous, snapshot, phone.database, id, today = today)
            } catch (error: SchoolSyncError) {
                put("check", name(error))
            }
            val plan = try {
                SchoolSyncPlanner.plan(previous, snapshot, phone.database, id, confirmed = true, today)
            } catch (error: SchoolSyncError) {
                put("planError", name(error))
                return
            }
            put("plan", tree(plan))
            phone.apply(DatabaseMutation.applySchoolSync(previous, snapshot, confirmed = true, today = today))
            val kept = snapshot.keepingUnread(phone.previous)
            if (kept != snapshot) put("kept", kept)
            phone.previous = kept
            write(phone.database)
        }

        private fun Phone.apply(mutation: DatabaseMutation) {
            val applied = mutation.apply(database, clock, now)
            database = applied.database
            clock = applied.clock
        }

        private fun tree(plan: SchoolSyncPlan): JSONValue.Object = jsonObject(
            *listOf(
                "timetables" to plan.timetables, "bellSchedules" to plan.bellSchedules, "subjects" to plan.subjects, "lessons" to plan.lessons, "overrides" to plan.overrides,
                "grades" to plan.grades, "tasks" to plan.tasks, "exams" to plan.exams, "deletedSubjects" to plan.deletedSubjects, "deletedLessons" to plan.deletedLessons,
                "deletedOverrides" to plan.deletedOverrides, "deletedGrades" to plan.deletedGrades, "deletedTasks" to plan.deletedTasks, "deletedExams" to plan.deletedExams,
            ).filter { it.second.isNotEmpty() }.toTypedArray(),
            "counts" to plan.counts.entries.associate { (kind, count) -> kind.name to listOf(count.added, count.changed, count.removed) },
        )

        private fun write(database: TabulaDatabase) {
            val data = database.encoded()
            put("sha", TabulaSHA256.hexDigest(data))
            put("errors", database.validate().count { it.severity == ValidationIssue.Severity.error })
            out["database"] = TabulaJSON.parse(data)
        }

        private val ownChange = EntityID.parse<ScheduleOverride>("00000000-0000-4000-8000-00000000C4A6")!!

        private fun edit(kind: String, phone: Phone, today: LocalDate) {
            val lessons = phone.database.lessons.filter { !it.isDeleted }.sortedBy { it.id.uuidString }
            val lesson = (if (kind == "note" || kind == "change") lessons.firstOrNull() else lessons.lastOrNull()) ?: return
            val mutation = when (kind) {
                "note" -> DatabaseMutation.upsert(lesson.copy(notes = "moja poznámka", bringList = listOf("ceruzka")))
                "room" -> DatabaseMutation.upsert(lesson.copy(room = "Moja 1"))
                "delete" -> DatabaseMutation.delete(lesson.id)
                "change" -> {
                    val weekday = (lesson.occurrence.day as? DayKey.Weekday)?.weekday ?: return
                    val date = today.adding(days = Math.floorMod(weekday.rawValue - today.weekday.rawValue, 7))
                    val change = OverrideChange.ModifyLesson(lesson.id, LessonPatch(room = "Moja 2"))
                    DatabaseMutation.upsert(ScheduleOverride(ownChange, EntityMeta.created(at = HLCTimestamp.zero), lesson.timetableID, date, change))
                }
                "unchange" -> if (phone.database.overrides.any { it.id == ownChange && !it.isDeleted }) DatabaseMutation.delete(ownChange) else return
                "tick" -> DatabaseMutation.upsert((phone.database.tasks.firstOrNull { !it.isDeleted } ?: return).copy(completedAt = now))
                else -> error(kind)
            }
            phone.apply(mutation)
        }
    }
}
