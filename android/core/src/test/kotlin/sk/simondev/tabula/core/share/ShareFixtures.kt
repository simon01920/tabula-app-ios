package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

/** Fixtures and helpers for the share codec tests. */
object ShareFixture {
    val secondaryTimetableID = EntityID.parse<Timetable>("5EC0DA77-0000-4000-8000-000000000001")!!
    val universityTimetableID = EntityID.parse<Timetable>("0A1BE757-0000-4000-8000-000000000001")!!

    private fun range(start: String, end: String) = LocalDateRange(Fixture.date(start), Fixture.date(end))

    /**
     * A realistic Slovak secondary-school (gymnázium) timetable: 14 subjects with teachers and rooms, a normal and a shortened
     * bell schedule sharing period IDs, A/B weeks, 32 lessons, two terms, six holidays, plus three open homework tasks, one
     * completed task and two exams (one completed).
     */
    fun secondary(): TabulaDatabase {
        val ids = SequentialIDGenerator(namespace = 0x5EC0_0000)
        val meta = Fixture.meta()
        val tt = secondaryTimetableID
        val normal: EntityID<BellSchedule> = ids.next()
        val short: EntityID<BellSchedule> = ids.next()
        val periodIDs = List(10) { ids.next<Period>() }
        val kinds = "LBLBLLLNLL".map { if (it == 'L') PeriodKind.lesson else if (it == 'B') PeriodKind.breakTime else PeriodKind.lunch }
        fun periods(vararg times: Pair<String, String>) =
            times.mapIndexed { i, (start, end) -> Period(periodIDs[i], null, Fixture.time(start), Fixture.time(end), kinds[i]) }
        val normalPeriods = periods(
            "08:00" to "08:45", "08:45" to "08:55", "08:55" to "09:40", "09:40" to "10:00", "10:00" to "10:45", "10:55" to "11:40",
            "11:50" to "12:35", "12:35" to "13:05", "13:05" to "13:50", "13:55" to "14:40",
        )
        val shortPeriods = periods(
            "08:00" to "08:30", "08:30" to "08:35", "08:35" to "09:05", "09:05" to "09:15", "09:15" to "09:45", "09:50" to "10:20",
            "10:25" to "10:55", "10:55" to "11:15", "11:15" to "11:45", "11:50" to "12:20",
        )
        val lessonPeriods = periodIDs.filterIndexed { i, _ -> kinds[i] == PeriodKind.lesson } // 7 lesson periods
        val names = listOf(
            Quint("Slovenský jazyk a literatúra", "SJL", "red", "Mgr. Kováčová", "204"),
            Quint("Anglický jazyk", "ANJ", "blue", "Mgr. Smith", "112"),
            Quint("Nemecký jazyk", "NEJ", "orange", "Mgr. Bauer", "113"),
            Quint("Matematika", "MAT", "indigo", "RNDr. Novák", "201"),
            Quint("Fyzika", "FYZ", "purple", "Mgr. Horváth", "Lab F"),
            Quint("Chémia", "CHE", "green", "Ing. Tóthová", "Lab CH"),
            Quint("Biológia", "BIO", "teal", "Mgr. Lukáč", "Lab B"),
            Quint("Dejepis", "DEJ", "brown", "PhDr. Varga", "105"),
            Quint("Geografia", "GEG", "cyan", "Mgr. Baláž", "106"),
            Quint("Informatika", "INF", "gray", "Ing. Kollár", "Učebňa INF"),
            Quint("Telesná a športová výchova", "TSV", "yellow", "Mgr. Molnár", "Telocvičňa"),
            Quint("Občianska náuka", "OBN", "pink", "Mgr. Szabóová", "107"),
            Quint("Etická výchova", "ETV", "teal", "Mgr. Krajčí", "108"),
            Quint("Umenie a kultúra", "UKL", "orange", "Mgr. Šimko", "Ateliér"),
        )
        // Manually ordered: the list order, so the size budget includes the `o` keys.
        val subjects = names.mapIndexed { order, (name, code, color, teacher, room) ->
            val paletteColor = PalettePack.classic.colors.first { it.nameKey.endsWith(".$color") }
            val symbol = when (code) {
                "TSV" -> SubjectSymbol.Emoji("⚽️")
                "INF" -> SubjectSymbol.SystemImage("desktopcomputer")
                else -> null
            }
            Subject(
                ids.next(), meta, tt, name, code, paletteColor.value, TextValue.Key(paletteColor.nameKey), symbol, room, defaultTeacher = teacher,
                sortIndex = order,
            )
        }
        fun subject(code: String) = subjects.first { it.shortName == code }.id
        val winter = Term(ids.next(), meta, tt, "1. polrok", range("2026-09-01", "2027-01-31"))
        val summer = Term(ids.next(), meta, tt, "2. polrok", range("2027-02-01", "2027-06-30"))
        // Week plan: subject short name per lesson period; "FYZ/A" = week A only.
        val plan = listOf(
            "SJL MAT ANJ FYZ/A DEJ TSV", "MAT NEJ SJL BIO GEG INF INF", "ANJ CHE/B MAT OBN SJL TSV", "NEJ MAT FYZ BIO ETV UKL UKL",
            "SJL ANJ CHE DEJ GEG MAT",
        )
        val lessons = plan.flatMapIndexed { day, entries ->
            entries.split(" ").mapIndexed { index, entry ->
                val code = entry.substringBefore('/')
                val weekday = Weekday.entries[day]
                val cycleWeeks = if ('/' in entry) setOf(if (entry.endsWith("A")) 1 else 2) else null
                Lesson(
                    ids.next(), meta, tt, subject(code), LessonOccurrenceRule(DayKey.Weekday(weekday), cycleWeeks),
                    LessonSlot.Period(lessonPeriods[index], 1),
                    if (code == "UKL") LessonValidity.Terms(setOf(summer.id)) else LessonValidity.Always,
                    room = if (code == "TSV" && weekday == Weekday.wednesday) "Ihrisko" else null,
                    notes = if (code == "FYZ" && cycleWeeks != null) "Laboratórne cvičenie" else null,
                    bringList = if (code == "TSV") listOf("Úbor", "Tenisky", "Fľaša s vodou") else emptyList(),
                )
            }
        }
        val breaks = listOf(
            "Jesenné prázdniny" to range("2026-10-29", "2026-10-30"), "Vianočné prázdniny" to range("2026-12-23", "2027-01-07"),
            "Polročné prázdniny" to range("2027-02-01", "2027-02-01"), "Jarné prázdniny" to range("2027-02-22", "2027-02-26"),
            "Veľkonočné prázdniny" to range("2027-03-25", "2027-03-30"), "Letné prázdniny" to range("2027-07-01", "2027-08-31"),
        ).map { (name, range) ->
            CalendarBreak(ids.next(), meta, null, name, range, if (name.startsWith("Veľ")) BreakKind.holiday else BreakKind.vacation)
        }
        val timetable = Timetable(
            tt, meta, "3.A Gymnázium", "🏫", Weekday.workweek,
            RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0), listOf("A", "B"))),
            timeStructure = TimeStructure.BellSchedule(normal),
            fieldVisibility = FieldVisibility(setOf(LessonField.room, LessonField.teacher, LessonField.notes, LessonField.bringList)),
            density = Density.compact, palettePackID = PalettePackID.classic,
        )
        val tasks = listOf(
            TaskItem(
                ids.next(), meta, "Slohová práca – úvaha", TaskKind.assignment, subject("SJL"), tt, TaskDue.Date(Fixture.date("2026-10-12")),
                priority = TaskPriority.high, notes = "Min. 250 slov",
                subtasks = listOf(Subtask(ids.next(), meta, "Osnova", sortIndex = 0), Subtask(ids.next(), meta, "Koncept", sortIndex = 1)),
            ),
            TaskItem(
                ids.next(), meta, "Pracovný zošit s. 42", subjectID = subject("MAT"),
                due = TaskDue.DateTime(Fixture.date("2026-10-08"), Fixture.time("08:00")),
                linkedLesson = LessonLink(lessons[1].id, Fixture.date("2026-10-12")),
            ),
            TaskItem(
                ids.next(), meta, "Slovíčka Unit 3", subjectID = subject("ANJ"), timetableID = tt, due = TaskDue.Date(Fixture.date("2026-10-09")),
                repeatRule = RepeatRule(RepeatFrequency.weekly, 1, setOf(Weekday.wednesday, Weekday.monday)),
            ),
            TaskItem(ids.next(), meta, "Hotová úloha", subjectID = subject("BIO"), timetableID = tt, completedAt = Fixture.now),
        )
        val exams = listOf(
            Exam(
                ids.next(), meta, tt, subject("MAT"), "Písomka – funkcie", ExamKind.test, Fixture.date("2026-10-20"), Fixture.time("08:00"),
                Fixture.time("08:45"), "201", topics = listOf("Lineárna funkcia", "Kvadratická funkcia"),
            ),
            Exam(
                ids.next(), meta, tt, subject("DEJ"), "Ústna odpoveď", ExamKind.oral, Fixture.date("2026-09-20"), completedAt = Fixture.now,
            ),
        )
        return TabulaDatabase(
            settings = AppSettings(meta = meta, profile = UserProfile.secondary, activeTimetableID = tt), timetables = listOf(timetable),
            subjects = subjects,
            bellSchedules = listOf(
                BellSchedule(normal, meta, tt, "Normálny deň", normalPeriods), BellSchedule(short, meta, tt, "Skrátené hodiny", shortPeriods),
            ),
            lessons = lessons, terms = listOf(winter, summer), breaks = breaks, tasks = tasks, exams = exams,
        )
    }

    /**
     * A large university timetable (free-form times, two semesters): 45 courses with long names, ~360 lessons with rooms,
     * buildings, teachers, types and notes, 12 breaks, 150 tasks and 40 exams. Deterministic (seeded).
     */
    fun university(): TabulaDatabase {
        val ids = SequentialIDGenerator(namespace = 0x0A1B_0000)
        val rng = TestRNG(0x00C0_FFEE_2026)
        val meta = Fixture.meta()
        val tt = universityTimetableID
        val words = (
            "Pokročilé metódy strojového učenia Diskrétna matematika Teória grafov Databázové systémy Počítačové siete Operačné Softvérové " +
                "inžinierstvo Algoritmy dátové štruktúry Kryptografia Paralelné programovanie Analýza Numerická Pravdepodobnosť štatistika " +
                "Logika Formálne jazyky automaty Umelá inteligencia Grafika Bezpečnosť Distribuované Kompilátory"
            ).split(" ")
        fun <T> pick(vararg items: T): T = items[rng.below(items.size)]
        fun phrase(count: Int) = List(count) { words[rng.below(words.size)] }.joinToString(" ")
        val winter = Term(ids.next(), meta, tt, "Zimný semester 2026/27", range("2026-09-21", "2027-02-14"))
        val summer = Term(ids.next(), meta, tt, "Letný semester 2026/27", range("2027-02-15", "2027-06-30"))
        val colors = PalettePack.all.flatMap { it.colors }
        val subjects = List(45) { index ->
            val color = colors[index % colors.size]
            Subject(
                ids.next(), meta, tt, "${phrase(4)} ${index + 1}", "C${100 + index}", color.value, TextValue.Key(color.nameKey), null,
                "${pick("A", "B", "C", "BC", "M")}-${100 + rng.below(400)}",
                pick("FMFI UK Mlynská dolina", "Pavilón informatiky", "Pavilón matematiky"),
                "doc. ${pick("Novák", "Horváth", "Kováč", "Varga", "Tóth", "Nagy", "Baláž")}, PhD.",
                if (index % 3 == 0) "Konzultácie: ${phrase(6)}" else null, index,
            )
        }
        val lessons = subjects.flatMapIndexed { index, subject ->
            List(6 + index % 5) { session -> // 6…10 sessions per course over both terms
                val weekday = Weekday.entries[rng.below(5)]
                val start = 7 * 60 + 30 + rng.below(20) * 30
                val end = minOf(start + pick(90, 90, 100, 120, 180), 22 * 60)
                Lesson(
                    ids.next(), meta, tt, subject.id, LessonOccurrenceRule(DayKey.Weekday(weekday), if (session % 4 == 3) setOf(1) else null),
                    LessonSlot.Time(LocalTime.of(start)!!, LocalTime.of(end)!!),
                    LessonValidity.Terms(setOf(if (session % 2 == 0) winter.id else summer.id)),
                    pick("F1", "F2", "M-II", "H-3", "I-9", "I-23", "A-108"),
                    if (session % 3 == 0) pick("Pavilón informatiky", "Pavilón matematiky") else null,
                    if (session % 2 == 1) "Mgr. ${pick("Kráľ", "Lacko", "Bystrický", "Medveď")}, PhD." else null,
                    LessonType(pick("lecture", "seminar", "lab", "tutorial")), if (session % 5 == 0) phrase(8) else null,
                    if (session % 7 == 0) listOf("Notebook", "Kalkulačka") else emptyList(),
                )
            }
        }
        val breaks = List(12) { index ->
            val start = Fixture.date("2026-10-01").adding(days = index * 21)
            CalendarBreak(
                ids.next(), meta, if (index % 2 == 0) tt else null, "Dekanské voľno ${index + 1}", LocalDateRange(start, start.adding(days = 1)),
                if (index == 11) BreakKind.examPeriod else BreakKind.noSchool,
            )
        }
        val tasks = List(150) { index ->
            TaskItem(
                ids.next(), meta, "Úloha ${index + 1}: ${phrase(3)}", if (index % 4 == 0) TaskKind.assignment else TaskKind.homework,
                subjects[index % subjects.size].id, if (index % 2 == 0) tt else null,
                TaskDue.Date(Fixture.date("2026-10-05").adding(days = index)),
                priority = if (index % 10 == 0) TaskPriority.urgent else TaskPriority.normal, notes = if (index % 3 == 0) phrase(10) else null,
                subtasks = if (index % 5 == 0) {
                    listOf(Subtask(ids.next(), meta, "Časť A", sortIndex = 0), Subtask(ids.next(), meta, "Časť B", sortIndex = 1))
                } else {
                    emptyList()
                },
            )
        }
        val exams = List(40) { index ->
            Exam(
                ids.next(), meta, tt, subjects[index % subjects.size].id, "Skúška ${index + 1}",
                if (index % 2 == 0) ExamKind.written else ExamKind.oral, Fixture.date("2027-01-10").adding(days = index), Fixture.time("09:00"),
                Fixture.time("12:00"), "A-${100 + index}", topics = listOf(phrase(2), phrase(2)), notes = if (index % 4 == 0) phrase(12) else null,
            )
        }
        val timetable = Timetable(
            tt, meta, "FMFI – Informatika, 2. ročník", "🎓",
            rotation = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.ReferenceWeek(Fixture.date("2026-09-21"), 1))),
            timeStructure = TimeStructure.FreeForm(90), fieldVisibility = FieldVisibility.all, defaultView = TimetableViewKind.timeBlocks,
        )
        return TabulaDatabase(
            settings = AppSettings(meta = meta, profile = UserProfile.university, activeTimetableID = tt), timetables = listOf(timetable),
            subjects = subjects, lessons = lessons, terms = listOf(winter, summer), breaks = breaks, tasks = tasks, exams = exams,
        )
    }

    /** A string of the one scalar [value]. */
    fun scalar(value: Int): String = String(Character.toChars(value))

    /** A small valid payload built directly (no database). */
    fun minimalPayload(): SharePayloadV1 =
        SharePayloadV1(
            timetable = ShareTimetable(name = "Mini", enabledDays = setOf(Weekday.monday, Weekday.tuesday),
                                      timeStructure = ShareTimeStructure.BellSchedule(0)),
            subjects = listOf(ShareSubject(name = "Math", color = ColorValue.of("#E53935")!!)),
            bellSchedules = listOf(ShareBellSchedule(name = "Normal", periods = listOf(
                SharePeriod(key = 0, start = Fixture.time("08:00"), end = Fixture.time("08:45")),
                SharePeriod(key = 1, start = Fixture.time("08:55"), end = Fixture.time("09:40"))))),
            lessons = listOf(ShareLesson(subject = 0, day = DayKey.Weekday(Weekday.monday), slot = ShareLessonSlot.Period(0, 1))),
        )

    /** Exported payload of a fixture database. */
    fun payload(db: TabulaDatabase, id: EntityID<Timetable>, includeTasks: Boolean = false): SharePayloadV1 =
        ShareExport.makePayload(db, id, includeTasks).payload

    /** An envelope wrapping arbitrary JSON text (bypasses the encoder, for hostile-payload tests). */
    fun envelope(json: String): String = envelope(json.toByteArray())

    /** An envelope wrapping arbitrary bytes as the decompressed JSON. */
    fun envelope(bytes: ByteArray): String = "1." + Base64URL.encode(ShareDeflate.compress(bytes))

    /** Canonical JSON text of a payload, skipping validation (to build invalid payload JSON). */
    fun unvalidatedJSON(payload: SharePayloadV1): String = TabulaJSON.encodeToString(payload)

    /** The error that decoding the envelope throws, or null. Any other exception fails the test. */
    fun errorDecoding(envelope: String): ShareError? = error { ShareCodec.decode(envelope) }

    /** The error that validating the payload throws, or null. */
    fun errorValidating(payload: SharePayloadV1): ShareError? = error { payload.validate() }

    private inline fun error(body: () -> Unit): ShareError? = try {
        body()
        null
    } catch (error: ShareError) {
        error
    }

    /** Materializes [payload] into an empty database and returns it with the new timetable's ID. */
    fun importIntoEmptyDatabase(payload: SharePayloadV1, namespace: Long = 0x1E_0000): Pair<TabulaDatabase, EntityID<Timetable>> {
        val imported = ShareImport.materialize(payload, SequentialIDGenerator(namespace), TestClock(0xBEEFu), Fixture.now)
        return imported.inserted(into = TabulaDatabase(settings = AppSettings(meta = Fixture.meta()))) to imported.timetable.id
    }
}