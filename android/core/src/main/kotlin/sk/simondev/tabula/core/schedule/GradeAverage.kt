package sk.simondev.tabula.core.schedule

import kotlin.math.floor
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*

/** Which grades are averaged. A view choice, never stored. */
enum class GradePeriod {
    /** The timetable's term containing today (the school year when there is none). */
    term,
    /** 1 September – 31 August containing today. */
    schoolYear,
    all;

    /** The inclusive range, null = no limit. */
    fun dateRange(today: LocalDate, terms: List<Term>): LocalDateRange? = when (this) {
        term -> AbsencePeriod.CurrentTerm.dateRange(today, terms)
        schoolYear -> AbsencePeriod.schoolYear(today)
        all -> null
    }

    companion object {
        /** The periods to offer: [term] only while a term of the timetable contains [today]. */
        fun available(today: LocalDate, terms: List<Term>): List<GradePeriod> =
            if (terms.any { !it.isDeleted && today in it.range }) entries else listOf(schoolYear, all)

        /** The period a screen opens with. */
        fun initial(today: LocalDate, terms: List<Term>): GradePeriod = available(today, terms)[0]
    }
}

/** Averages in hundredths, rounded half up. */
object GradeAverage {
    /** One subject's result. */
    data class SubjectResult(val subjectID: EntityID<Subject>, val averageHundredths: Int, val count: Int)

    data class Summary(
        /** The plain mean of the unrounded subject means; null without grades. */
        val overallHundredths: Int?,
        /** Subjects with at least one grade, ascending by ID (the UI sorts by `SubjectOrder`). */
        val subjects: List<SubjectResult>,
    )

    /** The weighted mean of [grades]; null when there is none in range. */
    fun weighted(grades: List<Grade>): Int? = sums(grades)?.rounded

    /** The grades of a timetable's live subjects in [period], newest first (ties: by ID). */
    fun grades(of: EntityID<Timetable>, database: TabulaDatabase, period: GradePeriod, today: LocalDate): List<Grade> {
        val range = period.dateRange(today, database.terms.filter { it.timetableID == of })
        val subjects = database.subjects.filter { !it.isDeleted }.map { it.id }.toSet()
        return database.grades
            .filter { !it.isDeleted && it.timetableID == of && it.subjectID in subjects && it.isInRange && (range == null || it.date in range) }
            .sortedWith(compareByDescending(Grade::date).thenBy { it.id })
    }

    /** Averages of [of] (from [grades]) per subject and overall. */
    fun summary(of: List<Grade>): Summary {
        val results = ArrayList<SubjectResult>()
        var means = 0.0
        for ((subjectID, own) in of.groupBy { it.subjectID }.toList().sortedBy { it.first }) {
            val sums = sums(own) ?: continue
            results += SubjectResult(subjectID, sums.rounded, own.size)
            means += sums.points.toDouble() / sums.weight.toDouble()
        }
        // The epsilon keeps an exact half (1/3 + 1/6 …) from falling below .5 in binary; the same IEEE steps run on iOS.
        val overall = if (results.isEmpty()) null else floor(means / results.size + 0.5 + 1e-9).toInt()
        return Summary(overall, results)
    }

    /**
     * Live grades whose timetable or subject is tombstoned (added on one device while another deleted it). `DatabaseMutation.mergeRemote`
     * tombstones them after a sync, like orphaned absences.
     */
    fun orphanedRecordIDs(database: TabulaDatabase): List<EntityID<Grade>> {
        val timetables = database.timetables.filter { it.isDeleted }.map { it.id }.toSet()
        val subjects = database.subjects.filter { it.isDeleted }.map { it.id }.toSet()
        return database.grades.filter { !it.isDeleted && (it.timetableID in timetables || it.subjectID in subjects) }.map { it.id }.sorted()
    }

    internal class Sums(val points: Long, val weight: Long) {
        val rounded: Int get() = ((2 * points + weight) / (2 * weight)).toInt()
    }

    internal fun sums(grades: List<Grade>): Sums? = grades.filter { it.isInRange }.ifEmpty { null }?.let { valid ->
        Sums(valid.sumOf { it.valueHundredths.toLong() * it.weightHundredths }, valid.sumOf { it.weightHundredths.toLong() })
    }
}
