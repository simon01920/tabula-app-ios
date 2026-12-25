package sk.simondev.tabula.absences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.clearAbsence
import sk.simondev.tabula.logic.state.markAbsence
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult
import sk.simondev.tabula.timetable.LessonDetailTarget
import sk.simondev.tabula.timetable.LessonDetailView

/** One course (subject × lesson type): its count, its own allowance, the missed lessons and Add Missed Lesson. */
@Composable
fun AbsenceGroupView(group: AbsenceGroup, timetableID: EntityID<Timetable>) {
    val model = appModel
    val database = model.database ?: return
    var adding by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<LessonDetailTarget?>(null) }
    val summary = remember(database, model.today, model.calendarContext, timetableID) { AbsenceCounter.summary(timetableID, database, model.today, model.calendarContext) }
    val subjects = AbsencePresentation.subjectsByID(database.subjects)
    val records = AbsenceCounter.records(timetableID, database, summary.period).filter { AbsenceCounter.group(it, database) == group }.reversed()
    val perCourse = summary.settings.mode.effective == AbsenceMode.perCourse
    val count = summary.count(group)

    NavigationPage(AbsencePresentation.groupName(group, subjects, model.renderer)) {
        ReadableWidth {
            Form {
                // Overall mode, or an untracked type with old marks: the count alone.
                Section(footer = model.absencePeriodFooter(summary, timetableID)) { AbsenceStatusRow(count?.count ?: records.size, if (perCourse) count?.allowance else null) }
                if (perCourse) subjects[group.subjectID]?.let { OwnAllowanceSection(it, group.lessonType, summary.settings) }
                if (records.isNotEmpty()) Section(l10n("absences.summary.missed")) {
                    val remove = l10n("absences.summary.remove")
                    records.forEach { record ->
                        key(record.id) {
                            val clear = { model.apply(DatabaseMutation.clearAbsence(record.lessonID, record.date)); Unit }
                            SwipeActions(trailing = listOf(SwipeAction(remove, AppSymbol.delete.rawValue, Color.red, clear)), trailingFullSwipe = true) {
                                TapRow(
                                    { detail = LessonDetailTarget(timetableID, record.occurrenceID, record.date) },
                                    TallTapRow.semantics { customActions = listOf(CustomAccessibilityAction(remove) { clear(); true }) },
                                ) { RecordLabel(record, timetableID) }
                            }
                        }
                    }
                }
                Section { ButtonRow(l10n("absences.summary.add"), { adding = true }, TallTapRow, icon = "plus.circle.fill", enabled = !model.isReadOnly) }
            }
        }
    }
    Sheet(adding, { adding = false }) { AddMissedLessonSheet(group, timetableID) }
    Sheet(detail, { detail = null }) { LessonDetailView(it) }
}

@Composable
private fun RecordLabel(record: Absence, timetableID: EntityID<Timetable>) {
    val model = appModel
    val lesson = model.resolver(timetableID)?.day(record.date)?.entries?.firstOrNull { it.id == record.occurrenceID }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(model.formatter.contextualDate(record.date, model.today, TimetableFormatter.ContextualDateStyle.abbreviated))
        if (lesson != null) {
            Text(model.formatter.timeRange(lesson.startTime, lesson.endTime), font = Font.subheadline.monospacedDigit(), color = Color.secondary)
            if (lesson.status == ResolvedLesson.Status.cancelled) Text(l10n("absences.detail.cancelledShort"), font = Font.subheadline, color = Color.secondary)
        }
    }
}

/** This course's own allowance; switched on it starts from the inherited one (or 2). */
@Composable
private fun OwnAllowanceSection(subject: Subject, type: LessonType?, settings: AbsenceSettings) {
    val model = appModel
    val own = subject.absenceAllowance(type)
    fun setOwn(value: Int?) {
        val current = model.database?.subjects?.firstOrNull { it.id == subject.id && !it.isDeleted } ?: return
        model.apply(DatabaseMutation.upsert(current.withAbsenceAllowance(value, type)))
    }
    Disabled(model.isReadOnly) {
        Section(footer = l10n("absences.allowance.note")) {
            Toggle(l10n("absences.summary.ownAllowance"), own != null, { on ->
                val inherited = settings.allowance(type, subject.withAbsenceAllowance(null, type)) as? AbsenceAllowance.Limit
                setOwn(if (on) inherited?.count ?: 2 else null)
            }, TallRow)
            if (own != null) AllowanceStepper(l10n("absences.summary.allowance"), own, { setOwn(it ?: 0) }, allowsUnset = false)
        }
    }
}

private class MarkableOccurrence(val lesson: ResolvedLesson, val lessonID: EntityID<Lesson>, val marked: Boolean)

/** The occurrences of [group] on [date] that are marked or can be. */
private fun occurrences(model: AppModel, timetableID: EntityID<Timetable>, group: AbsenceGroup, date: LocalDate): List<MarkableOccurrence> {
    val database = model.database ?: return emptyList()
    return model.resolver(timetableID)?.day(date)?.entries.orEmpty().mapNotNull { entry ->
        val id = (entry.source as? ResolvedLesson.Source.Lesson)?.id ?: return@mapNotNull null
        val stored = database.lessons.firstOrNull { it.id == id && !it.isDeleted } ?: return@mapNotNull null
        if (AbsenceGroup.of(stored.subjectID, stored.lessonType) != group) return@mapNotNull null
        val marked = AbsenceCounter.record(id, date, database) != null
        if (marked || AbsenceRecorder.canMark(entry, model.now)) MarkableOccurrence(entry, id, marked) else null
    }
}

/** Marks lessons of one course on a past day: opens on the latest day that has one to mark. */
@Composable
fun AddMissedLessonSheet(group: AbsenceGroup, timetableID: EntityID<Timetable>) {
    val model = appModel
    val dismiss = LocalDismiss.current
    val earliest = remember {
        val start = model.database?.let { AbsenceCounter.summary(timetableID, it, model.today, model.calendarContext).period.start }
        minOf(start ?: model.today, model.today)
    }
    var date by remember {
        val stop = maxOf(earliest, model.today.adding(days = -366))
        mutableStateOf(generateSequence(model.today) { it.adding(days = -1) }.takeWhile { it >= stop }.firstOrNull { day -> occurrences(model, timetableID, group, day).any { !it.marked } } ?: model.today)
    }
    var selected by remember { mutableStateOf(emptySet<OccurrenceID>()) }
    var rejection by remember { mutableStateOf<AbsenceRecorder.Reason?>(null) }
    val lessons = occurrences(model, timetableID, group, date)

    fun add() {
        val steps = lessons.filter { it.lesson.id in selected && !it.marked }.map { DatabaseMutation.markAbsence(it.lessonID, date, model.calendarContext) }
        if (steps.isEmpty()) return
        val result = model.apply(DatabaseMutation.batch(steps, "absences.addMissed"))
        if (result is ApplyResult.Applied) dismiss() else rejection = result.absenceRejection
    }
    NavigationPage(
        l10n("absences.summary.add"),
        leading = { ToolbarButton(null, l10n("editor.common.cancel"), dismiss) },
        trailing = { ToolbarButton(null, l10n("absences.add.confirm"), ::add, enabled = selected.isNotEmpty() && !model.isReadOnly, bold = true) },
    ) {
        Form {
            Section { DateRow(l10n("absences.add.date"), date, { date = it; selected = emptySet() }, earliest..model.today) }
            Section(l10n("absences.add.lessons")) {
                if (lessons.isEmpty()) Text(l10n("absences.add.none"), color = Color.secondary)
                lessons.forEach { item ->
                    val id = item.lesson.id
                    val on = item.marked || id in selected
                    key(id) {
                        TapRow({ selected = if (id in selected) selected - id else selected + id }, TallTapRow.semantics { this.selected = on }, enabled = !item.marked) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                                    Text(model.formatter.timeRange(item.lesson.startTime, item.lesson.endTime), font = Font.body.monospacedDigit())
                                    if (item.marked) Text(l10n("absences.add.alreadyMarked"), font = Font.subheadline, color = Color.secondary)
                                }
                                Icon(if (on) AppSymbol.completed else AppSymbol.notCompleted, color = if (on) Color.ink else Color.secondary)
                            }
                        }
                    }
                }
            }
        }
    }
    AbsenceRejectionAlert(rejection) { rejection = null }
}
