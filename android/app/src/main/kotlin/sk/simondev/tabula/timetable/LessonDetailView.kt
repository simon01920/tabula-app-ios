package sk.simondev.tabula.timetable

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.OccurrenceID
import sk.simondev.tabula.core.model.Timetable

/** Placeholder until the lesson detail is merged. */
data class LessonDetailTarget(val timetableID: EntityID<Timetable>, val occurrenceID: OccurrenceID, val date: LocalDate) { companion object }

@Composable
fun LessonDetailView(target: LessonDetailTarget) {}
