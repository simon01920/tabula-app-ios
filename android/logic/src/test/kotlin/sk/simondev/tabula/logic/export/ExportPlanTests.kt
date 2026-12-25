package sk.simondev.tabula.logic.export

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.export.ExportRow
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.Term
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.logic.renderer
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.components.GridMode
import sk.simondev.tabula.logic.components.TimeBlockFit
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.newID
import java.util.UUID

/** Range resolution, pages, file names and the catalog-backed export labels. */
class ExportPlanTests {
    private val context = CalendarContext(zone("Europe/Bratislava"), Weekday.monday)
    private val renderer = renderer(java.util.Locale.US)
    private val today = date("2026-10-14") // a Wednesday
    private val winter = term("Winter", "2026-09-01", "2027-01-31")
    private val old = term("Old", "2026-02-01", "2026-06-30")

    private fun dates(start: String, end: String) = LocalDateRange(date(start), date(end))
    private fun term(name: String, start: String, end: String) = Term(newID(), EditorEntities.placeholderMeta, newID(), name, dates(start, end))
    private fun range(
        choice: ExportRangeChoice, custom: LocalDateRange = LocalDateRange(today, today), context: CalendarContext = this.context,
        terms: List<Term> = emptyList(),
    ) = ExportPlan.range(choice, custom, today, context, terms)

    @Test fun thisWeekIsMondayToSunday() {
        range(ExportRangeChoice.thisWeek) shouldBe dates("2026-10-12", "2026-10-18")
    }

    @Test fun thisWeekHonoursFirstWeekday() {
        range(ExportRangeChoice.thisWeek, context = CalendarContext(context.timeZone, Weekday.sunday)) shouldBe dates("2026-10-11", "2026-10-17")
    }

    @Test fun termContainingTodayWins() {
        range(ExportRangeChoice.term, terms = listOf(old, winter)) shouldBe winter.range
        ExportPlan.currentTerm(listOf(old, winter), today)?.name shouldBe "Winter"
    }

    @Test fun noTermMeansNextFourWeeks() {
        val range = range(ExportRangeChoice.term, terms = listOf(old))
        range.start shouldBe today
        range.dayCount shouldBe 28
        ExportPlan.currentTerm(emptyList(), today) shouldBe null
    }

    @Test fun customIsCappedAndNeverEmptyAtTheEnd() {
        range(ExportRangeChoice.custom, dates("2026-10-20", "2026-10-10")) shouldBe dates("2026-10-20", "2026-10-20")
        range(ExportRangeChoice.custom, dates("2026-01-01", "2030-01-01")).dayCount shouldBe 366
    }

    @Test fun longTermIsCappedLikeCustom() {
        val range = range(ExportRangeChoice.term, terms = listOf(term("Forever", "2020-01-01", "2040-01-01")))
        range.start shouldBe date("2020-01-01")
        range.dayCount shouldBe ExportPlan.maximumDays
    }

    @Test fun pagesPerWeekAndPerEnabledDay() {
        val week = dates("2026-10-14", "2026-10-27") // Wed to Tue: 3 weeks touched
        ExportPlan.pages(ExportView.grid, week, context, Weekday.workweek) shouldBe listOf("2026-10-12", "2026-10-19", "2026-10-26").map(::date)
        val days = ExportPlan.pages(ExportView.day, week, context, Weekday.workweek)
        expect(days.size == 10 && days.all { it.weekday in Weekday.workweek })
        ExportPlan.pages(ExportView.week, dates("2026-10-14", "2026-10-01"), context, emptySet()) shouldBe emptyList()
    }

    /** The date picker value (start of day in the timetable's zone) maps back to the same calendar day. */
    @Test fun pickedDateRoundTripsInAnyZone() {
        for (id in listOf("Pacific/Kiritimati", "America/Los_Angeles", "Europe/Bratislava", "Pacific/Pago_Pago")) {
            val context = CalendarContext(zone(id), Weekday.monday)
            expect(context.localDate(context.startOfDay(today)) == today, id)
        }
    }

    @Test fun fileNamesAreSanitised() {
        val fallback = renderer.string("export.file.fallback")
        fun name(timetable: String, suffix: String = "") = ExportPlan.fileName(timetable, suffix, "pdf", fallback)
        name("Timetable 2.B", "week 42") shouldBe "Timetable 2.B – week 42.pdf"
        name("../../a/b:c*?\"<>|\n") shouldBe "a b c.pdf"
        name("a\u0000\u202Eb\\c") shouldBe "a b c.pdf"
        name("   ") shouldBe "Timetable.pdf"
        name(".hidden") shouldBe "hidden.pdf"
        name("x".repeat(300)).length shouldBe 84
        name("😀".repeat(100)).characterCount shouldBe 84
    }

    @Test fun fileSuffixesComeFromTheCatalog() {
        val week = range(ExportRangeChoice.thisWeek)
        fun suffix(choice: ExportRangeChoice, termName: String? = null) = ExportPlan.fileSuffix(choice, week, termName, renderer)
        suffix(ExportRangeChoice.thisWeek) shouldBe "week 42"
        suffix(ExportRangeChoice.term, "Winter") shouldBe "Winter"
        suffix(ExportRangeChoice.term) shouldBe "next 4 weeks"
        suffix(ExportRangeChoice.custom) shouldBe "2026-10-12 to 2026-10-18"
    }

    @Test fun labelsComeFromTheCatalog() {
        val labels = ExportPlan.labels(renderer)
        listOf(labels.date, labels.start, labels.end, labels.subject, labels.room, labels.teacher, labels.change) shouldBe
            listOf("Date", "Start", "End", "Subject", "Room", "Teacher", "Change")
        fun change(status: ResolvedLesson.Status, vararg reasons: ModificationReason) = labels.changeText(ExportRow(
            OccurrenceID("x"), UUID.randomUUID(), today, time("08:00"), time("08:45"), "Math", status = status, reasons = reasons.toList(),
        ))
        change(ResolvedLesson.Status.scheduled) shouldBe ""
        change(ResolvedLesson.Status.cancelled) shouldBe "Canceled"
        change(ResolvedLesson.Status.added) shouldBe "Extra lesson"
        change(ResolvedLesson.Status.modified, ModificationReason.roomChanged) shouldBe "Room changed"
        change(ResolvedLesson.Status.modified) shouldBe "Changed"
        change(ResolvedLesson.Status.modified, ModificationReason.timeChanged, ModificationReason.roomChanged) shouldBe "Time changed and Room changed"
    }

    @Test fun everyExportKeyIsInTheCatalog() {
        EnglishCatalog.missing(
            ExportKind.entries.map { it.nameKey } + ExportView.entries.map { it.nameKey } + ExportRangeChoice.entries.map { it.nameKey } +
                "file.fallback menu title action range.span file.week pro.footer image.footer range.term.footer failed.title".split(" ").map { "export.$it" },
        ) shouldBe emptyList()
    }
}

/** PNG pixel budget, hour height of an exported time-block page and the width fallback of the week time-block view. */
class ExportFitTests {
    // A4 landscape page in points (grid and week export).
    private val width = 842.0
    private val height = 595.0

    @Test fun oneOrTwoPagesKeepScaleThree() {
        ExportPageFit.imageScale(width, height) shouldBe 3.0
        ExportPageFit.imageScale(width, height * 2) shouldBe 3.0
    }

    @Test fun manyPagesStayWithinThePixelBudget() {
        for (count in 1..ExportPlan.maximumImagePages) {
            val scale = ExportPageFit.imageScale(width, height * count)
            expect(width * scale * (height * count * scale) <= ExportPageFit.imagePixelBudget, "$count pages")
            expect(scale in 1.99..3.0, "$count pages: scale $scale")
        }
        // 3 pages: √(12 MP / 1.50 MP) = 2.83 → 2.82; 6 pages → 1.99. Portrait day pages stack to the same area.
        ExportPageFit.imageScale(width, height * 3) shouldBe 2.82
        ExportPageFit.imageScale(width, height * 6) shouldBe 1.99
        ExportPageFit.imageScale(height, width * 6) shouldBe 1.99
    }

    @Test fun sideLimitWinsAndEmptySizeKeepsPreferred() {
        ExportPageFit.imageScale(100.0, 20_000.0) shouldBe 0.81 // 16 384 / 20 000
        ExportPageFit.imageScale(0.0, 595.0) shouldBe 3.0
        ExportPageFit.imageScale(width, height, preferred = 2.0) shouldBe 2.0
    }

    private fun hour(available: Double, hours: Int, preferred: Double = 72.0) = ExportPageFit.hourHeight(available, hours * 60, preferred)

    @Test fun aDayThatFitsKeepsTheScreenHourHeight() {
        hour(460.0, 6) shouldBe 72.0
    }

    @Test fun aLongerDayShrinksToThePage() {
        // An 8-hour day at 72 pt (576 pt) on the ≈ 460 pt left of a landscape page.
        hour(460.0, 8) shouldBe 57.5
        hour(460.0, 16) shouldBe 28.75
        // Day page (portrait, detailed 93.6 pt hour): 10 hours on ≈ 740 pt.
        hour(740.0, 10, 93.6) shouldBe 74.0
    }

    @Test fun aVeryLongDayStopsAtTheMinimum() {
        hour(460.0, 24) shouldBe ExportPageFit.minimumHourHeight
        hour(-10.0, 1) shouldBe 20.0
        hour(460.0, 0) shouldBe 72.0
        hour(460.0, 24, preferred = 15.0) shouldBe 15.0
    }

    private fun fit(columns: Int, lanes: Int, available: Double = 359.0, gutter: Double = 46.0) = TimeBlockFit.choose(columns, lanes, available, gutter)

    @Test fun sevenDaysOnA375PointPhone() {
        // 375 pt − 2 × 8 pt padding = 359 pt; gutter 46 pt → 44.7 pt per day.
        fit(7, 1) shouldBe TimeBlockFit.blocks
        fit(7, 2) shouldBe TimeBlockFit.fallback
        // A larger (non-accessibility) text size widens the gutter: 62 pt → 42.4 pt per day.
        fit(7, 1, gutter = 62.0) shouldBe TimeBlockFit.fallback
    }

    @Test fun fiveDaysAndTheLargestPhone() {
        fit(5, 2) shouldBe TimeBlockFit.blocks
        fit(5, 3) shouldBe TimeBlockFit.fallback
        // 440 pt Pro Max: 54 pt per day, 27 pt lanes for two overlapping lessons.
        fit(7, 2, available = 424.0) shouldBe TimeBlockFit.blocks
    }

    @Test fun degenerateInputs() {
        fit(0, 1, available = 10.0) shouldBe TimeBlockFit.blocks
        fit(5, 0) shouldBe TimeBlockFit.blocks
        TimeBlockFit.minimumColumnWidth shouldBe GridMode.minimumColumnWidth
    }
}
