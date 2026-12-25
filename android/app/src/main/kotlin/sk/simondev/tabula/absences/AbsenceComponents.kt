package sk.simondev.tabula.absences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.logic.state.clearAbsence
import sk.simondev.tabula.logic.state.markAbsence
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult

/** Every change of the absence settings marks them as chosen by the user, so a later change of the school type keeps them. */
internal fun AppModel.updateAbsenceSettings(edit: (AbsenceSettings) -> AbsenceSettings) {
    apply(DatabaseMutation.settings { it.withAbsenceSettings(edit(it.absenceSettings)) })
}

/** Why the last mutation was refused, when it was an absence mark. */
internal val ApplyResult.absenceRejection: AbsenceRecorder.Reason? get() = ((this as? ApplyResult.Failed)?.error as? MutationError.AbsenceRejected)?.reason

/** "Period: Winter semester 2026/27" of a summary. */
internal fun AppModel.absencePeriodFooter(summary: AbsenceSummary, timetableID: EntityID<Timetable>): String {
    val terms = database?.terms.orEmpty().filter { it.timetableID == timetableID }
    return AbsencePresentation.periodFooter(AbsencePresentation.periodName(summary.settings.period, summary.period, terms, renderer), renderer)
}

/** The absence section of the lesson detail: the mark, and the count of its course. Nothing while tracking is off. */
@Composable
fun LessonAbsenceSection(lesson: ResolvedLesson) {
    val model = appModel
    val database = model.database ?: return
    val settings = database.settings.absenceSettings
    val lessonID = (lesson.source as? ResolvedLesson.Source.Lesson)?.id ?: return
    if (!settings.isEnabled) return
    var rejection by remember { mutableStateOf<AbsenceRecorder.Reason?>(null) }

    val marked = AbsenceCounter.record(lessonID, lesson.date, database) != null
    val stored = database.lessons.firstOrNull { it.id == lessonID && !it.isDeleted }
    val group = AbsenceGroup.of(stored?.subjectID ?: lesson.subject.id, if (stored != null) stored.lessonType else lesson.lessonType)
    val summary = remember(database, model.today, model.calendarContext, lesson.timetableID) { AbsenceCounter.summary(lesson.timetableID, database, model.today, model.calendarContext) }
    val subject = database.subjects.firstOrNull { it.id == group.subjectID && !it.isDeleted }
    val tracked = settings.allowance(group.lessonType, subject) != AbsenceAllowance.Untracked
    if (!marked && !tracked) return

    Section(l10n("absences.detail.header"), footerContent = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (marked && lesson.status == ResolvedLesson.Status.cancelled) Text(l10n("absences.detail.cancelledNote"))
            Text(model.absencePeriodFooter(summary, lesson.timetableID))
        }
    }) {
        if (marked || (tracked && AbsenceRecorder.canMark(lesson, model.now))) {
            val date = model.formatter.contextualDate(lesson.date, model.today, TimetableFormatter.ContextualDateStyle.abbreviated)
            Toggle(marked, { on ->
                if (on) rejection = model.apply(DatabaseMutation.markAbsence(lessonID, lesson.date, model.calendarContext)).absenceRejection
                else model.apply(DatabaseMutation.clearAbsence(lessonID, lesson.date))
            }, TallRow, enabled = !model.isReadOnly) { Label(model.renderer.format("absences.detail.mark", lesson.subject.name, date), AppSymbol.absent) }
        }
        if (summary.settings.mode.effective == AbsenceMode.overall) NavigationLink({ AbsencesSettingsView() }) { Text(AbsencePresentation.total(summary.total, model.renderer)) }
        else summary.count(group)?.let { count ->
            NavigationLink({ AbsenceGroupView(group, lesson.timetableID) }, TallTapRow) { AbsenceStatusRow(count.count, count.allowance) }
        }
    }
    AbsenceRejectionAlert(rejection) { rejection = null }
}

@Composable
fun AbsenceRejectionAlert(rejection: AbsenceRecorder.Reason?, onDismiss: () -> Unit) = Alert(
    l10n("absences.error.title"), rejection != null, onDismiss, rejection?.let { l10n(AbsencePresentation.rejectionKey(it)) }, listOf(AlertAction(l10n("absences.error.ok"))),
)

/** One line about a group ("1 of 2 absences used · 1 remaining") with its status symbol, under [title] when given. */
@Composable
fun AbsenceStatusRow(count: Int, allowance: Int?, title: String? = null) {
    val state = AbsenceState.of(count, allowance)
    Column(Modifier.fillMaxWidth().heightIn(min = 44.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp, androidx.compose.ui.Alignment.CenterVertically)) {
        if (title != null) Text(title)
        val font = if (title != null) Font.subheadline else Font.body
        val color = if (title != null) Color.secondary else Color.primary
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // Without a spoken label: the line says "allowance reached" / "1 over".
            AbsencePresentation.symbol(state)?.let { Icon(it, Modifier.alignByBaseline(), font, if (state == AbsenceState.Reached) Color.primary else Color.correction) }
            Text(AbsencePresentation.line(count, allowance, appModel.renderer), Modifier.alignByBaseline(), font.monospacedDigit(), color)
        }
    }
}

/** An allowance (0…999); with [allowsUnset], one step below 0 is "Not set" (null). */
@Composable
fun AllowanceStepper(title: String, value: Int?, onChange: (Int?) -> Unit, allowsUnset: Boolean = true) {
    val lowest = if (allowsUnset) -1 else 0
    val current = value ?: lowest
    val text = value?.let(appModel.formatter::number) ?: l10n("absences.allowance.notSet")
    fun set(next: Int) = onChange(next.takeIf { it >= 0 })
    Stepper({ set(current - 1) }, { set(current + 1) }, TallRow, current > lowest, current < AbsenceSettings.maxAllowance, text) {
        LabeledContent(title) { Text(text, font = Font.body.monospacedDigit(), color = Color.secondary) }
    }
}
