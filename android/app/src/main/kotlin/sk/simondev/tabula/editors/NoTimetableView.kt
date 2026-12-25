package sk.simondev.tabula.editors

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel

/** The "no timetable yet" state of Today and Timetable, with an action that opens the New Timetable sheet. */
@Composable
fun NoTimetableView(titleKey: String, messageKey: String) {
    val model = appModel
    var adding by remember { mutableStateOf(false) }
    ContentUnavailableView(l10n(titleKey), "calendar.badge.exclamationmark", description = l10n(messageKey)) {
        Button(l10n("editor.timetables.add"), { adding = true }, style = ButtonStyle.BorderedProminent, enabled = !model.isReadOnly && model.database != null)
    }
    Sheet(adding, { adding = false }) { NewTimetableSheet() }
    ClosesForDeepLink { adding = false }
}
