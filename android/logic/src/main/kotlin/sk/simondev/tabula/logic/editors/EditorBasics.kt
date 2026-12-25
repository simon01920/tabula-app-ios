package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.characters
import sk.simondev.tabula.core.support.trimBlank

// Shared helpers of the editors: the field rule for editor inputs, text cleaning, new-entity placeholders.
//
// Field rule: `Timetable.fieldVisibility` controls what summaries show (cards, detail, widgets) and never what editors offer. Every editor
// offers every optional field under "More details", and changing the visibility never deletes or hides a stored value. The absence rule
// (an empty field shows nothing) still applies to read-only views.

/** Which optional lesson fields an editor offers (all of them, whatever the display setting). */
object EditorFieldPolicy {
    /** The optional lesson fields every editor offers, in presentation order. */
    val editorFields: List<LessonField> get() = LessonField.knownValues

    /**
     * True when the "More details" group starts expanded: some optional field already holds a value, so nothing stored is hidden behind a
     * collapsed row. Empty details start collapsed.
     */
    fun moreDetailsStartsExpanded(texts: List<String>, lessonType: LessonType?, bringList: List<String>): Boolean =
        lessonType != null || texts.any { EditorText.trimmedOrNull(it) != null } || EditorText.cleanedList(bringList).isNotEmpty()
}

/** Text cleaning shared by all drafts. */
object EditorText {
    /** [text] trimmed, or null when blank (an empty optional field is stored as absent). */
    fun trimmedOrNull(text: String?): String? = text?.trimBlank()?.ifEmpty { null }

    /** Trimmed, non-blank items in order. */
    fun cleanedList(items: List<String>): List<String> = items.mapNotNull(::trimmedOrNull)

    /** The first user-perceived character of [text] (an emoji field holds exactly one), or null when blank. */
    fun firstCharacter(text: String): String? = trimmedOrNull(text)?.characters()?.first()
}

/** Placeholders for entities that do not exist yet (`AppModel.apply` stamps the real metadata on creation). */
object EditorEntities {
    /** Metadata of a not-yet-created entity. */
    val placeholderMeta = EntityMeta(createdAt = HLCTimestamp.zero, updatedAt = HLCTimestamp.zero)
}

/** Day choices of a timetable (weekdays or cycle days) in presentation order. */
object DayChoices {
    /** Weekdays in [firstWeekday] order restricted to the enabled days, or cycle days `1…length`. */
    fun keys(timetable: Timetable, firstWeekday: Weekday): List<DayKey> = when (val rotation = timetable.rotation) {
        is RotationScheme.DayCycle ->
            if (rotation.cycle.length in DayCycle.validLengths) (1..rotation.cycle.length).map { DayKey.CycleDay(it) } else emptyList()
        else -> Weekday.week(startingAt = firstWeekday).filter { it in timetable.enabledDays }.map { DayKey.Weekday(it) }
    }

    /** The custom label of a cycle day or cycle week, when the user set one. */
    fun label(index: Int, labels: List<String>?): String? = EditorText.trimmedOrNull(labels?.getOrNull(index - 1))
}

/** The list without the items at [indices] (unknown indices are ignored). */
fun <T> List<T>.removingAt(indices: Set<Int>): List<T> = filterIndexed { index, _ -> index !in indices }

/** Reorders like SwiftUI's `move(fromOffsets:toOffset:)`: [to] is a position in the list before the move. */
fun <T> List<T>.moving(from: Set<Int>, to: Int): List<T> {
    val moving = from.sorted().mapNotNull(::getOrNull)
    val rest = removingAt(from)
    val target = (to - from.count { it < to }).coerceIn(0, rest.size)
    return rest.take(target) + moving + rest.drop(target)
}
