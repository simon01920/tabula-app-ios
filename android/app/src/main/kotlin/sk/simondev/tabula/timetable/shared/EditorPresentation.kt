package sk.simondev.tabula.timetable.shared

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import sk.simondev.tabula.appshell.ClosesForDeepLink
import sk.simondev.tabula.design.Detent
import sk.simondev.tabula.design.Sheet
import sk.simondev.tabula.logic.components.EditorContext
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.RouteRegistry

/** What an editor opened from a timetable view edits (`\.editorContext`); null = opened as a launch route. */
val LocalEditorContext = compositionLocalOf<EditorContext?> { null }

/** An editor of another feature, found by its route id, with what it should edit. */
class EditorPresentation private constructor(val route: AppRoute, val context: EditorContext) {
    companion object {
        /** Null while that editor is not registered. */
        fun make(routeID: String, context: EditorContext): EditorPresentation? = RouteRegistry.route(routeID)?.let { EditorPresentation(it, context) }
    }
}

/** `.editorSheet($editor)`: shows the editor with its context. A deep link closes it unless it holds unsaved changes. */
@Composable
fun EditorSheet(presentation: EditorPresentation?, onDismiss: () -> Unit) {
    ClosesForDeepLink(onDismiss)
    Sheet(presentation, onDismiss, presentation?.route?.detents ?: listOf(Detent.Large)) { item ->
        CompositionLocalProvider(LocalEditorContext provides item.context) { item.route.view() }
    }
}

/** `ManagementSheet`: a management screen (timetable, bell schedule, subjects, terms) opened by its route, without a context. */
@Composable
fun RouteSheet(route: AppRoute?, onDismiss: () -> Unit) = Sheet(route, onDismiss, route?.detents ?: listOf(Detent.Large)) { it.view() }
