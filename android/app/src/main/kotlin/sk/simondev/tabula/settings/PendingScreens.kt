package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.*

// Screens of other features that are not ported yet. Delete each one and import the real composable as soon as its owner
// has it: editors (TimetableEditorView, SubjectsListView, BellScheduleEditorView, TermsEditorView, TimetablesManagerView —
// all with embedded = true — and NewTimetableSheet), absences (AbsencesSettingsView), imports (PhotoImportView).

@Composable
internal fun TimetableEditorView() = Pending("editor.timetable.title")
@Composable
internal fun SubjectsListView() = Pending("editor.subjects.title")
@Composable
internal fun BellScheduleEditorView() = Pending("settings.bell.row")
@Composable
internal fun TermsEditorView() = Pending("settings.terms.row")
@Composable
internal fun TimetablesManagerView() = Pending("settings.timetables.manage")
@Composable
internal fun AbsencesSettingsView() = Pending("settings.absences.title")
@Composable
internal fun NewTimetableSheet() = NavigationStack { Pending("settings.timetables.add") }
@Composable
internal fun PhotoImportView() = NavigationStack { Pending("settings.import.title") }

@Composable
private fun Pending(titleKey: String) = NavigationPage(l10n(titleKey)) {}
