package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.reminders.uuidDecoder
import java.util.UUID

// Timetable choice for the *Now & Next* and *Today* widgets.
//
// Selection rules (`WidgetSnapshot.selecting`):
//   - nothing chosen (the default) or the active timetable → the active timetable;
//   - another timetable with data → its days and following lesson in place of the active one's;
//   - another timetable without data (size budget) → null → the widget's "Open Tabula" state (never another timetable's lessons under the
//     chosen name);
//   - a chosen timetable that no longer exists → the active timetable.

/** One timetable as the widgets know it. */
data class TimetableSection(
    val id: UUID,
    /** User name (shortened). */
    val name: String,
    /** The app's active timetable (its days are `WidgetSnapshot.days`). */
    val isActive: Boolean,
    /** Covered days; null for the active timetable and for one that did not fit the size budget. */
    val days: List<WidgetSnapshot.Day>? = null,
    /** The first lesson after the covered days. */
    val followingLesson: WidgetSnapshot.Lesson? = null,
) : JSONEncodable {
    /** The widgets can show it (active, or its days are in the snapshot). */
    val hasData: Boolean get() = isActive || days != null

    override fun toJSON() = jsonObject("i" to id.uuidString, "n" to name, "a" to isActive, "d" to days, "f" to followingLesson)

    companion object : JSONDecodable<TimetableSection> {
        override fun fromJSON(json: JSONValue) = TimetableSection(
            json.need("i", uuidDecoder), json.need("n", Decode.string), json.need("a", Decode.bool), json.opt("d", Decode.list(WidgetSnapshot.Day)),
            json.opt("f", WidgetSnapshot.Lesson),
        )
    }
}

/** A timetable the widget's configuration screen offers. [id] is the UUID string. */
data class TimetableChoice(val id: String, val name: String, val isActive: Boolean)

/** The snapshot as the widget configured for [timetableID] should see it. */
fun WidgetSnapshot.selecting(timetableID: String?): WidgetSnapshot? {
    val id = timetableID?.let(::parseUUID) ?: return this
    val section = timetables?.firstOrNull { it.id == id }?.takeIf { !it.isActive } ?: return this
    return section.days?.let { copy(days = it, followingLesson = section.followingLesson, hasTimetable = true) }
}

/** The timetables to offer, in display order (empty with a single timetable: there is no choice to make). */
val WidgetSnapshot.timetableChoices: List<TimetableChoice>
    get() = timetables.orEmpty().map { TimetableChoice(it.id.uuidString, it.name, it.isActive) }
