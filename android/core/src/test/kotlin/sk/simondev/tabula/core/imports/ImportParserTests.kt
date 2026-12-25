package sk.simondev.tabula.core.imports

import java.time.Instant
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.share.ShareImport
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.HybridLogicalClock

internal fun cell(text: String, row: Int, column: Int, span: Int = 1, confidence: Double = 0.95) =
    RecognizedCell(text, row, column, columnSpan = span, confidence = confidence)

internal fun parse(cells: List<RecognizedCell>, languages: List<String> = listOf("sk")): ImportCandidate =
    TimetableImportParser.parse(RecognizedTable(languages = languages, cells = cells))

private fun split(text: String, languages: List<String> = listOf("sk"), options: ImportParserOptions = ImportParserOptions()): ImportCellSplitter.Part {
    val parts = ImportCellSplitter.split(text, options, languages)
    expect(parts.size == 1, "$text: ${parts.size} parts")
    return parts[0]
}

class ImportDayTests {
    @Test fun recognisesDay() {
        val names = listOf(
            "Po Pondelok Monday Montag Poniedziałek Hétfő Luni Lundi Пн Понедељак 月 星期一 Pond.", "Utorok Marți",
            "Mittwoch Sr Sze Mercredi (水)", "Štvrtok Stvrtok Čt Thu Czwartek Csütörtök Joi Четвер Četvrtak Cet",
            "Piatok Pá Fr Ven П'ятниця 金曜日 周五",
        )
        names.forEachIndexed { day, texts ->
            for (text in texts.split(" ")) expect(Weekday.entries[day] in ImportVocabulary.days(text), text)
        }
        expect(Weekday.monday in ImportVocabulary.days("Po 1.9."))
    }

    @Test fun ignoresNonDays() {
        for (text in listOf("Matematika", "204", "", "1", "7.00", "SPAJ", "prax")) expect(ImportVocabulary.days(text).isEmpty(), text)
    }

    @Test fun ambiguousAbbreviationsResolveByOrder() {
        fun days(labels: String, lessons: List<String>, language: String): List<Weekday> {
            val names = labels.split(" ")
            return parse(names.mapIndexed { row, name -> cell(name, row, 0) } + lessons.mapIndexed { row, text -> cell(text, row, 1) }, listOf(language)).days
        }
        // Slovak without diacritics: St, St = Wednesday, Thursday. German Sa, So = Saturday, Sunday; Czech So, Ne.
        days("Po Ut St St Pi", listOf("XA", "XB", "XC", "XD", "XE"), "sk") shouldBe Weekday.entries.take(5)
        days("Fr Sa So", List(3) { "Mathe" }, "de") shouldBe Weekday.entries.drop(4)
        days("Pá So Ne", List(3) { "MAT" }, "cs") shouldBe Weekday.entries.drop(4)
    }
}

class ImportBellTests {
    private fun headers(vararg starts: String) = starts.map { ImportBellInference.Header(start = Fixture.time(it)) }

    @Test fun header() {
        val cases = listOf(
            Quad("1\n7.00", 1, "07:00", null), Quad("08:00–08:45", null, "08:00", "08:45"), Quad("8.00-8.45", null, "08:00", "08:45"),
            Quad("1. hod\n8:00-8:45", 1, "08:00", "08:45"), Quad("第3节\n10:00-10:45", 3, "10:00", "10:45"),
            Quad("2\n8h55-9h50", 2, "08:55", "09:50"), Quad("Period 4\n10:55", 4, "10:55", null), Quad("12", 12, null, null),
            Quad("0\n7:10", 0, "07:10", null),
        )
        for ((text, number, start, end) in cases) {
            val header = ImportBellInference.header(text)
            expect(header == ImportBellInference.Header(number, start?.let(LocalTime::parse), end?.let(LocalTime::parse)), "$text: $header")
        }
    }

    @Test fun headerLike() {
        for (text in listOf("1", "7.00", "1\n7.00", "1. hod", "08:00-08:45", "第1节", "1限", "Period 3", "3. Std")) {
            expect(ImportBellInference.isHeaderLike(text), text)
        }
        for (text in listOf("MAT", "SPAJ\n3P1", "Room 12", "Rozvrh 3.A", "")) expect(!ImportBellInference.isHeaderLike(text), text)
        expect(ImportBellInference.isHeaderLike("204")) // a bare number is never a lesson
    }

    @Test fun ascStartsGive45MinuteLessons() {
        val (periods, notices) = ImportBellInference.periods((1..13).toList(), headers(
            "07:00", "07:50", "08:40", "09:30", "10:20", "11:10", "12:00", "12:50", "13:50", "14:40", "15:30", "16:20", "17:10",
        ))
        periods.map { it.end.isoString } shouldBe listOf(
            "07:45", "08:35", "09:25", "10:15", "11:05", "11:55", "12:45", "13:35", "14:35", "15:25", "16:15", "17:05", "17:55",
        )
        notices shouldBe listOf(ImportNotice.endTimesInferred)
    }

    @Test fun universityStartsGive90MinuteBlocks() {
        val (periods, _) = ImportBellInference.periods(listOf(1, 2, 3), headers("07:30", "09:10", "10:50"))
        periods.map { it.end.isoString } shouldBe listOf("09:00", "10:40", "12:20")
    }

    @Test fun noTimesAreAssumedAndSaid() {
        val (periods, notices) = ImportBellInference.periods(listOf(1, 2), List(2) { ImportBellInference.Header() })
        periods.map { it.start.isoString } shouldBe listOf("08:00", "08:55")
        expect(periods.all { it.timeSource == ImportTimeSource.assumed })
        notices shouldBe listOf(ImportNotice.timesAssumed)
    }

    @Test fun misreadStartIsInterpolatedAndPeriodsNeverOverlap() {
        // "9.30" misread as "3.30" breaks the order: it is replaced, never trusted.
        val (periods, _) = ImportBellInference.periods(listOf(1, 2, 3, 4), headers("08:00", "08:55", "03:30", "10:45"))
        periods.size shouldBe 4
        for ((a, b) in periods.zipWithNext()) expect(a.start < a.end && a.end <= b.start)
        periods[2].timeSource shouldBe ImportTimeSource.assumed
    }
}

class ImportSplitTests {
    @Test fun subjectAndRoom() {
        val cases = listOf(
            Triple("SPAJ 3P1", "SPAJ", "3P1"), Triple("Muzejná pedagogika H5S1", "Muzejná pedagogika", "H5S1"), Triple("MPV Aula", "MPV", "Aula"),
            Triple("prax\naaa", "prax", "aaa"), Triple("Teor. a prax vyuč. hist. I\nH4P1", "Teor. a prax vyuč. hist. I", "H4P1"),
            Triple("TPVAJ1\nAula", "TPVAJ1", "Aula"), Triple("Matematyka sala 12", "Matematyka", "sala 12"),
            Triple("Fyzika\nB-204", "Fyzika", "B-204"), Triple("Математика\nкаб. 21", "Математика", "каб. 21"), Triple("数学\n301", "数学", "301"),
        )
        for ((text, subject, room) in cases) {
            val part = split(text)
            part.subject shouldBe subject
            part.room shouldBe room
            expect(part.reasons.isEmpty(), "$text: ${part.reasons}")
        }
    }

    @Test fun teachersAndTypes() {
        var part = split("Matematika\n204\nMgr. Kováčová")
        listOf(part.subject, part.room, part.teacher) shouldBe listOf("Matematika", "204", "Mgr. Kováčová")
        split("Fyzika\nLab F\nMgr. Horváth, PhD.").teacher shouldBe "Mgr. Horváth, PhD."
        part = split("Analýza (P)\nAula")
        part.subject shouldBe "Analýza"
        part.lessonType shouldBe LessonType.lecture
        part = split("Algorithms (Lab)\nB204", listOf("en"))
        part.subject shouldBe "Algorithms"
        part.lessonType shouldBe LessonType.lab
        part.room shouldBe "B204"
        split("線形代数\n301\n田中先生", listOf("ja")).teacher shouldBe "田中先生"
        // "(P)" is only a type code for languages that use it.
        split("Analysis (P)", listOf("en")).lessonType shouldBe null
    }

    @Test fun lookAlikesAreCorrectedAndAsked() {
        val part = split("Matematika\n2O4")
        part.room shouldBe "204"
        part.reasons.toSet() shouldBe setOf(ImportConfidenceReason.ocrConfusion)
        part.alternatives shouldBe listOf(ImportAlternative(ImportField.room, ImportAlternativeKind.ocrReading, listOf("204", "2O4")))
        split("Informatika\nI3").room shouldBe "I3" // a letter before a digit is a real room code
    }

    @Test fun hiddenFieldsGoToNotes() {
        val part = split("Mathe\nR104\nHerr Becker", listOf("de"), ImportParserOptions(enabledFields = setOf(LessonField.room)))
        part.room shouldBe "R104"
        part.teacher shouldBe null
        part.notes shouldBe listOf("Herr Becker")
    }

    @Test fun unclearExtraTextIsKeptAndQuestioned() {
        val part = split("Odborná prax\nZŠ Hlboká ulica")
        part.subject shouldBe "Odborná prax"
        part.notes shouldBe listOf("ZŠ Hlboká ulica")
        part.reasons.toSet() shouldBe setOf(ImportConfidenceReason.ambiguousSplit)
        part.alternatives.first().kind shouldBe ImportAlternativeKind.split
    }

    @Test fun knownSubjectAbbreviation() {
        val options = ImportParserOptions(knownSubjects = listOf("Biológia", "Matematika"))
        val part = split("Bio\n204", options = options)
        part.subject shouldBe "Bio"
        part.alternatives shouldBe listOf(ImportAlternative(ImportField.subject, ImportAlternativeKind.abbreviation, listOf("Bio", "Biológia")))
        split("matematika\n204", options = options).subject shouldBe "Matematika" // exact match takes the known spelling
    }

    @Test fun weekMarkers() {
        for (text in listOf("MAT 204 (A)\nFYZ 105 (B)", "A: MAT 204\nB: FYZ 105", "MAT 204 (A) / FYZ 105 (B)", "MAT 204\n(A)\nFYZ 105\n(B)")) {
            val parts = ImportCellSplitter.split(text, ImportParserOptions(), listOf("sk"))
            parts.map { Triple(it.subject, it.room, it.weeks) } shouldBe listOf(Triple("MAT", "204", setOf(1)), Triple("FYZ", "105", setOf(2)))
        }
    }
}

class ImportParserStructureTests {
    /** A small aSc-style table: header "1"/"7.00", rows Po–Ut, a two-period merged cell and an empty cell. */
    private val asc = listOf(
        cell("1\n7.00", 0, 1), cell("2\n7.50", 0, 2), cell("3\n8.40", 0, 3), cell("Po", 1, 0), cell("prax\naaa", 1, 2, span = 2),
        cell("Ut", 2, 0), cell("SPAJ\n3P1", 2, 1), cell("", 2, 2), cell("SAL\n3S1", 2, 3),
    )

    @Test fun daysAsRows() {
        val candidate = parse(asc)
        candidate.orientation shouldBe ImportOrientation.daysAsRows
        candidate.days shouldBe listOf(Weekday.monday, Weekday.tuesday)
        candidate.periods.map { it.number } shouldBe listOf(1, 2, 3)
        candidate.lessons.map { "${it.day.rawValue} ${it.period}+${it.span} ${it.subject} ${it.room ?: ""}" } shouldBe
            listOf("1 2+2 prax aaa", "2 1+1 SPAJ 3P1", "2 3+1 SAL 3S1")
        expect(candidate.lessons.all { it.reasons.isEmpty() && !it.needsReview })
    }

    @Test fun daysAsColumnsIsTheTranspose() {
        val rows = parse(asc)
        val columns = parse(asc.map { it.copy(row = it.column, column = it.row, rowSpan = it.columnSpan, columnSpan = it.rowSpan) })
        columns.orientation shouldBe ImportOrientation.daysAsColumns
        columns.lessons.map { it.subject to it.span } shouldBe rows.lessons.map { it.subject to it.span }
    }

    @Test fun emptyAndDaylessInput() {
        parse(emptyList()).notices shouldBe listOf(ImportNotice.emptyInput)
        parse(listOf(cell("", 0, 0))).notices shouldBe listOf(ImportNotice.emptyInput)
        val none = parse(listOf(cell("MAT", 0, 0), cell("FYZ", 0, 1)))
        none.notices shouldBe listOf(ImportNotice.noDaysFound)
        none.lessons shouldBe emptyList()
    }

    @Test fun overlapsAreConflictsAndLowOCRIsFlagged() {
        val base = listOf(cell("1", 0, 1), cell("2", 0, 2), cell("Po", 1, 0), cell("MAT", 1, 1, span = 2), cell("FYZ", 2, 2, confidence = 0.3))
        // A second "Po" row starts a new block (week B), so no conflict there; without it the day has two rows that overlap.
        parse(base + cell("Po", 2, 0)).weekCycleLength shouldBe 2
        val overlap = parse(base)
        expect(overlap.lessons.all { ImportConfidenceReason.timeConflict in it.reasons })
        expect(ImportConfidenceReason.ocrLow in overlap.lessons[1].reasons && overlap.lessons[1].needsReview)
    }

    @Test fun unreadableLabelTakesTheNextDay() {
        val candidate = parse(listOf(cell("Po", 0, 0), cell("MAT", 0, 1), cell("?t", 1, 0), cell("FYZ", 1, 1), cell("St", 2, 0), cell("CHE", 2, 1)))
        candidate.lessons.map { it.day } shouldBe listOf(Weekday.monday, Weekday.tuesday, Weekday.wednesday)
        candidate.lessons[1].reasons shouldBe
            setOf(ImportConfidenceReason.unknownDay, ImportConfidenceReason.unknownPeriod, ImportConfidenceReason.timeInferred) // no header row either
    }

    /**
     * Property: on random tables the parser never makes a lesson from nothing, keeps every lesson inside the period grid, is
     * deterministic, and its result always becomes a valid share payload.
     */
    @Test fun randomTablesProperties() {
        val rng = TestRNG(0x1A_B0_C7)
        val words = listOf("MAT", "FYZ 204", "Aula", "SJL\n3P1", "", "7.00", "Mgr. Novák", "(P)", "A: X 1", "B: Y 2", "2O4", "Po", "lab")
        val days = listOf("Po", "Ut", "St", "Št", "Pi", "Mo", "Di", "??")
        val budget = FailureBudget()
        repeat(300) {
            val rows = rng.nextInt(1, 9)
            val columns = rng.nextInt(1, 11)
            val cells = (1..columns).map { cell(if (rng.nextBoolean()) "$it\n${7 + it}.00" else "", 0, it) }.toMutableList()
            for (row in 1..rows) {
                cells += cell(days.random(rng), row, 0)
                var column = 1
                while (column <= columns) {
                    val span = rng.nextInt(1, 4)
                    cells += cell(words.random(rng), row, column, span, rng.nextDouble(0.2, 1.0))
                    column += span
                }
            }
            val candidate = parse(cells)
            parse(cells) shouldBe candidate
            val texts = cells.map { it.text }.toSet()
            val numbers = candidate.periods.map { it.number }
            for (lesson in candidate.lessons) {
                val first = numbers.indexOf(lesson.period)
                val isFine = lesson.sourceText in texts && lesson.subject.isNotEmpty() && first >= 0 && first + lesson.span <= numbers.size &&
                    lesson.confidence in 0.0..1.0
                if (!isFine) budget.record("bad lesson $lesson in $cells")
            }
            for ((a, b) in candidate.periods.zipWithNext()) {
                if (!(a.start < a.end && a.end <= b.start)) budget.record("overlapping periods ${candidate.periods}")
            }
            if (candidate.lessons.isNotEmpty()) try {
                ImportPayloadBuilder.payload(candidate, name = "T", bellScheduleName = "B")
            } catch (error: ShareError) {
                budget.record("payload $error for $candidate")
            }
        }
        budget.verify()
    }
}

class ImportClusteringTests {
    private fun line(text: String, x: Double, y: Double, width: Double = 0.04) =
        RecognizedLine(text, NormalizedRect(x - width / 2, y, width, 0.015), 0.9)

    private fun parse(lines: List<RecognizedLine>) = TimetableImportParser.parse(RecognizedTable(lines = lines))

    @Test fun daysAsRowsWithHeaderAndMultiLineCells() {
        val lines = listOf(
            line("1", 0.3, 0.05), line("7.00", 0.3, 0.07), line("2", 0.6, 0.05), line("7.50", 0.6, 0.07), line("Po", 0.05, 0.2),
            line("MAT", 0.3, 0.19), line("204", 0.3, 0.21), line("Ut", 0.05, 0.4), line("FYZ", 0.6, 0.39), line("105", 0.6, 0.41),
        )
        LineClustering.cells(lines).map { "${it.row},${it.column} ${it.text}" } shouldBe
            listOf("0,1 1\n7.00", "0,2 2\n7.50", "1,0 Po", "1,1 MAT\n204", "2,0 Ut", "2,2 FYZ\n105")
        parse(lines).lessons.map { "${it.day.rawValue} ${it.period} ${it.subject} ${it.room ?: ""}" } shouldBe listOf("1 1 MAT 204", "2 2 FYZ 105")
    }

    @Test fun wideLineIsAMergedCell() {
        val lesson = parse(listOf(
            line("1", 0.25, 0.05), line("2", 0.5, 0.05), line("3", 0.75, 0.05), line("Po", 0.05, 0.2),
            line("Odborná prax v škole", 0.375, 0.2, width = 0.3), line("Ut", 0.05, 0.4),
        )).lessons.first()
        lesson.period shouldBe 1
        lesson.span shouldBe 2
    }

    @Test fun daysAcrossThePage() {
        val candidate = parse(listOf(
            line("Mon", 0.3, 0.05), line("Tue", 0.6, 0.05), line("1", 0.05, 0.2), line("2", 0.05, 0.4), line("Maths", 0.3, 0.2), line("Art", 0.6, 0.4),
        ))
        candidate.orientation shouldBe ImportOrientation.daysAsColumns
        candidate.lessons.map { "${it.day.rawValue} ${it.period} ${it.subject}" } shouldBe listOf("1 1 Maths", "2 2 Art")
    }

    @Test fun noAnchorsStillGivesAGrid() {
        LineClustering.cells(listOf(line("a", 0.2, 0.1), line("b", 0.6, 0.1), line("c", 0.2, 0.5))).map { "${it.row},${it.column} ${it.text}" } shouldBe
            listOf("0,0 a", "0,1 b", "1,0 c")
    }
}

class ImportReconciliationTests {
    private val candidate = parse(listOf(
        cell("1\n8:00-8:45", 0, 1), cell("2\n8:55-9:40", 0, 2), cell("Po", 1, 0), cell("Matematika\n2O4", 1, 1, confidence = 0.5),
        cell("Odborná prax\nZŠ Hlboká ulica", 1, 2), cell("Ut", 2, 0), cell("Bio\n105", 2, 1),
    ))

    /** Runs [ImportReconciliation.normalise] with a normaliser that never really suspends. */
    private fun normalise(normaliser: CellNormaliser): ImportCandidate {
        var result: Result<ImportCandidate>? = null
        suspend { ImportReconciliation.normalise(candidate, normaliser) }.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
        return result!!.getOrThrow()
    }

    @Test fun requestHoldsOnlyLowConfidenceCells() {
        val request = ImportReconciliation.request(candidate)
        request.cells.map { it.id } shouldBe listOf(0, 1)
        request.cells[0].reasons shouldBe listOf(ImportConfidenceReason.ocrLow, ImportConfidenceReason.ocrConfusion)
    }

    @Test fun deterministicNormaliserChangesNothing() {
        normalise(DeterministicNormaliser) shouldBe candidate
    }

    @Test fun verbatimValuesApplyOthersBecomeQuestions() {
        fun value(text: String) = NormalisedValue.Value(text)
        val result = ImportReconciliation.apply(listOf(
            NormalisationSuggestion(1, subject = value("Odborná prax"), room = value("ZŠ Hlboká ulica")), // verbatim
            NormalisationSuggestion(0, subject = value("Matematika (Mathematics)"), room = NormalisedValue.Unknown(listOf("204", "2O4"))),
            NormalisationSuggestion(2, subject = value("Biológia")), // id 2 is not low-confidence: ignored
            NormalisationSuggestion(99, subject = value("Invented")), // unknown cell: ignored
        ), candidate)
        result.lessons.size shouldBe candidate.lessons.size
        result.lessons[1].room shouldBe "ZŠ Hlboká ulica"
        expect(ImportConfidenceReason.ambiguousSplit !in result.lessons[1].reasons && ImportConfidenceReason.normaliser in result.lessons[1].reasons)
        expect(result.lessons[1].confidence > candidate.lessons[1].confidence)
        result.lessons[0].subject shouldBe "Matematika" // not in the cell: offered, not applied
        expect(ImportAlternative(ImportField.subject, ImportAlternativeKind.normaliser, listOf("Matematika", "Matematika (Mathematics)")) in
            result.lessons[0].alternatives)
        result.lessons[2] shouldBe candidate.lessons[2]
        expect(result.lessons.none { it.subject == "Invented" })
    }

    @Test fun failingNormaliserFallsBack() {
        normalise { throw IllegalStateException("unavailable") } shouldBe candidate
    }

    @Test fun jsonShapes() {
        Fixture.json(NormalisedValue.Value("204")) shouldBe """{"kind":"value","value":"204"}"""
        Fixture.decode(NormalisedValue, """{"kind":"unknown","alternatives":["a","b"]}""") shouldBe NormalisedValue.Unknown(listOf("a", "b"))
        val table = RecognizedTable(
            languages = listOf("sk"), cells = listOf(cell("Po", 0, 0)), lines = listOf(RecognizedLine("x", NormalizedRect(0.0, 0.0, 1.0, 1.0))),
        )
        Fixture.roundTrip(RecognizedTable, table) shouldBe table
        Fixture.roundTrip(ImportCandidate, candidate) shouldBe candidate
        // Minimal hand-written cell JSON: spans and confidence default.
        Fixture.decode(RecognizedCell, """{"text":"Po","row":1,"column":0}""") shouldBe RecognizedCell("Po", 1, 0, 1, 1, null, 1.0)
    }

    @Test fun payloadImportsThroughTheSharePath() {
        val payload = ImportPayloadBuilder.payload(candidate, name = "Rozvrh", bellScheduleName = "Zvonenie")
        payload.subjects.map { it.name } shouldBe listOf("Matematika", "Odborná prax", "Bio")
        payload.bellSchedules[0].periods.map { it.key } shouldBe listOf(1, 2)
        payload.lessons.size shouldBe 3
        payload.timetable.enabledDays shouldBe setOf(Weekday.monday, Weekday.tuesday)
        payload.timetable.fieldVisibility shouldBe setOf(LessonField.room, LessonField.notes)
        ShareImport.materialize(payload, SequentialIDGenerator(namespace = 0x1A), HybridLogicalClock(0x1Au), Instant.EPOCH).lessons.size shouldBe 3
    }
}
