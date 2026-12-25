package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.characters
import sk.simondev.tabula.core.support.trimBlank

// Shared pure helpers of the editors. (`LocalDateBridge` of iOS is not needed: our pickers work on LocalDate and LocalTime.)

/**
 * Which optional lesson fields an editor offers: all of them. `Timetable.fieldVisibility` controls what summaries show and never what
 * editors offer, and changing it never deletes or hides a stored value.
 */
object EditorFieldPolicy {
    /** The optional lesson fields every editor offers, in presentation order. */
    val editorFields: List<LessonField> get() = LessonField.knownValues

    /** True when the "More details" group starts expanded: some optional field already holds a value, so nothing stored is hidden. */
    fun moreDetailsStartsExpanded(texts: List<String>, lessonType: LessonType?, bringList: List<String>): Boolean =
        lessonType != null || (texts + bringList).any { EditorText.trimmedOrNil(it) != null }
}

/** Text cleaning shared by all drafts. */
object EditorText {
    /** [text] trimmed, or null when blank (an empty optional field is stored as absent). */
    fun trimmedOrNil(text: String?): String? = text?.trimBlank()?.ifEmpty { null }

    /** Trimmed, non-blank items in order. */
    fun cleanedList(items: List<String>): List<String> = items.mapNotNull(::trimmedOrNil)

    /** The first user-perceived character of [text] (an emoji field holds exactly one), or null when blank. */
    fun firstCharacter(text: String): String? = trimmedOrNil(text)?.characters()?.first()
}

/** Placeholders for entities that do not exist yet (`AppModel.apply` stamps the real metadata on creation). */
object EditorEntities {
    val placeholderMeta = EntityMeta(createdAt = HLCTimestamp.zero, updatedAt = HLCTimestamp.zero)
}

/** Day choices of a timetable (weekdays or cycle days) in presentation order. */
object DayChoices {
    /** Weekdays in [firstWeekday] order restricted to the enabled days, or cycle days `1..length`. */
    fun keys(timetable: Timetable, firstWeekday: Weekday): List<DayKey> = when (val rotation = timetable.rotation) {
        is RotationScheme.DayCycle ->
            if (rotation.cycle.length in DayCycle.validLengths) (1..rotation.cycle.length).map(DayKey::CycleDay) else emptyList()
        else -> Weekday.week(startingAt = firstWeekday).filter { it in timetable.enabledDays }.map(DayKey::Weekday)
    }

    /** The custom label of a cycle day or cycle week (1-based [index]), when the user set one. */
    fun label(index: Int, labels: List<String>?): String? = EditorText.trimmedOrNil(labels?.getOrNull(index - 1))
}
