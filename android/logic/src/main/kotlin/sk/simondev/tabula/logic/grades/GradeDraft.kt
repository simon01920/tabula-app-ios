package sk.simondev.tabula.logic.grades

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.trimBlank
import sk.simondev.tabula.logic.editors.EditorEntities
import sk.simondev.tabula.logic.editors.EditorSaveMerge
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import java.util.UUID

/**
 * Edit state of the grade editor. The numbers are typed text, so decimal comma and point both work whatever the keyboard and language offer.
 */
data class GradeDraft(
    val gradeID: EntityID<Grade>,
    val isNew: Boolean,
    val timetableID: EntityID<Timetable>?,
    val subjectID: EntityID<Subject>?,
    val title: String,
    val valueText: String,
    val weightText: String,
    val date: LocalDate,
    val examID: EntityID<Exam>?,
    private val base: Grade?,
) {
    /** A problem that blocks saving. */
    enum class Issue {
        noSubject, value, weight;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "grades.editor.issue.$name"
    }

    /** Chooses the subject (and with it the timetable). */
    fun withSubject(subject: Subject): GradeDraft = copy(subjectID = subject.id, timetableID = subject.timetableID)

    private val value: Int? get() = hundredths(valueText)?.takeIf { it in Grade.valueRange }
    private val weight: Int? get() = hundredths(weightText)?.takeIf { it in Grade.weightRange }

    /** Problems that block saving, in display order. */
    val issues: List<Issue>
        get() = listOfNotNull(
            Issue.noSubject.takeIf { subjectID == null || timetableID == null }, Issue.value.takeIf { value == null }, Issue.weight.takeIf { weight == null },
        )

    val canSave: Boolean get() = issues.isEmpty()

    /** The grade to store (`AppModel.apply` stamps it), or null while [issues] is not empty. */
    fun makeGrade(): Grade? {
        val timetableID = timetableID ?: return null
        val subjectID = subjectID ?: return null
        val value = value ?: return null
        val weight = weight ?: return null
        val grade = base ?: Grade(
            gradeID, EditorEntities.placeholderMeta, timetableID, subjectID, valueHundredths = value, date = date, examID = examID,
        )
        return grade.copy(
            timetableID = timetableID, subjectID = subjectID, title = title.trimBlank(), valueHundredths = value, weightHundredths = weight, date = date,
        )
    }

    /**
     * [makeGrade] against the grade [stored] now: one deleted meanwhile is not brought back, and an exam link cleared meanwhile (exam deleted)
     * stays cleared.
     */
    fun gradeForSave(stored: Grade?): EditorSaveMerge<Grade>? = makeGrade()?.let {
        when {
            stored == null -> if (isNew) EditorSaveMerge.Save(it) else EditorSaveMerge.DeletedMeanwhile
            stored.isDeleted -> EditorSaveMerge.DeletedMeanwhile
            else -> EditorSaveMerge.Save(it.copy(examID = stored.examID))
        }
    }

    companion object {
        /** Edits [grade]; [formatter] writes its numbers. */
        fun of(grade: Grade, formatter: TimetableFormatter) = GradeDraft(
            grade.id, false, grade.timetableID, grade.subjectID, grade.title, formatter.hundredths(grade.valueHundredths),
            formatter.hundredths(grade.weightHundredths), grade.date, grade.examID, grade,
        )

        /** A new grade today; from a finished [exam] it takes the title and the exam's date. */
        fun new(today: LocalDate, subject: Subject? = null, exam: Exam? = null, id: EntityID<Grade> = EntityID(UUID.randomUUID())) = GradeDraft(
            id, true, subject?.timetableID, subject?.id, exam?.title.orEmpty(), "", "1", exam?.let { minOf(it.date, today) } ?: today, exam?.id, null,
        )

        private val number = Regex("(\\p{Nd}{1,6})(?:[.,．，](\\p{Nd}{1,2}))?")

        /** Parses "1", "1.5", "1,25", "92" (also full-width digits) into hundredths; null for anything else, more than two decimals included. */
        fun hundredths(text: String): Int? {
            val (whole, decimals) = number.matchEntire(text.trimBlank())?.destructured ?: return null
            return (whole + decimals.padEnd(2, '0')).fold(0) { result, character -> result * 10 + character.digitToInt() }
        }
    }
}
