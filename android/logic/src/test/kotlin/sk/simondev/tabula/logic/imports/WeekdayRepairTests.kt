package sk.simondev.tabula.logic.imports

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.shouldBe

/** Weekday names read almost right, on drawn-up tables: one column (or row) per name with two lessons, times in front. */
class WeekdayRepairTests {
    private val times = listOf("8:00-8:45", "9:00-9:45")
    private val lessons = listOf(listOf("Alpha", "Beta"), listOf("Gamma", "Delta"), listOf("Epsilon", "Zeta"), listOf("Kappa", "Lambda"), listOf("Sigma", "Omega"))

    private fun line(text: String, column: Double, row: Double, across: Boolean): RecognizedLine {
        val (x, y) = if (across) column to row else row to column
        return RecognizedLine(text, NormalizedRect(.05 + .15 * x, .1 + .1 * y, .08, .02), cell = NormalizedRect(.02 + .15 * x, .06 + .1 * y, .15, .1))
    }
    private fun table(vararg names: String?, across: Boolean = true) = RecognizedTable(lines = buildList {
        times.forEachIndexed { row, text -> add(line(text, 0.0, row + 1.0, across)) }
        names.forEachIndexed { column, name ->
            if (name != null) add(line(name, column + 1.0, 0.0, across))
            lessons[column].forEachIndexed { row, text -> add(line(text, column + 1.0, row + 1.0, across)) }
        }
    })
    private fun RecognizedTable.names() = lines.map { it.text }.filter { ImportVocabulary.days(it).isNotEmpty() }
    private fun parse(table: RecognizedTable) = TimetableImportParser.parse(table)

    @Test fun aMisreadWeekdayIsReadAndItsLessonsNeedChecking() {
        for (across in listOf(true, false)) for ((names, fixed) in listOf(
            listOf("Nonday", "Tuesday", "Wednesday", "Thursday", "Friday") to "Monday", listOf("Mon", "Tue", "Wcd", "Thu", "Fri") to "Wednesday",
            listOf("Lundi", "Mardi", "Mercredi", "Jeudi", "Vendrcdl") to "vendredi", listOf("Po", "Ut", "St", "5t", "Pi") to "štvrtok",
            listOf("月曜日", "火曜日", "水曜目", "木曜日", "金曜日") to "水曜日", listOf("星期一", "星期二", "星期三", "星期西", "星期五") to "星期四",
        )) {
            val repaired = table(*names.toTypedArray(), across = across).repairingWeekday()
            expect(fixed in repaired.names(), "$names: ${repaired.names()}")
            val candidate = parse(repaired)
            expect(candidate.lessons.size == 10, "$across ${candidate.lessons.map { it.subject }} ${candidate.isTimed}")
            val day = ImportVocabulary.days(fixed).single()
            candidate.lessons.filter { it.needsReview }.map { it.day }.toSet() shouldBe setOf(day)
            candidate.lessons.filter { it.day == day }.map { it.subject } shouldBe lessons[day.rawValue - 1]
            expect(!repaired.hasLessonsWithoutDay(candidate))
        }
    }

    @Test fun twoMisreadWeekdaysAreBothRead() {
        table("Monday", "Tucsday", "Wednesday", "Thursbay", "Friday").repairingWeekday().names() shouldBe listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday")
    }

    @Test fun datesStayAndASundayMayComeFirst() {
        table("Montag 7.9.", "Dicnstag 8.9.", "Mittwoch 9.9.", "Donnerstag 10.9.").repairingWeekday().names()[1] shouldBe "Dienstag 8.9."
        val week = table("Snnday", "Monday", "Tuesday", "Wednesday", "Thursday").repairingWeekday()
        parse(week).days shouldBe listOf(Weekday.sunday) + Weekday.entries.take(4)
    }

    @Test fun nothingIsRepairedWithoutCertainty() {
        fun same(table: RecognizedTable) = table.repairingWeekday() shouldBe table
        same(table("Monday", "Tuesday", "Wednesday", "Thursday", "Friday"))
        same(table("Nonday", "Tuesday", "Wednesday", "Notes", "Rooms")) // two names are too few
        same(table("Notes", "Tuesday", "Wednesday", "Thursday", "Friday")) // no weekday at all
        same(table("Wontag", "Tuesday", "Wednesday", "Thursday", "Friday")) // another language
        same(table("Monday", "Tuesday", "Wednesday", "Thursbay", "Friday").let { it.copy(lines = it.lines + line("Thursdoy", 4.1, .1, true)) }) // which one?
        same(table("Nr", "Tuesday", "Wednesday", "Thursday", "Friday")) // short beside full names
        same(table("Tuesday", "Nonday", "Wednesday", "Thursday", "Friday")) // in the wrong place
    }

    @Test fun lessonsWithoutADayAreNoticed() {
        fun lost(table: RecognizedTable) = table.hasLessonsWithoutDay(parse(table))
        for (across in listOf(true, false)) {
            expect(lost(table("???", "Tuesday", "Wednesday", "Thursday", "Friday", across = across)))
            expect(lost(table(null, "Tuesday", "Wednesday", "Thursday", "Friday", across = across)))
            expect(lost(table("Monday", "Tuesday", null, "Thursday", "Friday", across = across)))
            expect(lost(table("Monday", "Tuesday", "Wednesday", "Thursday", null, across = across)))
            expect(!lost(table("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", across = across)))
            expect(!lost(table("Monday", "Tuesday", "Thursday", "Friday", across = across))) // nothing on Wednesday
            val titled = table("Monday", "Tuesday", "Wednesday", across = across).let { it.copy(lines = it.lines + line("Class 4", 1.0, -.9, true) + line("School", 2.0, -.9, true)) }
            expect(!lost(titled))
        }
    }

    @Test fun twoWeeksBesideEachOtherAreNoLostDay() {
        val both = table("Monday", "Tuesday", "Wednesday", "Thursday", "Friday").let { week ->
            RecognizedTable(lines = week.lines.map { it.copy(box = it.box.copy(x = it.box.x / 2, width = .04)) } +
                week.lines.drop(2).map { it.copy(box = it.box.copy(x = .375 + it.box.x / 2, width = .04)) })
        }
        expect(!both.hasLessonsWithoutDay(parse(both)))
    }
}
