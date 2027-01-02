package sk.simondev.tabula.debug

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.GridLayoutStyle
import sk.simondev.tabula.core.schoolsync.CalendarLinkProblem
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.design.ButtonRow
import sk.simondev.tabula.design.Section
import sk.simondev.tabula.imports.*
import sk.simondev.tabula.logic.imports.ImportReview
import sk.simondev.tabula.logic.imports.hasLessonsWithoutDay
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.imports.PhotoImportModel.Stage
import kotlin.math.roundToInt

/** The iOS debug fixtures of the photo import: the Slovak aSc timetable with recognition noise, and a picture drawn from the same cell boxes. */
object ImportFixtures {
    private const val width = 2400
    private const val height = 1150
    /** Subjects the user already has: "MPV" and "SAL" are their initials, so the review asks (abbreviation questions). */
    private val knownSubjects = listOf("Metodika primárneho vzdelávania", "Seminár anglickej literatúry")

    fun table(context: Context): RecognizedTable =
        TabulaJSON.decode(RecognizedTable, context.assets.open("import-fixture.json").readBytes()).copy(pageWidth = width.toDouble(), pageHeight = height.toDouble())

    fun review(context: Context) =
        ImportReview(TimetableImportParser.parse(table(context), ImportParserOptions(knownSubjects = knownSubjects)), "Rozvrh 2024/25")

    /** Black on white, like a printed aSc export: grid lines, the first line at the top left, the second (room / time) at the bottom right. */
    fun image(context: Context): Bitmap = createBitmap(width, height).also { bitmap ->
        val canvas = Canvas(bitmap).apply { drawColor(Color.WHITE) }
        val line = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f }
        val bold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; typeface = Typeface.DEFAULT_BOLD }
        val plain = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 26f }
        for (cell in table(context).cells) {
            val box = cell.box ?: continue
            val rect = RectF((box.x * width).toFloat(), (box.y * height).toFloat(), (box.maxX * width).toFloat(), (box.maxY * height).toFloat())
            canvas.drawRect(rect, line)
            val lines = cell.text.split("\n")
            val layout = StaticLayout.Builder.obtain(lines[0], 0, lines[0].length, bold, (rect.width() - 20).roundToInt()).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
            canvas.withTranslation(rect.left + 10, rect.top + 8) { layout.draw(this) }
            if (lines.size > 1) canvas.drawText(lines[1], rect.right - 10 - plain.measureText(lines[1]), rect.bottom - 14, plain)
        }
    }

    fun model(context: Context, stage: Stage, step: ImportStep = ImportStep.reading, startsAtGrid: Boolean = false) =
        PhotoImportModel(stage, step, image(context), table(context), if (stage == Stage.Review) review(context) else null).also { it.startsAtGrid = startsAtGrid }

    /** A calendar week: each lesson prints its own time, and the times overlap between days. [monday]: what was read above the first column. */
    fun week(context: Context, monday: String = "Mon"): PhotoImportModel {
        fun line(text: String, x: Double, y: Double, width: Double, cell: NormalizedRect? = null) = RecognizedLine(text, NormalizedRect(x, y, width, .02), cell = cell)
        val days = listOf(monday, "Tue", "Wed", "Thu", "Fri").mapIndexed { index, day -> line(day, .1 + .18 * index, .05, .08) }
        val lessons = listOf(
            0 to listOf("Linear Algebra", "8:00 - 9:40", "A204"), 0 to listOf("Programming", "10:00 - 11:40", "PC 1"), 1 to listOf("Physics", "9:00 - 10:40", "B12"),
            2 to listOf("Linear Algebra", "8:30 - 10:10", "A204"), 3 to listOf("Physics", "9:00 - 11:30", "Lab 3"), 4 to listOf("English", "10:00 - 11:40", "J21"),
        ).flatMapIndexed { index, (day, texts) ->
            val cell = NormalizedRect(.08 + .18 * day, .1 + .12 * index, .16, .1)
            texts.mapIndexed { row, text -> line(text, cell.x + .01, cell.y + .03 * row, .12, cell) }
        }
        val table = RecognizedTable(lines = days + lessons)
        val candidate = TimetableImportParser.parse(table)
        val review = ImportReview(candidate, "Semester 1", hasLessonsWithoutDay = table.hasLessonsWithoutDay(candidate))
        return PhotoImportModel(Stage.Review, image = image(context), table = table, review = review).also { it.startsAtGrid = monday == "Mon" }
    }
}

private fun route(id: String, view: @Composable (Context) -> Unit) = AppRoute(id, RoutePlacement.Sheet(AppTab.timetable)) { view(LocalContext.current) }
/** A state of Settings › School Connection. */
private fun connection(state: String, view: @Composable (Context) -> Unit) =
    AppRoute("settings.school-connection-$state", RoutePlacement.TabRoot(AppTab.settings)) { view(LocalContext.current) }

val debugRoutes: List<AppRoute> = eduPageRoutes + maisRoutes + aisRoutes + bakalariRoutes + listOf(
    AppRoute("export.preview", RoutePlacement.Sheet(AppTab.timetable)) { ExportPreviewRoute() },
    route("import.processing") { context -> PhotoImportView(initial = { ImportFixtures.model(context, Stage.Processing, ImportStep.finding) }) },
    route("import.review") { context -> PhotoImportView(initial = { ImportFixtures.model(context, Stage.Review, startsAtGrid = true) }) },
    route("import.review-questions") { context -> PhotoImportView(initial = { ImportFixtures.model(context, Stage.Review) }) },
    route("import.review-week") { context -> PhotoImportView(initial = { ImportFixtures.week(context) }) },
    route("import.review-lost-day") { context -> PhotoImportView(initial = { ImportFixtures.week(context, monday = "~") }) },
    route("import.edit") { context ->
        val review = ImportFixtures.review(context)
        ImportLessonEditor(review.lessons.firstOrNull { it.subject == "SAL" && it.span == 2 } ?: review.lessons[0], review.periods, 1) {}
    },
    AppRoute("timetable.grid-long-names", RoutePlacement.TabRoot(AppTab.timetable)) { LongNamesRoute(GridLayoutStyle.daysAsRows) },
    AppRoute("timetable.grid-periods-long-names", RoutePlacement.TabRoot(AppTab.timetable)) { LongNamesRoute(GridLayoutStyle.periodsAsRows) },
    route("import.calendar-preview") { context -> CalendarPreviewRoute(context) },
    route("import.calendar-exams") { context -> CalendarPreviewRoute(context, fixture = "calendar-exams-fixture.ics") },
    route("import.calendar-only-exams") { context -> CalendarPreviewRoute(context, fixture = "calendar-only-exams-fixture.ics") },
    route("calendar-link.keep") { context -> CalendarPreviewRoute(context, fixtureLink) },
    route("calendar-link.connect") { context -> CalendarPreviewRoute(context, fixtureLink, keepsUpToDate = true) },
    connection("connected") { context -> SchoolConnectionRoute(context) },
    connection("link-gone") { context -> SchoolConnectionRoute(context) { it.failed(CalendarLinkProblem.linkGone, it.lastSuccess!!) } },
    connection("paused") { context ->
        SchoolConnectionRoute(context) { start -> (1..3).fold(start) { now, _ -> now.failed(CalendarLinkProblem.download, now.lastSuccess!!) } }
    },
    connection("question") { context -> SchoolConnectionRoute(context, asks = true) },
    route("holidays.lookup") { context -> HolidayLookupRoute(context) },
    // The iOS capture screen's "Use Sample Picture": the real pipeline on the fixture picture.
    route("import.sample") { context ->
        PhotoImportView { start -> Section { ButtonRow("Use Sample Picture (Debug)", { start(PhotoImportModel.Source.Image(ImportFixtures.image(context))) }, icon = "ladybug") } }
    },
)
