package sk.simondev.tabula.core.imports

import java.io.File
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertTimeout
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.share.ShareLessonSlot
import sk.simondev.tabula.core.support.*

/**
 * Realistic pictures: `ocr/<name>.json` is what a reader saw in them and `truth.json` is what is printed.
 * Scores the parser on real OCR, by day and clock time as the user sees it.
 */
class ImportImageEvalTests {
    private class TruthLesson(
        val day: Int, val start: Int, val end: Int?, val subject: String, val room: String?, val teacher: String?, val span: Int?,
    )

    private val directory = File(Golden.fixtures, "import-images")

    private fun truth(directory: File): Map<String, List<TruthLesson>> {
        val json = TabulaJSON.parse(File(directory, "truth.json").readBytes()) as JSONValue.Object
        fun minutes(value: JSONValue?) = (value as? JSONValue.Text)?.value?.split(':')?.let { (hour, minute) -> hour.toInt() * 60 + minute.toInt() }
        return json.members.toSortedMap().mapValues { (_, lessons) ->
            (lessons as JSONValue.Array).items.map { item ->
                val lesson = (item as JSONValue.Object).members
                fun text(key: String) = (lesson[key] as? JSONValue.Text)?.value
                fun int(key: String) = (lesson[key] as? JSONValue.Integer)?.value?.toInt()
                TruthLesson(
                    int("day")!!, minutes(lesson["start"])!!, minutes(lesson["end"]), text("subject")!!, text("room"), text("teacher"), int("span"),
                )
            }
        }
    }

    private fun same(a: String?, b: String?) = ImportText.fold(a.orEmpty()) == ImportText.fold(b.orEmpty())

    private class Score(val truth: Int, val slot: Int, val correct: Int, val extra: Int, val flagged: Int, val flaggedWrong: Int, val wrong: List<String>)

    /** Scores `<name>.json` in [ocr] for every picture that has one. */
    private fun score(ocr: File, pictures: File = directory): Map<String, Score> = truth(pictures).filterKeys { File(ocr, "$it.json").exists() }.mapValues { (name, truth) ->
        var slot = 0
        var correct = 0
        var flagged = 0
        var flaggedWrong = 0
        val wrong = ArrayList<String>()
        val table = TabulaJSON.decode(RecognizedTable, File(ocr, "$name.json").readBytes())
        // Names are "sk-…" or "blind-ro-…": the picture's language, as the app's language would be.
        val language = name.split('-').firstOrNull { it.length == 2 }
        val candidate = TimetableImportParser.parse(table, ImportParserOptions(language = language))
        val periods = candidate.periods.associateBy { it.number }
        val left = candidate.lessons.toMutableList()
        for (lesson in truth) {
            val expected = "${lesson.day} ${lesson.start / 60}:${lesson.start % 60} ${lesson.subject}|${lesson.room}|${lesson.teacher}"
            val found = left
                .filter { it.day.rawValue == lesson.day && (it.times?.start ?: periods[it.period]?.start)?.minuteOfDay == lesson.start }
                .minByOrNull { (if (same(it.subject, lesson.subject)) 0 else 2) + (if (same(it.teacher, lesson.teacher)) 0 else 1) }
            if (found == null) {
                wrong += "missing $expected"
                continue
            }
            left.remove(found)
            val last = periods[found.period + maxOf(1, found.span) - 1]
            val end = if (lesson.end == null) found.span == (lesson.span ?: 1) else (found.times?.end ?: last?.end)?.minuteOfDay == lesson.end
            slot += 1
            if (found.needsReview) flagged += 1
            if (end && same(found.subject, lesson.subject) && same(found.room, lesson.room) && same(found.teacher, lesson.teacher)) correct += 1
            else {
                if (found.needsReview) flaggedWrong += 1
                wrong += "$expected -> ${found.subject}|${found.room}|${found.teacher}${if (end) "" else " end"}"
            }
        }
        Score(truth.size, slot, correct, left.size, flagged, flaggedWrong, wrong + left.map { "extra ${it.day.rawValue} ${it.period} ${it.subject}|${it.room}" })
    }

    @Test fun realOCR() {
        val scores = score(File(directory, "ocr")).values
        val expected = scores.sumOf { it.truth }
        val slot = scores.sumOf { it.slot }
        val correct = scores.sumOf { it.correct }
        val extra = scores.sumOf { it.extra }
        println("IMPORT-IMAGES truth $expected slot $slot correct $correct extra $extra")
        // Measured with Swift: 417 of 417 slots, 405 fully right, nothing invented (docs/eval/IMPORT_EVAL.md).
        expect(scores.size == 21)
        expect(slot * 100 >= expected * 97)
        expect(correct * 100 >= expected * 93)
        expect(extra <= 3)
    }

    /** Prints the score of what the Android app read: `TABULA_OCR=<dir of android/tools/import-eval.sh>`, `TABULA_PICTURES=<dir with truth.json>` for other pictures. */
    @Test @EnabledIfEnvironmentVariable(named = "TABULA_OCR", matches = ".+")
    fun androidOCR() {
        val scores = score(File(System.getenv("TABULA_OCR")), System.getenv("TABULA_PICTURES")?.let(::File) ?: directory)
        for ((name, score) in scores) {
            println("PICTURE | $name | ${score.truth} | ${score.slot} | ${score.correct} | ${score.extra} | ${score.flagged} | ${score.flaggedWrong} |")
            for (line in score.wrong) println("WRONG $name: $line")
        }
        val all = scores.values
        println("PICTURE | all ${scores.size} | ${all.sumOf { it.truth }} | ${all.sumOf { it.slot }} | ${all.sumOf { it.correct }} | ${all.sumOf { it.extra }} | ${all.sumOf { it.flagged }} | ${all.sumOf { it.flaggedWrong }} |")
    }
}

class CellRegionsTests {
    /** White paper with black lines: a header row of three cells over one merged cell; [lean] shears it. */
    private fun page(lean: Double): ImportPixels {
        val w = 400
        val h = 300
        val rgb = ByteArray(w * h * 3) { -1 }
        fun dot(x: Double, y: Double) {
            val px = x.toInt()
            val py = (y + lean * x).toInt()
            for ((dx, dy) in listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1)) {
                if (px + dx < w && py + dy < h) for (c in 0..<3) rgb[((py + dy) * w + px + dx) * 3 + c] = 0
            }
        }
        for (x in 80..680) for (y in listOf(40.0, 100.0, 160.0, 220.0)) dot(x / 2.0, y)
        for (y in 80..440) for (x in listOf(40.0, 140.0, 240.0, 340.0)) if (!(y in 320..440 && x == 240.0)) dot(x, y / 2.0)
        return ImportPixels.of(w, h, rgb)!!
    }

    @Test fun mergedCellsKeepTheirSpan() {
        val texts = listOf(
            Triple("Po", 90, 70), Triple("Ut", 190, 70), Triple("St", 290, 70), Triple("a", 90, 130), Triple("b", 190, 130), Triple("c", 290, 130),
            Triple("d", 90, 190), Triple("ee", 290, 190),
        )
        for (lean in listOf(0.0, 0.12)) {
            val lines = texts.map { (text, x, y) ->
                RecognizedLine(text, NormalizedRect((x - 10) / 400.0, (y + lean * x - 6) / 300, 20 / 400.0, 12 / 300.0))
            }
            val table = CellRegions.attach(RecognizedTable(lines = lines), page(lean))
            expect(table.lines.all { it.cell != null })
            table.gridCells.associate { it.text to listOf(it.row, it.column, it.columnSpan) } shouldBe mapOf(
                "Po" to listOf(0, 0, 1), "Ut" to listOf(0, 1, 1), "St" to listOf(0, 2, 1), "a" to listOf(1, 0, 1), "b" to listOf(1, 1, 1),
                "c" to listOf(1, 2, 1), "d" to listOf(2, 0, 1), "ee" to listOf(2, 1, 2),
            )
        }
    }

    @Test fun badPixelsAreRefused() {
        ImportPixels.of(10, 10, ByteArray(0)) shouldBe null
        ImportPixels.of(1, 1, ByteArray(3)) shouldBe null
        ImportPixels.of(Int.MAX_VALUE, 2, ByteArray(0)) shouldBe null
    }

    @Test fun tilesReplaceThePageButNotWithCutText() {
        fun line(text: String, x: Double, width: Double, confidence: Double = 0.5) =
            RecognizedLine(text, NormalizedRect(x, 0.2, width, 0.04), confidence)
        val page = listOf(line("181", 0.1, 0.05), line("Polák", 0.44, 0.1))
        val left = NormalizedRect(0.0, 0.0, 0.55, 1.0)
        val right = NormalizedRect(0.45, 0.0, 0.55, 1.0)
        val merged = OCRTiles.merge(
            page, listOf(left to listOf(line("1S1", 0.1 / 0.55, 0.05 / 0.55, 0.9)), right to listOf(line("olák", 0.02, 0.15, 1.0))),
        )
        merged.map { it.text }.toSet() shouldBe setOf("1S1", "Polák")
    }

    @Test fun calendarWeekKeepsOverlappingTimes() {
        fun line(text: String, x: Double, y: Double, cell: NormalizedRect? = null) =
            RecognizedLine(text, NormalizedRect(x - 0.05, y - 0.01, 0.1, 0.02), cell = cell)
        // 8:00 at y 0.2, one hour is 0.1 high; Tuesday's block has no printed time.
        val monday = NormalizedRect(0.2, 0.2, 0.2, 0.15)
        val lines = List(6) { line("${8 + it}:00", 0.05, 0.2 + 0.1 * it) } + listOf(
            line("Monday", 0.3, 0.1), line("Tuesday", 0.6, 0.1), line("Algebra", 0.3, 0.22, monday), line("8:00 - 9:30", 0.3, 0.25, monday),
            line("Physics", 0.6, 0.32, NormalizedRect(0.5, 0.3, 0.2, 0.2)),
        )
        val candidate = TimetableImportParser.parse(RecognizedTable(lines = lines))
        expect(candidate.isTimed)
        candidate.lessons.map { "${it.day.rawValue} ${it.times!!.start.isoString}-${it.times.end.isoString} ${it.subject}" } shouldBe
            listOf("1 08:00-09:30 Algebra", "2 09:00-11:00 Physics")
        val payload = ImportPayloadBuilder.payload(candidate, name = "Week", bellScheduleName = "Bells")
        payload.bellSchedules shouldBe emptyList()
        payload.lessons.map { it.slot } shouldBe candidate.lessons.map { ShareLessonSlot.Time(it.times!!.start, it.times.end) }
    }

    private fun calendar(days: List<String>, block: (Int) -> List<String>): RecognizedTable {
        val step = 0.9 / days.size
        return RecognizedTable(lines = days.flatMapIndexed { index, day ->
            val x = 0.1 + step * index
            val cell = NormalizedRect(x, 0.2, step * 0.9, 0.2)
            listOf(RecognizedLine(day, NormalizedRect(x, 0.05, step * 0.6, 0.02))) + block(index).mapIndexed { row, text ->
                RecognizedLine(text, NormalizedRect(x + 0.005, 0.21 + 0.03 * row, step * 0.7, 0.02), cell = cell)
            }
        })
    }

    @Test fun calendarMayStartOnSunday() {
        val candidate = TimetableImportParser.parse(
            calendar(listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")) { listOf("Topic$it", "${8 + it % 3}:15 - ${9 + it % 3}:30") },
        )
        candidate.days shouldBe listOf(Weekday.sunday) + Weekday.entries.take(6)
        expect(candidate.isTimed && candidate.weekCycleLength == null && candidate.notices.isEmpty())
        val topic = candidate.lessons.first { it.subject == "Topic2" }
        topic.day shouldBe Weekday.tuesday
        topic.times!!.start shouldBe Fixture.time("10:15")
    }

    @Test fun roomBeforeATeacherCodeIsNotATime() {
        val blocks = listOf(listOf("Fyzika", "8:00 - 9:30", "B302", "Pm"), listOf("Dejepis", "8:00 - 9:30", "302 Am"))
        val candidate = TimetableImportParser.parse(calendar(listOf("Mon", "Tue")) { blocks[it] })
        candidate.lessons.first().room shouldBe "B302"
        candidate.lessons.first().teacher shouldBe "Pm"
        candidate.lessons.last().notes shouldBe "302 Am" // unclear, but kept
        ImportBellInference.times("B302 Pm") shouldBe emptyList()
        ImportBellInference.times("302 AM") shouldBe emptyList()
        ImportBellInference.times("1 PM") shouldBe listOf(Fixture.time("13:00"))
    }

    @Test fun hostileLinesNeitherTrapNorHang() {
        val odd = listOf(
            NormalizedRect(1e300, 1e300, 1e300, 1e300), NormalizedRect(Double.NaN, 0.0, Double.POSITIVE_INFINITY, 0.0),
            NormalizedRect(0.5, 0.5, 0.0, 0.0),
        )
        val lines = calendar(listOf("Mon", "Tue")) { listOf("A", "B") }.lines +
            List(4) { RecognizedLine("${8 + it}:00", NormalizedRect(0.0, 0.2 + 1e-9 * it, 0.01, 0.01)) }
        assertTimeout(Duration.ofMinutes(1)) {
            for (box in odd) {
                val broken = lines.mapIndexed { index, line -> if (index % 2 == 0) line.copy(cell = box, flat = box) else line }
                TimetableImportParser.parse(RecognizedTable(lines = broken + RecognizedLine("X", box, cell = box), blankCells = odd))
            }
            TimetableImportParser.parse(RecognizedTable(lines = List(4000) {
                RecognizedLine(listOf("Mon", "Tue", "Wed")[it % 3], NormalizedRect((it % 60) / 60.0, (it / 60) / 70.0, 0.01, 0.01))
            }))
        }
    }
}
