package sk.simondev.tabula.logic.routing

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.logic.reminders.ItemLink
import java.net.URI
import java.net.URISyntaxException

/**
 * URL form of [ItemLink] for widget taps, live updates and shortcuts:
 *
 *     tabula://open/today                      → Today tab
 *     tabula://open/lesson/<OccurrenceID>      → the lesson's tab (as a notification tap)
 *     tabula://open/task/<UUID>                → Tasks tab + task detail
 *     tabula://open/exam/<UUID>                → Exams tab + exam detail
 *     tabula://open/pack/<yyyy-MM-dd>          → Today tab ("pack tonight")
 *     tabula://open/new-task                   → Tasks tab + the new-task editor
 *
 * Parsing is strict: any URL can be sent to the app by other apps or web pages, so a malformed one is ignored. Opening a link only
 * navigates; it never changes data.
 */
object ItemLinkURL {
    const val scheme = "tabula"
    /** Host of navigation links. */
    const val host = "open"
    /** Longest accepted URL (characters). */
    internal const val maxLength = 200

    /** The URL of [link]. Every component is [A-Za-z0-9:-] (validated shapes), so no percent-encoding is needed. */
    fun url(link: ItemLink): String = "$scheme://$host/" + when (link) {
        ItemLink.Today -> "today"
        ItemLink.NewTask -> "new-task"
        is ItemLink.Lesson -> "lesson/${link.id.rawValue}"
        is ItemLink.Task -> "task/${link.id.uuidString}"
        is ItemLink.Exam -> "exam/${link.id.uuidString}"
        is ItemLink.PackTonight -> "pack/${link.date.isoString}"
    }

    /** The link a URL names, or null for anything that is not a well-formed Tabula navigation link. */
    fun link(url: String): ItemLink? {
        if (url.length > maxLength) return null
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.scheme.equals(scheme, ignoreCase = true) || !uri.host.equals(host, ignoreCase = true)) return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        val parts = uri.path.split("/").drop(1)
        if (parts.size == 1) return when (parts[0]) {
            "today" -> ItemLink.Today
            "new-task" -> ItemLink.NewTask
            else -> null
        }
        if (parts.size != 2) return null
        val value = parts[1]
        return when (parts[0]) {
            "lesson" -> if (isOccurrenceID(value)) ItemLink.Lesson(OccurrenceID(value)) else null
            "task" -> parseUUID(value)?.let { ItemLink.Task(EntityID(it)) }
            "exam" -> parseUUID(value)?.let { ItemLink.Exam(EntityID(it)) }
            "pack" -> date(value)?.let(ItemLink::PackTonight)
            else -> null
        }
    }

    /** `lesson:<UUID>:<yyyy-MM-dd>` or `override:<UUID>` (the `OccurrenceID` formats). */
    internal fun isOccurrenceID(value: String): Boolean {
        val parts = value.split(":")
        return when (parts[0]) {
            "lesson" -> parts.size == 3 && parseUUID(parts[1]) != null && date(parts[2]) != null
            "override" -> parts.size == 2 && parseUUID(parts[1]) != null
            else -> false
        }
    }

    private fun date(text: String): LocalDate? = LocalDate.parse(text)?.takeIf { it.isoString == text }
}
