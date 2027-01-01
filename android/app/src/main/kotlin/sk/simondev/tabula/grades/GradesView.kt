package sk.simondev.tabula.grades

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GradePeriod
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.exams.ExamsSheet
import sk.simondev.tabula.logic.grades.GradesModel
import sk.simondev.tabula.logic.grades.SubjectGradesModel
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.SubjectBadge

// The grade pages of the Exams tab: the first row of the tab, the averages of the active timetable and one subject's grades.
// No scale has a "best" direction, so nothing here is coloured by the value. All numbers and sentences come from the models.

/** The first row of the Exams tab: "Grades" with the overall average. */
@Composable
fun GradesLinkRow(open: () -> Unit, modifier: Modifier = Modifier) {
    val model = appModel
    val database = model.database
    val timetable = model.activeTimetable
    val average = if (database == null || timetable == null) null
    else GradesModel.make(database, timetable.id, model.today, model.renderer).overallText
    val title = l10n("grades.title")
    val spoken = model.renderer.joined(listOfNotNull(title, average?.let { model.renderer.format("a11y.grades.average", it) }))
    NavigationRow(open, modifier) {
        Box(Modifier.heightIn(min = 44.dp).clearAndSetSemantics { contentDescription = spoken }, Alignment.CenterStart) {
            LabeledContent({ Label(title, AppSymbol.grade) }) { if (average != null) Text(average, font = Font.body.monospacedDigit(), color = Color.secondary) }
        }
    }
}

/** Overall average, period and the subjects with their average and count. */
@Composable
fun GradesView(present: (ExamsSheet) -> Unit, openSubject: (EntityID<Subject>, GradePeriod) -> Unit, hidesBack: Boolean = false) {
    val model = appModel
    // The view choice (not stored); null = the initial period.
    var period by remember { mutableStateOf<GradePeriod?>(null) }
    val database = model.database
    val timetable = model.activeTimetable
    val grades = if (database == null || timetable == null) null
    else GradesModel.make(database, timetable.id, model.today, model.renderer, period)
    val canAdd = timetable != null && !model.isReadOnly
    val add = { present(ExamsSheet.Grade(GradeEditorTarget.New())) }
    NavigationPage(
        l10n("grades.title"), hidesBack = hidesBack,
        trailing = { ToolbarButton("plus", l10n("grades.add"), add, enabled = canAdd) },
    ) {
        ReadableWidth {
            if (grades == null || !grades.showsList) {
                ContentUnavailableView(l10n("grades.empty.title"), AppSymbol.grade.rawValue, description = l10n("grades.empty.message")) {
                    Button(add, style = ButtonStyle.BorderedProminent, enabled = canAdd) {
                        Box(Modifier.heightIn(min = 44.dp), Alignment.Center) { Text(l10n("grades.add")) }
                    }
                }
            } else {
                Form { Averages(grades, { period = it }, openSubject) }
            }
        }
    }
}

@Composable
private fun Averages(grades: GradesModel, choose: (GradePeriod) -> Unit, openSubject: (EntityID<Subject>, GradePeriod) -> Unit) {
    val overall = grades.overallText
    val footer = if (grades.credits == null) "grades.overall.footer" else "grades.overall.footer.withCredits"
    Section(footer = if (overall == null) null else l10n(footer)) {
        if (overall != null) AverageRow(l10n("grades.overall"), overall)
        grades.creditAverageText?.let { AverageRow(l10n("grades.credits.average"), it, Font.title3) }
        if (grades.periods.size > 1) {
            val names = grades.periods.associateWith { l10n(GradesModel.periodKey(it)) }
            MenuPicker(l10n("grades.period"), grades.periods, grades.period, choose, Modifier.heightIn(min = 44.dp)) { names.getValue(it) }
        }
    }
    grades.credits?.let { credits ->
        Section(footer = if (grades.creditAverageLeavesOut) l10n("grades.credits.leftOut") else null) {
            val title = l10n("grades.credits.earned")
            val spoken = appModel.renderer.joined(listOf(title, credits.valueText))
            // The text carries the meaning; the bar only repeats it.
            Column(Modifier.padding(vertical = 4.dp).clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(8.dp)) {
                LabeledContent(title) { Text(credits.valueText, font = Font.body.monospacedDigit(), color = Color.primary) }
                ProgressBar(credits.fraction.toFloat())
            }
        }
    }
    Section(header = l10n("grades.subjects")) {
        if (grades.rows.isEmpty()) Text(l10n("grades.empty.period"), color = Color.secondary)
        for (row in grades.rows) key(row.subject.id) {
            NavigationRow({ openSubject(row.subject.id, grades.period) }) {
                Box(Modifier.clearAndSetSemantics { contentDescription = row.accessibilityLabel }) {
                    AdaptiveStack(Modifier.fillMaxWidth().heightIn(min = 44.dp), spacing = 12.dp) {
                        SubjectBadge(row.subject, size = 36.dp)
                        Column(Modifier.expands(), Arrangement.spacedBy(2.dp)) {
                            Text(row.subject.name)
                            Text(row.countText, font = Font.footnote, color = Color.secondary)
                            row.creditsText?.let { CreditsLine(it, row.creditsEarned) }
                        }
                        Text(row.averageText, font = Font.title3.semibold().monospacedDigit())
                    }
                }
            }
        }
    }
}

/** "6 credits" and, when earned, a seal with the word (never colour alone). */
@Composable
private fun CreditsLine(text: String, isEarned: Boolean) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(text, font = Font.footnote, color = Color.secondary)
    if (isEarned) Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon("checkmark.seal", font = Font.footnote, color = Color.secondary)
        Text(l10n("grades.credits.earnedMark"), font = Font.footnote, color = Color.secondary)
    }
}

@Composable
private fun AverageRow(title: String, value: String, font: TextStyle = Font.title2) =
    LabeledContent(title, Modifier.heightIn(min = 44.dp)) { Text(value, font = font.semibold().monospacedDigit(), color = Color.primary) }

/** One subject's grades by date: tap to edit, swipe to delete. */
@Composable
fun GradeSubjectView(subjectID: EntityID<Subject>, period: GradePeriod, present: (ExamsSheet) -> Unit) {
    val model = appModel
    val database = model.database
    val subject = database?.subjects?.firstOrNull { it.id == subjectID && !it.isDeleted }
    NavigationPage(
        subject?.name.orEmpty(),
        trailing = {
            ToolbarButton("plus", l10n("grades.add"), { present(ExamsSheet.Grade(GradeEditorTarget.New(subject = subjectID))) }, enabled = subject != null && !model.isReadOnly)
        },
    ) {
        ReadableWidth {
            if (database == null || subject == null) ContentUnavailableView(l10n("grades.empty.title"), AppSymbol.grade.rawValue)
            else SubjectGrades(SubjectGradesModel.make(database, subject, period, model.today, model.renderer), subjectID, present)
        }
    }
}

@Composable
private fun SubjectGrades(grades: SubjectGradesModel, subjectID: EntityID<Subject>, present: (ExamsSheet) -> Unit) {
    val model = appModel
    val delete = l10n("editor.common.delete")
    Form {
        grades.averageText?.let { average -> Section { AverageRow(l10n("grades.average"), average) } }
        grades.creditsText?.let { credits ->
            val title = l10n("editor.subject.credits")
            val spoken = model.renderer.joined(listOfNotNull(title, credits, if (grades.creditsEarned) l10n("grades.credits.earnedMark") else null))
            Section {
                TapRow({ present(ExamsSheet.Subject(subjectID)) }, enabled = !model.isReadOnly, hint = l10n("grades.credits.editHint")) {
                    Box(Modifier.heightIn(min = 44.dp).clearAndSetSemantics { contentDescription = spoken }, Alignment.CenterStart) {
                        LabeledContent(title) { CreditsLine(credits, grades.creditsEarned) }
                    }
                }
            }
        }
        Section {
            if (grades.rows.isEmpty()) Text(l10n("grades.empty.period"), color = Color.secondary)
            for (row in grades.rows) key(row.id) {
                SwipeActions(trailing = listOf(SwipeAction(delete, AppSymbol.delete.rawValue, Color.red) { model.apply(DatabaseMutation.delete(row.id)) })) {
                    TapRow({ present(ExamsSheet.Grade(GradeEditorTarget.Existing(row.id))) }) {
                        Box(Modifier.clearAndSetSemantics { contentDescription = row.accessibilityLabel }) {
                            AdaptiveStack(Modifier.fillMaxWidth().heightIn(min = 44.dp), spacing = 12.dp) {
                                Column(Modifier.expands(), Arrangement.spacedBy(2.dp)) {
                                    Text(row.title)
                                    Text(row.dateText, font = Font.footnote, color = Color.secondary)
                                    row.weightText?.let { Text(it, font = Font.footnote, color = Color.secondary) }
                                }
                                Text(row.valueText, font = Font.title3.semibold().monospacedDigit())
                            }
                        }
                    }
                }
            }
        }
    }
}
