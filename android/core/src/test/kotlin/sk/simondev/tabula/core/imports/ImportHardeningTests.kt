package sk.simondev.tabula.core.imports

import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.share.ShareLimits

/** Hostile input and edge cases. */
class ImportHardeningTests {
    private fun assertOrdered(periods: List<ImportPeriod>) {
        for (period in periods) expect(period.start < period.end, period)
        for ((a, b) in periods.zipWithNext()) expect(a.end <= b.start, "$a $b")
    }

    /**
     * Huge and negative indices, Int.MAX_VALUE spans, NaN confidence, 10k cells, 100k-character text, non-finite line boxes:
     * no crash, bounded work, and every lesson still sits inside the period grid.
     */
    @Test fun hostileInputFinishesFast() {
        val long = "MAT 204 (A) ".repeat(10_000)
        val max = Int.MAX_VALUE
        val rng = TestRNG(0xB0_0B)
        val words = listOf("Po", "Ut", "MAT", "1\n7.00", long.take(50), "A: X 1")
        val cells = listOf(
            RecognizedCell("Po", max, max, max, max), RecognizedCell("Ut", 1_000_000_000, 0), RecognizedCell("St", -5, -1),
            RecognizedCell("Po", 1, 0, rowSpan = max), RecognizedCell(long, 1, 1, columnSpan = max),
            RecognizedCell("FYZ", 2, 2, Int.MIN_VALUE, Int.MIN_VALUE, confidence = Double.NaN),
        ) + List(10_000) {
            cell(words.random(rng), rng.nextInt(300), rng.nextInt(300), rng.nextInt(-3, 101), rng.nextDouble(-1.0, 2.0))
        }
        val lines = List(10_000) { index ->
            val x = if (index % 3 == 0) Double.POSITIVE_INFINITY else (index % 100) / 100.0
            val y = if (index % 5 == 0) Double.NaN else (index % 90) / 90.0
            val height = if (index % 11 == 0) 1e9 else 0.01
            RecognizedLine(if (index % 7 == 0) "Po" else long, NormalizedRect(x, y, 0.01, height), Double.NaN)
        }
        val candidates = assertTimeout<List<ImportCandidate>>(Duration.ofSeconds(30)) {
            listOf(RecognizedTable(cells = cells), RecognizedTable(lines = lines)).map { TimetableImportParser.parse(it) }
        }
        for (candidate in candidates) {
            expect(candidate.periods.size <= ShareLimits.maxPeriodsPerSchedule)
            assertOrdered(candidate.periods)
            val numbers = candidate.periods.map { it.number }
            for (lesson in candidate.lessons) {
                val first = numbers.indexOf(lesson.period)
                expect(first >= 0 && lesson.span >= 1 && first + lesson.span <= numbers.size)
                expect(lesson.sourceText.length <= RecognizedTable.Bounds.maxText)
                expect(lesson.confidence in 0.0..1.0)
            }
        }
        val bounded = RecognizedTable(cells = cells).gridCells
        expect(bounded.size <= RecognizedTable.Bounds.maxItems)
        expect(bounded.all { it.row in 0..<256 && it.columnSpan in 1..64 && it.rowSpan in 1..64 })
    }

    /** Hungarian one-letter days next to one-letter lessons: the label column wins, with and without a header row. */
    @Test fun hungarianLetterDaysBeatLetterLessons() {
        for (shift in listOf(1, 0)) {
            val header = if (shift == 1) (1..5).map { cell("$it", 0, it) } else emptyList()
            val days = listOf("H", "K", "Sze", "Cs", "P").mapIndexed { index, label -> cell(label, index + shift, 0) }
            val monday = listOf("K", "P", "V", "H").mapIndexed { column, lesson -> cell(lesson, shift, column + 1) }
            val cells = header + days + monday + cell("Cs", 2 + shift, 3)
            val candidate = TimetableImportParser.parse(RecognizedTable(languages = listOf("hu"), cells = cells))
            candidate.orientation shouldBe ImportOrientation.daysAsRows
            candidate.days shouldBe Weekday.entries.take(5)
            candidate.lessons.map { "${it.day.rawValue} ${it.period} ${it.subject}" } shouldBe listOf("1 1 K", "1 2 P", "1 3 V", "1 4 H", "3 3 Cs")
        }
    }

    @Test fun twelveHourHeaders() {
        val cases = listOf(
            Triple("10:00–10:50 a.m.", "10:00", "10:50"), Triple("12:00–12:50", "12:00", "12:50"), Triple("1:00–1:50 p.m.", "13:00", "13:50"),
            Triple("2:00-2:50PM", "14:00", "14:50"), Triple("11:30–12:20 p.m.", "11:30", "12:20"), Triple("12:30–1:15", "12:30", "13:15"),
            Triple("12:15 a.m.", "00:15", null),
        )
        for ((text, start, end) in cases) {
            val header = ImportBellInference.header(text)
            expect(header.start == LocalTime.parse(start), text)
            expect(header.end == end?.let(LocalTime::parse), text)
            expect(ImportBellInference.isHeaderLike(text), text)
        }
    }

    @Test fun twelveHourStartsAfterNoonMoveOn() {
        val headers = listOf("11:00", "12:00", "01:00", "02:00").map { ImportBellInference.Header(start = Fixture.time(it)) }
        val (periods, _) = ImportBellInference.periods(listOf(1, 2, 3, 4), headers)
        periods.map { it.start.isoString } shouldBe listOf("11:00", "12:00", "13:00", "14:00")
    }

    /** Many columns without times must not clamp to the end of the day and duplicate periods. */
    @Test fun manyAssumedPeriodsStayDistinct() {
        val (periods, notices) = ImportBellInference.periods((1..40).toList(), List(40) { ImportBellInference.Header() })
        periods.size shouldBe 40
        notices shouldBe listOf(ImportNotice.timesAssumed)
        assertOrdered(periods)
        // A late printed start with many interpolated columns after it falls back to the assumed schedule.
        val late = listOf(ImportBellInference.Header(start = Fixture.time("22:00"))) + List(30) { ImportBellInference.Header() }
        val (fallback, lateNotices) = ImportBellInference.periods((1..31).toList(), late)
        fallback.size shouldBe 31
        lateNotices shouldBe listOf(ImportNotice.timesAssumed)
        assertOrdered(fallback)
        // End to end: 45 header-less columns are capped to the share limit and still make a valid payload.
        val candidate = TimetableImportParser.parse(RecognizedTable(cells = listOf(cell("Po", 0, 0)) + (1..45).map { cell("L$it", 0, it) }))
        candidate.periods.size shouldBe ShareLimits.maxPeriodsPerSchedule
        ImportPayloadBuilder.payload(candidate, name = "T", bellScheduleName = "B")
    }

    @Test fun reconciliationStoresTheCellsSpelling() {
        val candidate = parse(listOf(
            cell("1", 0, 1), cell("Po", 1, 0), cell("Odborná prax\nZŠ Hlboká ulica", 1, 1), cell("Ut", 2, 0),
            cell("Matematika\n2O4", 2, 1, confidence = 0.4),
        ))
        val result = ImportReconciliation.apply(listOf(
            NormalisationSuggestion(0, room = NormalisedValue.Value("zs hlboka ULICA")),
            NormalisationSuggestion(1, subject = NormalisedValue.Value("M"), room = NormalisedValue.Value("204")),
        ), candidate)
        result.lessons[0].room shouldBe "ZŠ Hlboká ulica" // the cell's spelling, not the model's
        result.lessons[0].notes shouldBe null
        result.lessons[1].room shouldBe "204" // agrees with the parser's value: unchanged
        result.lessons[1].subject shouldBe "Matematika" // one character: a question, never applied
        expect(ImportAlternative(ImportField.subject, ImportAlternativeKind.normaliser, listOf("Matematika", "M")) in result.lessons[1].alternatives)
        ImportText.verbatimSpan("h4p1", "Teor.\nH4PI") shouldBe "H4PI"
        ImportText.verbatimSpan("x", "x y") shouldBe null
    }

    @Test fun unreadableStartWithReadableEndIsInterpolated() {
        val headers = listOf("25:00-8:45", "8:55-9:40", "9:50-10:35").map(ImportBellInference::header)
        headers[0].let { it.start to it.end } shouldBe (null to LocalTime.parse("08:45"))
        val (periods, notices) = ImportBellInference.periods(listOf(1, 2, 3), headers)
        periods.map { "${it.start}-${it.end}" } shouldBe listOf("08:00-08:45", "08:55-09:40", "09:50-10:35")
        periods.map { it.timeSource } shouldBe listOf(ImportTimeSource.assumed, ImportTimeSource.printed, ImportTimeSource.printed)
        notices shouldBe listOf(ImportNotice.timesAssumed)
    }
}
