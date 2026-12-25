package sk.simondev.tabula.timetable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.CycleLabel
import sk.simondev.tabula.logic.components.EditorContext
import sk.simondev.tabula.logic.components.QuickAddScope
import sk.simondev.tabula.logic.components.QuickAddSubjects
import sk.simondev.tabula.logic.components.QuickAddTarget
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.state.ApplyResult
import sk.simondev.tabula.timetable.shared.EditorPresentation
import sk.simondev.tabula.timetable.shared.EditorSheet
import sk.simondev.tabula.timetable.shared.SubjectBadge
import java.util.UUID

val quickAddDetents = listOf(Detent.Medium, Detent.Large)

/** Tap a free period, tap a subject: a weekly lesson. */
@Composable
fun QuickAddSheet(target: QuickAddTarget) {
    val model = appModel
    val dismiss = LocalDismiss.current
    val haptics = rememberHaptics()
    var editor by remember { mutableStateOf<EditorPresentation?>(null) }
    var failed by remember { mutableStateOf(false) }
    val database = model.database
    val resolver = model.resolver(target.timetableID)
    val subjects = remember(database, target) { database?.let { QuickAddSubjects.list(it, target.timetableID, model.formatter.locale) }.orEmpty() }
    val cycleWeek = target.cycleWeek?.let { week -> resolver?.let { CycleLabel.week(week, it.timetable.rotation, it.rotation.labelForCycleWeek(week)) } }
    val dayLabel = (target.dayKey as? DayKey.CycleDay)?.let { resolver?.rotation?.labelForCycleDay(it.index) }

    fun add(subject: Subject) {
        val lesson = target.makeLesson(EntityID(UUID.randomUUID()), subject.id)
        if (model.apply(DatabaseMutation.upsert(lesson)) is ApplyResult.Applied) { haptics.success(); dismiss() } else failed = true
    }

    NavigationStack {
        NavigationPage(l10n("timetable.quickAdd.title"), leading = { ToolbarButton(null, l10n("timetable.action.cancel"), dismiss) }) {
            Form {
                Section(
                    // "Every Monday · Week B · Period 7 (13:40–14:25)"
                    headerContent = { Text(QuickAddScope.text(target, cycleWeek, dayLabel, model.renderer), font = Font.subheadline.semibold(), color = Color.primary) },
                    footerContent = if (failed) { { Label(l10n("timetable.quickAdd.failed"), "exclamationmark.triangle") } }
                        else if (cycleWeek != null) { { Text(l10n("timetable.quickAdd.cycleWeekOnlyFooter")) } } else null,
                ) {
                    if (subjects.isEmpty()) ContentUnavailableView(l10n("timetable.quickAdd.noSubjects"), "books.vertical", Modifier.height(180.dp))
                    val hint = l10n("timetable.quickAdd.subjectHint")
                    subjects.forEach { subject ->
                        TapRow({ add(subject) }, Modifier.semantics(mergeDescendants = true) { onClick(hint) { add(subject); true } }) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                                Box {
                                    Text("", Modifier.padding(start = 5.dp))   // iOS starts the separator at the badge's emoji
                                    SubjectBadge(SubjectSummary(subject), size = 36.dp)
                                }
                                Text(subject.name)
                            }
                        }
                    }
                }
                Section {
                    val make = EditorPresentation.make(EditorContext.RouteID.subject, EditorContext(target.timetableID, EditorContext.Target.NewSubject))
                    ButtonRow(l10n("timetable.quickAdd.newSubject"), { editor = make }, icon = "plus", enabled = make != null)
                }
            }
        }
    }
    EditorSheet(editor) { editor = null }
}
