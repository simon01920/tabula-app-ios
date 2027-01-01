package sk.simondev.tabula.core.schedule

import kotlin.math.floor
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/**
 * A course's credits (STUDENT_TOOLS §7): hundredths (7.5 = 750) and whether they are earned. Integers, so stored bytes and totals
 * are the same on every platform.
 */
data class SubjectCredits(val hundredths: Int, val earned: Boolean = false) : JSONEncodable {
    override fun toJSON() = jsonObject("hundredths" to hundredths, "earned" to earned)

    companion object : JSONDecodable<SubjectCredits> {
        /** Valid hundredths: 0…60 credits. */
        val range = 0..6000

        /** null without credits or with a value out of [range] (damaged foreign data). */
        fun of(hundredths: Int?, earned: Boolean?): SubjectCredits? =
            if (hundredths == null || hundredths !in range) null else SubjectCredits(hundredths, earned == true)

        override fun fromJSON(json: JSONValue) = SubjectCredits(json.need("hundredths", Decode.int), json.need("earned", Decode.bool))
    }
}

/** The stored credits; null = none or damaged. */
val Subject.credits: SubjectCredits? get() = SubjectCredits.of(creditsHundredths, creditsEarned)

/** Stores `creditsEarned` only when true. */
fun Subject.withCredits(credits: SubjectCredits?): Subject =
    copy(creditsHundredths = credits?.hundredths, creditsEarned = if (credits?.earned == true) true else null)

/** Credit totals and the credit-weighted average of one timetable (STUDENT_TOOLS §7). */
object CreditSummary {
    data class Totals(val earnedHundredths: Int, val totalHundredths: Int)

    data class WeightedAverage(
        /** null when no subject with credits has a grade. */
        val averageHundredths: Int?,
        /** Subjects with grades but without credits (none or 0): the average leaves them out. */
        val leftOut: Int,
    )

    /** All live subjects of the timetable with credits, whatever the period; null when none has credits. */
    fun totals(of: EntityID<Timetable>, database: TabulaDatabase): Totals? {
        val credits = database.subjects.filter { !it.isDeleted && it.timetableID == of }.mapNotNull { it.credits }
        if (credits.isEmpty()) return null
        return Totals(credits.filter { it.earned }.sumOf { it.hundredths }, credits.sumOf { it.hundredths })
    }

    /**
     * Σ credits × unrounded subject mean / Σ credits over the subjects of [of] (from `GradeAverage.grades`) that have credits, rounded
     * half up like `GradeAverage`. Subjects in ascending ID order, each term `credits × points / weight` in doubles: the same steps as on iOS.
     */
    fun weightedAverage(of: List<Grade>, subjects: List<Subject>): WeightedAverage {
        val credits = HashMap<EntityID<Subject>, Int>()
        for (subject in subjects) subject.credits?.let { credits.putIfAbsent(subject.id, it.hundredths) }
        var points = 0.0
        var weight = 0
        var leftOut = 0
        for ((subjectID, own) in of.groupBy { it.subjectID }.toList().sortedBy { it.first }) {
            val sums = GradeAverage.sums(own) ?: continue
            val hundredths = credits[subjectID] ?: 0
            if (hundredths <= 0) {
                leftOut += 1
                continue
            }
            points += hundredths.toDouble() * sums.points.toDouble() / sums.weight.toDouble()
            weight += hundredths
        }
        // The epsilon as in `GradeAverage.summary`: an exact half must not fall below .5 in binary.
        return WeightedAverage(if (weight == 0) null else floor(points / weight + 0.5 + 1e-9).toInt(), leftOut)
    }
}
