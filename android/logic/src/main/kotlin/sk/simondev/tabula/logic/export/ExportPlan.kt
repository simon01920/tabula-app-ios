package sk.simondev.tabula.logic.export

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.ExportLabels
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.model.Term
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.support.prefixCharacters
import sk.simondev.tabula.core.support.trimSpaces
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer

/** What the file is. */
enum class ExportKind(val fileExtension: String) {
    image("png"), pdf("pdf"), csv("csv"), excel("xlsx"), calendar("ics");

    /** The View picker applies to image and PDF only. */
    val showsView: Boolean get() = this == image || this == pdf
    val nameKey: String get() = "export.type.$name"
}

/** Which of the timetable's views an image or PDF shows. */
enum class ExportView(/** Catalog key of the Timetable view picker. */ val nameKey: String) {
    grid("timetable.view.grid"), week("timetable.view.timeBlocks"), day("timetable.view.day")
}

enum class ExportRangeChoice {
    thisWeek, term, custom;

    val nameKey: String get() = "export.range.$name"
}

/** The logic of the Export sheet: range resolution, page list, file names and the column labels. */
object ExportPlan {
    /** A custom range longer than this is cut (bounds file size and PDF pages). */
    const val maximumDays = 366
    /** Without a current term: today plus this many days. */
    const val fallbackDays = 28
    /** An image holds at most this many pages stacked (bitmap size limit); a PDF has no cap. */
    const val maximumImagePages = 6

    /** The dates to export. [terms] are the timetable's live terms; the current term is the one containing [today]. */
    fun range(choice: ExportRangeChoice, custom: LocalDateRange, today: LocalDate, context: CalendarContext, terms: List<Term>): LocalDateRange =
        when (choice) {
            ExportRangeChoice.thisWeek -> context.startOfWeek(today).let { LocalDateRange(it, it.adding(days = 6)) }
            ExportRangeChoice.term -> capped(currentTerm(terms, today)?.range ?: LocalDateRange(today, today.adding(days = fallbackDays - 1)))
            ExportRangeChoice.custom -> capped(LocalDateRange(custom.start, maxOf(custom.start, custom.end)))
        }

    /** [range] cut to [maximumDays] days (a term can be set to any length). */
    private fun capped(range: LocalDateRange) = LocalDateRange(range.start, minOf(range.end, range.start.adding(days = maximumDays - 1)))

    /** The term containing [today] (the earliest-starting one when they overlap). */
    fun currentTerm(terms: List<Term>, today: LocalDate): Term? = terms.filter { today in it.range }.minByOrNull { it.range.start }

    /** The localised tail of the file name: "week 42", the term's name, "next 4 weeks" or "2026-10-12 to 2026-10-18". */
    fun fileSuffix(choice: ExportRangeChoice, range: LocalDateRange, termName: String?, renderer: LocalizedTextRenderer): String = when (choice) {
        ExportRangeChoice.thisWeek -> renderer.format("export.file.week", range.start.adding(days = 3).isoWeek.week)
        ExportRangeChoice.term -> termName ?: renderer.string("export.file.nextWeeks")
        ExportRangeChoice.custom -> renderer.format("export.file.custom", range.start.isoString, range.end.isoString)
    }

    /** The first day of every page: each week of [range] for grid and week, each enabled day for day. */
    fun pages(view: ExportView, range: LocalDateRange, context: CalendarContext, enabledDays: Set<Weekday>): List<LocalDate> = when {
        range.isEmpty -> emptyList()
        view == ExportView.day -> range.days.filter { enabledDays.isEmpty() || it.weekday in enabledDays }.toList()
        else -> generateSequence(context.startOfWeek(range.start)) { it.adding(days = 7) }.takeWhile { it <= range.end }.toList()
    }

    private val forbidden = Regex("""[/\\:*?"<>|\p{Cc}\p{Cf}\u2028\u2029]""")

    /**
     * `Timetable 2.B – week 42.pdf`: only characters that are safe in a file name, no path separators, at most 80 characters of base name.
     * [suffix] is the localised range description; [fallback] (catalog text) names a file whose timetable name is empty after sanitising.
     */
    fun fileName(timetable: String, suffix: String, ext: String, fallback: String): String {
        fun clean(text: String) = forbidden.replace(text, " ").split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        // No hidden or "../" names.
        var base = clean(listOf(timetable, suffix).filter { it.isNotEmpty() }.joinToString(" – ")).trimStart('.', ' ')
        if (base.characterCount > 80) base = base.prefixCharacters(80).trimSpaces()
        return base.ifEmpty { clean(fallback) } + "." + ext
    }

    /**
     * Column titles and the change text from catalog keys. A modified row lists its reasons with the locale's list format (nothing is
     * concatenated); a changed row without reasons says "Changed".
     */
    fun labels(renderer: LocalizedTextRenderer): ExportLabels {
        fun column(name: String) = renderer.string("export.column.$name")
        return ExportLabels(
            column("date"), column("start"), column("end"), column("subject"), column("room"), column("teacher"), column("change"),
        ) { row ->
            when {
                row.status == ResolvedLesson.Status.scheduled -> ""
                row.status == ResolvedLesson.Status.modified && row.reasons.isNotEmpty() ->
                    renderer.formatter.list(row.reasons.map { renderer.string(it.l10nKey) })
                else -> renderer.string("lesson.status.${row.status}")
            }
        }
    }
}
