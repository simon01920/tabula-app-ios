package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.logic.editors.EditorText
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.theme.AppSymbol

// View-independent presentation of a resolved lesson. Every lesson view must use these so the field rule is implemented once:
//   a disabled field is hidden everywhere; an enabled-but-empty field is absent (no placeholder, dash or blank line).

/** The optional lesson fields that may be shown: visible in the timetable *and* non-empty, nothing else. */
data class VisibleLessonFields(
    val room: String?,
    val building: String?,
    val teacher: String?,
    val lessonType: LessonType?,
    val notes: String?,
    /** Non-blank items only; empty when hidden. */
    val bringList: List<String>,
) {
    /** True when no optional field is shown. */
    val isEmpty: Boolean
        get() = room == null && building == null && teacher == null && lessonType == null && notes == null && bringList.isEmpty()

    companion object {
        /** Applies the field rule to [lesson] with the timetable's [visibility]. */
        fun of(lesson: ResolvedLesson, visibility: FieldVisibility): VisibleLessonFields {
            fun text(value: String?, field: LessonField) = if (visibility.isVisible(field)) EditorText.trimmedOrNil(value) else null
            return VisibleLessonFields(
                room = text(lesson.room, LessonField.room), building = text(lesson.building, LessonField.building),
                teacher = text(lesson.teacher, LessonField.teacher),
                lessonType = lesson.lessonType?.takeIf { text(it.rawValue, LessonField.lessonType) != null },
                notes = text(lesson.notes, LessonField.notes),
                bringList = if (visibility.isVisible(LessonField.bringList)) EditorText.cleanedList(lesson.bringList) else emptyList(),
            )
        }

        /** Catalog key of a lesson type's display name, or null for a value this version does not know. */
        fun nameKey(of: LessonType): String? = if (of.isKnown) "lessonType.${of.rawValue}" else null

        /** The type's name; an unknown type shows its raw text (it is user or newer-version data). */
        fun name(type: LessonType, renderer: LocalizedTextRenderer): String = nameKey(type)?.let(renderer::string) ?: type.rawValue
    }
}

/** The status badge of a lesson (modified / cancelled / added). Always icon + text, never colour alone. */
data class LessonStatusBadgeModel(
    /** Drives the tint; the text and icon carry the meaning. */
    val kind: Kind,
    val symbolName: String,
    /** Catalog key of the short badge text. */
    val titleKey: String,
) {
    enum class Kind { modified, cancelled, added }

    companion object {
        /**
         * The badge for a lesson, or null for a regular one. A modified lesson with exactly one reason shows that reason ("Room changed") and
         * its symbol; several → "Changed" and the generic symbol.
         */
        fun make(status: ResolvedLesson.Status, reasons: List<ModificationReason>): LessonStatusBadgeModel? {
            val symbol = AppSymbol.status(status, reasons)?.rawValue ?: return null
            return when (status) {
                ResolvedLesson.Status.scheduled -> null
                ResolvedLesson.Status.cancelled -> LessonStatusBadgeModel(Kind.cancelled, symbol, "lesson.status.cancelled")
                ResolvedLesson.Status.added -> LessonStatusBadgeModel(Kind.added, symbol, "lesson.status.added")
                ResolvedLesson.Status.modified ->
                    LessonStatusBadgeModel(Kind.modified, symbol, reasons.singleOrNull()?.l10nKey ?: "lesson.status.modified")
            }
        }
    }
}

/**
 * The single TalkBack sentence of a lesson, e.g. "Matematika, 2. hodina, 8:55 až 9:40, učebňa 214, zmenené: iná učebňa". Each part is one
 * complete catalog phrase; hidden or empty fields are omitted.
 */
object LessonAccessibilityLabel {
    /** The sentence for [lesson]; [badges] (tasks / exam of this occurrence) are read last. */
    fun make(
        lesson: ResolvedLesson, visibility: FieldVisibility, reasons: List<ModificationReason>, badges: LessonBadges? = null,
        renderer: LocalizedTextRenderer,
    ): String = renderer.joined(parts(lesson, visibility, reasons, badges, renderer))

    /** The individual phrases, in reading order. */
    fun parts(
        lesson: ResolvedLesson, visibility: FieldVisibility, reasons: List<ModificationReason>, badges: LessonBadges? = null,
        renderer: LocalizedTextRenderer,
    ): List<String> {
        val fields = VisibleLessonFields.of(lesson, visibility)
        val formatter = renderer.formatter
        val number = lesson.periodNumber
        val label = EditorText.trimmedOrNil(lesson.periodLabel)
        return listOfNotNull(
            lesson.subject.name,
            when {
                number != null -> renderer.format("a11y.lesson.period", number)
                label != null -> renderer.format("a11y.lesson.periodLabel", label)
                else -> null
            },
            renderer.format("a11y.lesson.time", formatter.time(lesson.startTime), formatter.time(lesson.endTime)),
            fields.room?.let { renderer.format("a11y.lesson.room", it) },
            fields.building?.let { renderer.format("a11y.lesson.building", it) },
            fields.teacher?.let { renderer.format("a11y.lesson.teacher", it) },
            fields.lessonType?.let { VisibleLessonFields.name(it, renderer) },
            fields.notes?.let { renderer.format("a11y.lesson.notes", it) },
            if (fields.bringList.isEmpty()) null else renderer.format("a11y.lesson.bring", formatter.list(fields.bringList)),
            when (lesson.status) {
                ResolvedLesson.Status.scheduled -> null
                ResolvedLesson.Status.cancelled -> renderer.string("a11y.lesson.cancelled")
                ResolvedLesson.Status.added -> renderer.string("a11y.lesson.added")
                ResolvedLesson.Status.modified ->
                    if (reasons.isEmpty()) renderer.string("a11y.lesson.modified")
                    else renderer.format("a11y.lesson.modifiedReasons", formatter.list(reasons.map { renderer.string(it.l10nKey) }))
            },
        ) + badges?.accessibilityParts(renderer).orEmpty()
    }
}
