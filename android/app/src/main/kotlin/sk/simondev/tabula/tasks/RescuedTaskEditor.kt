package sk.simondev.tabula.tasks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import sk.simondev.tabula.attachments.draftRescue
import sk.simondev.tabula.design.Sheet
import sk.simondev.tabula.environment.appModel

/** Opens the task editor again with what was typed, when Android ended the app while a picker or viewer was in front of it. */
@Composable
fun RescuedTaskEditor() {
    val model = appModel
    var rescued by remember { mutableStateOf(draftRescue(model).take(model.today)) }
    Sheet(rescued, { rescued = null }) { TaskEditorBody(it, startsDirty = true) }
}
