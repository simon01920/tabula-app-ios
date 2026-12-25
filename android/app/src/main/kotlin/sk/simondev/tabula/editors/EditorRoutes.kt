package sk.simondev.tabula.editors

import androidx.compose.runtime.Composable
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.EditorLaunchTarget
import sk.simondev.tabula.logic.editors.DayChoices
import sk.simondev.tabula.logic.editors.NewLessonContext
import sk.simondev.tabula.logic.editors.SlotDraft
import sk.simondev.tabula.core.model.LessonSlot
import sk.simondev.tabula.routing.AppRoute
import sk.simondev.tabula.routing.AppTab
import sk.simondev.tabula.routing.RoutePlacement
import sk.simondev.tabula.routing.RouteProvider
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.timetable.shared.LocalEditorContext

/**
 * Every editor is a sheet over the Timetable tab. Timetable views open them with a `LocalEditorContext`; without one (launch
 * route) each picks something meaningful from the data.
 */
object EditorRoutes : RouteProvider {
    override val routes = listOf(
        editor("editor.lesson") { LessonEditorRoute() },
        editor("editor.lesson-new") { LessonEditorRoute(isNew = true) },
        editor("editor.subject") { SubjectEditorRoute() },
        editor("editor.subjects") { SubjectsListView() },
        editor("editor.bell") { BellScheduleEditorView() },
        editor("editor.bell-period") { BellScheduleEditorView(opensFirstPeriod = true) },
        editor("editor.timetable") { TimetableEditorView() },
        editor("editor.terms") { TermsEditorView() },
        editor("editor.day-change") { DayChangeEditorRoute() },
        editor("editor.timetables") { TimetablesManagerView() },
    )

    private fun editor(id: String, view: @Composable () -> Unit) = AppRoute(id, RoutePlacement.Sheet(AppTab.timetable), view)
}

@Composable
private fun LessonEditorRoute(isNew: Boolean = false) {
    val model = appModel
    when (val target = EditorLaunchTarget.of(LocalEditorContext.current)) {
        is EditorLaunchTarget.EditLesson -> LessonEditorView(LessonEditorTarget.Existing(target.lessonID), target.timetableID)
        is EditorLaunchTarget.NewLesson -> LessonEditorView(LessonEditorTarget.New(target.context), target.timetableID)
        else -> {
            val lesson = if (isNew) null else EditorSeedPicker.firstLesson(model)
            LessonEditorView(if (lesson != null) LessonEditorTarget.Existing(lesson.id) else LessonEditorTarget.New(sampleContext(model)))
        }
    }
}

/** The second enabled day and the third lesson period (what tapping that empty cell would pass). */
private fun sampleContext(model: AppModel): NewLessonContext {
    val timetable = model.activeTimetable ?: return NewLessonContext()
    val days = DayChoices.keys(timetable, model.calendarContext.firstWeekday)
    val period = SlotDraft.lessonPeriods(model.database?.defaultSchedule(timetable)).getOrNull(2)
    return NewLessonContext(days.getOrNull(1) ?: days.firstOrNull(), period?.let { LessonSlot.Period(it.id, span = 1) })
}

@Composable
private fun SubjectEditorRoute() {
    val target = EditorLaunchTarget.of(LocalEditorContext.current)
    // The quick-add sheet lists subjects live from the model, so the new subject appears there without a callback.
    if (target is EditorLaunchTarget.NewSubject) SubjectEditorView(null, target.timetableID)
    else SubjectEditorView(EditorSeedPicker.firstSubject(appModel)?.id)
}

@Composable
private fun DayChangeEditorRoute() {
    val target = EditorLaunchTarget.of(LocalEditorContext.current)
    if (target is EditorLaunchTarget.DayChange) DayChangeEditorView(target.date, target.lessonID, target.timetableID) else DayChangeEditorView()
}
