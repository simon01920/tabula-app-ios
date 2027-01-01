package sk.simondev.tabula.logic.grades

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.CreditSummary
import sk.simondev.tabula.core.schedule.GradeAverage
import sk.simondev.tabula.core.schedule.GradePeriod
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter.DateStyle

// What the grade screens show: the averages page and one subject's grades. Averages are core's (`GradeAverage`). No scale has a "best"
// direction, so nothing here judges a grade.

/** "6 credits" (plural on whole numbers), "7.5 credits". */
private fun LocalizedTextRenderer.credits(hundredths: Int): String =
    if (hundredths % 100 == 0) format("grades.credits", hundredths / 100) else format("grades.credits.decimal", formatter.hundredths(hundredths))

/** The "Grades" page of one timetable. */
data class GradesModel(
    /** The periods the picker offers. */
    val periods: List<GradePeriod>,
    /** The period shown. */
    val period: GradePeriod,
    /** The overall average; null without grades in the period. */
    val overallText: String?,
    /** Subjects with grades in the period, in display order. */
    val rows: List<SubjectRow>,
    /** True when the timetable has grades in any period (an empty list then says "none in this period"). */
    val hasAnyGrade: Boolean,
    /** Null when no subject of the timetable has credits (STUDENT_TOOLS §7). */
    val credits: Credits?,
    /** The credit-weighted average of the period; null without credits or grades. */
    val creditAverageText: String?,
    /** True when the credit-weighted average leaves subjects with grades out (none or 0 credits). */
    val creditAverageLeavesOut: Boolean,
) {
    /** The page shows its list (else the empty state). */
    val showsList: Boolean get() = hasAnyGrade || credits != null

    /** The credits card: "24 of 30" with the earned share 0…1. */
    data class Credits(val valueText: String, val fraction: Double)

    data class SubjectRow(
        val subject: SubjectSummary,
        /** "1.50". */
        val averageText: String,
        /** "3 grades". */
        val countText: String,
        /** "6 credits"; null without credits. */
        val creditsText: String?,
        val creditsEarned: Boolean,
        /** "Maths, average 1.50, 3 grades". */
        val accessibilityLabel: String,
    )

    companion object {
        /** [period]: the user's choice; null, or one that is no longer offered, = the initial one. */
        fun make(
            database: TabulaDatabase, timetableID: EntityID<Timetable>, today: LocalDate, renderer: LocalizedTextRenderer, period: GradePeriod? = null,
        ): GradesModel {
            val formatter = renderer.formatter
            val periods = GradePeriod.available(today, database.terms.filter { it.timetableID == timetableID })
            val shown = period?.takeIf { it in periods } ?: periods[0]
            val grades = GradeAverage.grades(timetableID, database, shown, today)
            val summary = GradeAverage.summary(grades)
            val results = summary.subjects.associateBy { it.subjectID }
            val subjects = SubjectOrder.sorted(
                database.subjects.filter { !it.isDeleted && it.id in results }, timetableOrder = listOf(timetableID), locale = formatter.locale,
            )
            val rows = subjects.map { subject ->
                val result = results.getValue(subject.id)
                val average = formatter.gradeAverage(result.averageHundredths)
                val count = renderer.format("grades.count", result.count)
                val credits = subject.credits?.let { renderer.credits(it.hundredths) }
                val isEarned = subject.credits?.earned == true
                val spoken = listOfNotNull(
                    subject.name, renderer.format("a11y.grades.average", average), count, credits, if (isEarned) renderer.string("grades.credits.earnedMark") else null,
                )
                SubjectRow(SubjectSummary(subject), average, count, credits, isEarned, renderer.joined(spoken))
            }
            val hasAny = GradeAverage.grades(timetableID, database, GradePeriod.all, today).isNotEmpty()
            val card = CreditSummary.totals(timetableID, database)?.let {
                Credits(
                    renderer.format("grades.credits.ofTotal", formatter.hundredths(it.earnedHundredths), formatter.hundredths(it.totalHundredths)),
                    if (it.totalHundredths == 0) 0.0 else it.earnedHundredths.toDouble() / it.totalHundredths,
                )
            }
            val weighted = if (card == null) null else CreditSummary.weightedAverage(grades, database.subjects.filter { !it.isDeleted })
            return GradesModel(
                periods, shown, summary.overallHundredths?.let(formatter::gradeAverage), rows, hasAny, card,
                weighted?.averageHundredths?.let(formatter::gradeAverage), weighted?.averageHundredths != null && weighted.leftOut > 0,
            )
        }

        /** Catalog key of a period's name. */
        fun periodKey(period: GradePeriod): String = "grades.period.$period"

        /** Keys these models look up at runtime. */
        val catalogKeys = GradePeriod.entries.map(::periodKey) + GradeDraft.Issue.entries.map { it.l10nKey } +
            listOf("grades.count", "grades.weight", "grades.untitled", "a11y.grades.average", "a11y.separator", "grades.credits", "grades.credits.decimal",
                "grades.credits.ofTotal", "grades.credits.earnedMark")
    }
}

/** One subject's page: its grades by date. */
data class SubjectGradesModel(
    /** Null without grades in the period. */
    val averageText: String?,
    /** The subject's credits ("6 credits"); null without. */
    val creditsText: String?,
    val creditsEarned: Boolean,
    /** Newest first. */
    val rows: List<Row>,
) {
    data class Row(
        val id: EntityID<Grade>,
        /** The grade's name, else its exam's title, else "Grade". */
        val title: String,
        /** "1.5". */
        val valueText: String,
        /** "Weight 2"; null for the normal weight 1. */
        val weightText: String?,
        /** "Tue, Oct 6". */
        val dateText: String,
        /** "Essay, 1.5, Weight 2, Tue, Oct 6". */
        val accessibilityLabel: String,
    )

    companion object {
        /** [period]: as shown on the averages page (`GradesModel.period`). */
        fun make(database: TabulaDatabase, subject: Subject, period: GradePeriod, today: LocalDate, renderer: LocalizedTextRenderer): SubjectGradesModel {
            val formatter = renderer.formatter
            val grades = GradeAverage.grades(subject.timetableID, database, period, today).filter { it.subjectID == subject.id }
            val rows = grades.map { grade ->
                val exam = grade.examID?.let { id -> database.exams.firstOrNull { it.id == id && !it.isDeleted } }
                val title = EditorText.trimmedOrNil(grade.title) ?: exam?.let { EditorText.trimmedOrNil(it.title) } ?: renderer.string("grades.untitled")
                val value = formatter.hundredths(grade.valueHundredths)
                val weight = if (grade.weightHundredths == 100) null else renderer.format("grades.weight", formatter.hundredths(grade.weightHundredths))
                val date = formatter.date(grade.date, DateStyle.weekdayDayMonth)
                Row(grade.id, title, value, weight, date, renderer.joined(listOfNotNull(title, value, weight, date)))
            }
            return SubjectGradesModel(
                GradeAverage.weighted(grades)?.let(formatter::gradeAverage), subject.credits?.let { renderer.credits(it.hundredths) }, subject.credits?.earned == true, rows,
            )
        }
    }
}
