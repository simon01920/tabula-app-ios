package sk.simondev.tabula.exams

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.completeExam
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.timetable.shared.SubjectBadge

// Building blocks of the Exams tab: the featured next-exam card, the list row, the exam-period banner and the shared helpers.
// The title comes first, then the date, then the relative time; beyond 14 days only the date shows. Urgency is never
// colour-only (icon + "Today"/"Tomorrow"/"in 3 days" text); emphasis uses ink, red is reserved for overdue, cancelled and
// destructive. Every row and card is one TalkBack element with a one-sentence label.

/** Emphasis colour of the card border / icon: neutral far away, ink from "this week" on. */
val ExamUrgency.tint: Color
    @Composable @ReadOnlyComposable get() = if (this == ExamUrgency.later || this == ExamUrgency.past) Color.secondary else Color.ink

/** What the done / not done actions do. */
object ExamActions {
    /** "I've Taken This Exam" and "Move to History" both complete the exam. */
    fun markDone(id: EntityID<Exam>, model: AppModel) {
        model.apply(DatabaseMutation.completeExam(id, model.now))
    }

    fun reopen(id: EntityID<Exam>, model: AppModel) {
        val exam = model.database?.exams?.firstOrNull { it.id == id && !it.isDeleted } ?: return
        model.apply(DatabaseMutation.upsert(exam.copy(completedAt = null)))
    }

    /** The action an uncompleted exam offers today (name and place depend on the exam date). */
    fun completion(of: Exam, model: AppModel): ExamCompletionAction = ExamCompletionAction.of(of.date, model.today)
}

/** The subject's badge, or the exam symbol for an exam without a subject. */
@Composable
fun ExamBadge(subject: SubjectSummary?, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val side = minOf(scaledMetric(size), size * 1.6f)
    if (subject != null) SubjectBadge(subject, modifier, side)
    else Box(modifier.size(side), Alignment.Center) { Icon(AppSymbol.exam, font = Font.system(side * .5f), color = Color.secondary) }
}

/** Date, relative time, time and place lines shared by the card and the row (date first, then the relative time). */
@Composable
private fun ExamFactLines(row: ExamRow, facts: ExamFacts, texts: ExamTexts) {
    // A plain relative time shares the date's line ("Thu, Oct 22 · in 9 days").
    val plainRelative = !row.exam.isCompleted && row.showsRelativeTime && row.urgency.emphasisSymbolName == null
    Label(
        if (plainRelative) l10n("today.exam.when", texts.date(row.exam.date), texts.`when`(row.`when`)) else texts.date(row.exam.date),
        AppSymbol.date,
    )
    if (!plainRelative) {
        // "Completed", or the relative time within two weeks (a symbol only for imminent exams: one calendar icon per card).
        val emphasis = row.urgency.emphasisSymbolName
        if (row.exam.isCompleted) Label(l10n("exams.status.done"), AppSymbol.completed)
        else if (row.showsRelativeTime && emphasis != null) {
            Label(icon = { Icon(emphasis, color = row.urgency.tint) }) { Text(texts.`when`(row.`when`), font = LocalFont.current.semibold()) }
        }
    }
    texts.time(row.exam)?.let { Label(it, AppSymbol.time) }
    texts.location(facts)?.let { Label(it, AppSymbol.room) }
    texts.topicsPreview(facts.topics)?.let { Label(it, AppSymbol.topics) }
}

/** "Subject · Type" line. */
@Composable
private fun ExamSubtitle(row: ExamRow, texts: ExamTexts, font: androidx.compose.ui.text.TextStyle = LocalFont.current) {
    val kind = texts.kind(row.exam.kind)
    val subject = row.subject
    Text(if (subject != null) l10n("exams.subtitle", subject.name, kind) else kind, font = font, color = Color.secondary)
}

/**
 * The next exam: title and subject first, then date, relative time, time and place, and a topics preview. Emphasis escalates as
 * the exam nears (ink fill and border from "this week" on). The card is one control with the chevron inside it.
 */
@Composable
fun ExamFeaturedCard(row: ExamRow, facts: ExamFacts, texts: ExamTexts) {
    val tint = row.urgency.tint
    val emphasised = row.urgency == ExamUrgency.today || row.urgency == ExamUrgency.tomorrow || row.urgency == ExamUrgency.soon
    val shape = ContinuousShape(22.dp)
    val spoken = texts.accessibilityLabel(row, facts)
    Row(
        Modifier.fillMaxWidth().background(tint.copy(alpha = if (emphasised) .16f else .08f), shape)
            .border(if (emphasised) 2.5.dp else 1.dp, tint.copy(alpha = if (emphasised) 1f else .35f), shape)
            .padding(16.dp).clearAndSetSemantics { contentDescription = spoken },
        Arrangement.spacedBy(8.dp), Alignment.Top,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
            AdaptiveStack(horizontalAlignment = Alignment.Top, spacing = 12.dp) {
                ExamBadge(row.subject, size = 44.dp)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(row.exam.title, font = Font.title3.semibold())
                    ExamSubtitle(row, texts)
                }
            }
            Styled(Font.subheadline, Color.secondary) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { ExamFactLines(row, facts, texts) }
            }
            row.periodName?.let { Text(l10n("exams.period.in", it), font = Font.footnote, color = Color.secondary) }
        }
        Icon("chevron.forward", Modifier.padding(top = 6.dp), Font.footnote.semibold(), Color.tertiary)
    }
}

/** One exam in a list: badge, title, subject · type, then date, relative time, time and place, topics. */
@Composable
fun ExamRowView(row: ExamRow, facts: ExamFacts, texts: ExamTexts) {
    val spoken = texts.accessibilityLabel(row, facts)
    Box(Modifier.padding(vertical = 4.dp).heightIn(min = 44.dp).clearAndSetSemantics { contentDescription = spoken }) {
        AdaptiveStack(horizontalAlignment = Alignment.Top, spacing = 12.dp) {
            ExamBadge(row.subject, size = 36.dp)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.exam.title, font = Font.headline)
                ExamSubtitle(row, texts, Font.subheadline)
                Styled(Font.footnote, Color.secondary) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { ExamFactLines(row, facts, texts) }
                }
            }
        }
    }
}

/** Header of an exam period as a banner: name, "In progress" while today lies inside it, date range and count. */
@Composable
fun ExamPeriodHeader(section: ExamPeriodSection, texts: ExamTexts) {
    val shape = ContinuousShape(12.dp)
    Column(
        // As wide as the cards below it (a header is otherwise inset to the row text).
        Modifier.layout { measurable, constraints ->
            val extra = 20.dp.roundToPx()
            val width = constraints.maxWidth + 2 * extra
            val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
            layout(constraints.maxWidth, placeable.height) { placeable.place(-extra, 0) }
        }.padding(bottom = 4.dp).background(Color.ink.copy(alpha = .08f), shape)
            .border(1.dp, Color.ink.copy(alpha = .35f), shape).padding(12.dp).semantics(mergeDescendants = true) { heading() },
        Arrangement.spacedBy(4.dp),
    ) {
        AdaptiveStack(horizontalAlignment = Alignment.CenterVertically, spacing = 8.dp) {
            Text(texts.periodTitle(section), font = Font.headline, color = Color.primary)
            if (section.isCurrent) Text(
                l10n("exams.period.current"), Modifier.border(1.dp, Color.ink, CapsuleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                Font.caption.semibold(), Color.primary,
            )
        }
        Styled(Font.subheadline, Color.secondary) {
            AdaptiveStack(horizontalAlignment = Alignment.CenterVertically, spacing = 12.dp) {
                Text(texts.periodRange(section.range))
                Text(texts.periodCount(section))
            }
        }
    }
}
