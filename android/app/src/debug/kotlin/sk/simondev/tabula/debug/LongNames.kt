package sk.simondev.tabula.debug

import androidx.compose.runtime.*
import sk.simondev.tabula.core.model.GridLayoutStyle
import sk.simondev.tabula.core.model.TimetableViewKind
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.timetable.LocalGridLayoutOverride
import sk.simondev.tabula.timetable.TimetableRootView

/** The grid with full subject names, as after an import: the sample data has short names everywhere. */
@Composable
internal fun LongNamesRoute(style: GridLayoutStyle) {
    val model = appModel
    LaunchedEffect(Unit) {
        for (subject in model.database?.subjects.orEmpty()) {
            model.apply(TimetableManagement.saveSubjectMutation(subject.copy(shortName = null), model.database ?: return@LaunchedEffect, model.formatter.locale))
        }
    }
    CompositionLocalProvider(LocalGridLayoutOverride provides style) { TimetableRootView(TimetableViewKind.grid) }
}
