package sk.simondev.tabula.timetable.export

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.withContext
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.schedule.TimeBlockLayout
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.AppServices
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.TimetableSelection
import sk.simondev.tabula.logic.components.WeekStripModel
import sk.simondev.tabula.logic.export.ExportPageFit
import sk.simondev.tabula.logic.export.ExportPlan
import sk.simondev.tabula.logic.export.ExportView
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle
import sk.simondev.tabula.timetable.*
import java.io.File
import kotlin.math.roundToInt

/** True while a timetable view is drawn on an export page. */
val LocalIsExportRendering = compositionLocalOf { false }
/** On an export page: the height [ExportAwareScroll] has for its content (null on screen). */
val LocalExportAvailableHeight = compositionLocalOf<Dp?> { null }

/** A vertical scroll view whose content ends above the tab bar; on an export page plain content that may read the height left. */
@Composable
fun ExportAwareScroll(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    if (LocalIsExportRendering.current) BoxWithConstraints(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalExportAvailableHeight provides maxHeight) { Column(content = content) }
    } else rememberScrollState().let { scroll ->
        ScrollsToTop { scroll.animateScrollTo(0) }
        Column(modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = LocalSafeArea.current.bottom), content = content)
    }
}

/**
 * Image and PDF export: the timetable's own views drawn in a print layout, light, at the normal text size, without today / now markers and with
 * nothing to tap. One page per week (grid, week) or per enabled day (day). A page is laid out in a view that is never shown and drawn into the PDF
 * (texts stay texts) or into the bitmap. Main thread, except where a file is encoded.
 */
class ExportPrintJob(
    private val activity: Activity, private val services: AppServices, private val timetable: Timetable, private val resolver: ScheduleResolver,
    private val view: ExportView,
    /** First day of every page. */
    private val pages: List<LocalDate>,
) {
    /** A4 in points. */
    private val width = if (view == ExportView.day) 595 else 842
    private val height = if (view == ExportView.day) 842 else 595

    /** One PDF, one page per entry of [pages]; stops at the next page when cancelled. */
    suspend fun writePDF(file: File) {
        val document = PdfDocument()
        try {
            for ((index, date) in pages.withIndex()) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(width, height, index + 1).create())
                try {
                    // Laid out three times as fine as a point, so positions are not rounded to whole points.
                    page.canvas.scale(1 / pdfDensity, 1 / pdfDensity)
                    draw(date, pdfDensity, page.canvas, isPDF = true)
                } finally {
                    document.finishPage(page)
                }
            }
            withContext(Dispatchers.IO) { file.outputStream().use(document::writeTo) }
        } finally {
            document.close()
        }
    }

    /** The first [ExportPlan.maximumImagePages] pages stacked in one picture, at the scale the pixel budget allows; null without pages. */
    suspend fun bitmap(): Bitmap? {
        val shown = pages.take(ExportPlan.maximumImagePages)
        if (shown.isEmpty()) return null
        val scale = ExportPageFit.imageScale(width.toDouble(), height.toDouble() * shown.size).toFloat()
        val pageHeight = (height * scale).roundToInt()
        val bitmap = createBitmap((width * scale).roundToInt(), pageHeight * shown.size)
        val canvas = Canvas(bitmap)
        for ((index, date) in shown.withIndex()) canvas.withTranslation(0f, (index * pageHeight).toFloat()) { draw(date, scale, this) }
        return bitmap
    }

    suspend fun writePNG(file: File) {
        val bitmap = checkNotNull(bitmap()) { "nothing to export" }
        withContext(Dispatchers.IO) { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
    }

    private suspend fun draw(date: LocalDate, density: Float, canvas: Canvas, isPDF: Boolean = false) {
        val host = activity.findViewById<ViewGroup>(android.R.id.content)
        val page = ComposeView(activity)
        page.visibility = View.INVISIBLE
        page.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { fontScale = 1f }
            CompositionLocalProvider(LocalConfiguration provides configuration, LocalDensity provides Density(density, 1f)) {
                TabulaTheme(isDark = false, (activity.application as TabulaApplication).forcedLanguage) {
                    CompositionLocalProvider(LocalServices provides services, LocalIsExportRendering provides true, LocalPlainGlyphs provides isPDF, LocalSafeArea provides SafeArea()) {
                        ExportPage(timetable, resolver, view, date)
                    }
                }
            }
        }
        host.addView(page, ViewGroup.LayoutParams((width * density).roundToInt(), (height * density).roundToInt()))
        try {
            repeat(2) { awaitFrame() } // composed and laid out
            page.draw(canvas)
        } finally {
            host.removeView(page)
        }
    }

    private companion object { const val pdfDensity = 3f }
}

/** One printed page: title line, then the unchanged timetable view. */
@Composable
private fun ExportPage(timetable: Timetable, resolver: ScheduleResolver, view: ExportView, date: LocalDate) = Column(Modifier.fillMaxSize().background(Color.White)) {
    val model = appModel
    val weekStart = resolver.context.startOfWeek(date)
    val strip = remember { WeekStripModel.make(TimetableSelection(weekStart, date), LocalDate.earliest, resolver) }
    fun reasons(dates: List<LocalDate>) = dates.flatMap { resolver.resolution(it).changes }.associate { it.occurrenceID to it.reasons }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 8.dp), Arrangement.spacedBy(2.dp)) {
        val formatter = model.formatter
        Text(timetable.name, font = Font.title3.bold())
        val span = if (view == ExportView.day) formatter.date(date, DateStyle.full) else {
            val days = TimetableSelection.shownDays(weekStart, resolver)
            model.renderer.format(
                "export.range.span", formatter.date(days.firstOrNull() ?: weekStart, DateStyle.dayMonth),
                formatter.date(days.lastOrNull() ?: weekStart.adding(days = 6), DateStyle.dayMonth),
            )
        }
        Text(span, font = Font.subheadline, color = Color.secondary)
    }
    Box(Modifier.weight(1f)) {
        when (view) {
            ExportView.grid -> {
                val layout = remember { GridLayout.week(containing = weekStart, resolver) }
                TimetableGridView(GridContent(layout, strip, timetable, reasons(layout.columns.map { it.date }), LocalDate.earliest, -1, {}, {}))
            }
            ExportView.week -> {
                val layout = remember { TimeBlockLayout.week(containing = weekStart, resolver) }
                TimeBlockWeekView(BlockContent(layout, timetable, reasons(strip.days.map { it.date }), LocalDate.earliest, -1) {}, strip) {} // a page is never too narrow
            }
            ExportView.day -> {
                val layout = remember { TimeBlockLayout.make(listOf(resolver.resolution(date).schedule)) }
                TimeBlockDayView(BlockContent(layout, timetable, reasons(listOf(date)), LocalDate.earliest, -1) {})
            }
        }
    }
}
