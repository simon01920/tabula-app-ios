package sk.simondev.tabula.editors

import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.logic.editors.CycleWeekSelection
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer

/** Names of rotation weeks: one localised full phrase per case, never "Week " + label. */
object EditorWeekNames {
    /** The name of cycle week [week] of [timetable] (plain "Week 2" outside a week rotation). */
    fun name(week: Int, timetable: Timetable, renderer: LocalizedTextRenderer): String =
        when (val name = CycleWeekSelection.name(week, (timetable.rotation as? RotationScheme.WeekCycle)?.cycle?.labels)) {
            is CycleWeekSelection.WeekName.Numbered -> renderer.format("editor.cycleWeek.name", name.index)
            is CycleWeekSelection.WeekName.Named -> renderer.format("editor.lesson.weeks.named", name.label)
            is CycleWeekSelection.WeekName.Verbatim -> name.label
        }
}
