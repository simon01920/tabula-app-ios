package sk.simondev.tabula.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.FieldVisibility
import sk.simondev.tabula.core.model.LessonField
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.LessonBadges
import sk.simondev.tabula.logic.components.LessonFieldLines
import sk.simondev.tabula.logic.components.LessonStatusBadgeModel
import sk.simondev.tabula.logic.components.TodayHeroText
import sk.simondev.tabula.logic.components.TodayState
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.LessonFieldLinesView
import sk.simondev.tabula.timetable.shared.LessonStatusBadge
import sk.simondev.tabula.timetable.shared.LessonWorkBadgeRow
import sk.simondev.tabula.timetable.shared.LocalLessonWork
import java.time.Duration
import java.time.Instant

/** The first card of Today: the lesson now, the next one, or what the free day is. One TalkBack sentence. */
@Composable
fun TodayHeroView(state: TodayState, now: Instant, visibility: FieldVisibility, modifier: Modifier = Modifier) {
    val model = appModel
    val text = TodayHeroText(model.renderer, visibility)
    val work = LocalLessonWork.current
    val header = state.header
    val bring = TodayHeroText.bringItems(state, visibility)
    val shown = (header as? TodayState.Header.Current)?.lesson ?: (header as? TodayState.Header.Upcoming)?.lesson
    val absent = if (shown != null && work.badges(shown.id)?.isAbsent == true) l10n("a11y.lesson.absent") else null
    val label = text.accessibilityLabel(state, now, bring)
    Column(
        modifier.clearAndSetSemantics { contentDescription = label; if (absent != null) stateDescription = absent }.fillMaxWidth().padding(vertical = 6.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        when (header) {
            is TodayState.Header.Current -> LessonHero(header.lesson, header.next, state, now, text)
            is TodayState.Header.Upcoming -> UpcomingHero(header, state, now, text)
            else -> DayOffHero(state, text)
        }
        text.bring(bring)?.let { Label(it, AppSymbol.bringList, font = TypeScale.detail, iconColor = Color.primary) }
    }
}

@Composable
private fun LessonHero(lesson: ResolvedLesson, next: ResolvedLesson?, state: TodayState, now: Instant, text: TodayHeroText) {
    AdaptiveStack(spacing = 10.dp) {
        NowMarker()
        Text(text.until(lesson.endTime), font = Font.subheadline.timeStyle())
    }
    HeroTitle(lesson)
    Places(lesson, text.visibility, includesTeacher = !AdaptiveLayout.isStacked)
    StatusBadge(lesson, state)
    val total = maxOf(1f, Duration.between(lesson.start, lesson.end).toMillis() / 1000f)
    ProgressBar(Duration.between(lesson.start, now).toMillis() / 1000f / total)
    Text(text.left(until = lesson.end, now = now), font = TypeScale.detail.countdownStyle())
    if (next != null) {
        Divider()
        NextLine(next, "today.header.next", state, text)
    }
}

@Composable
private fun UpcomingHero(header: TodayState.Header.Upcoming, state: TodayState, now: Instant, text: TodayHeroText) {
    val lesson = header.lesson
    AdaptiveStack(spacing = 8.dp) {
        Text(l10n(if (header.isFirstOfDay) "today.header.first" else "today.header.next"), font = Font.subheadline.semibold(), color = Color.secondary)
        Text(text.startsIn(lesson.start, now), font = Font.subheadline.countdownStyle())
    }
    HeroTitle(lesson)
    Places(lesson, text.visibility, includesTeacher = false)
    Text(appModel.formatter.timeRange(lesson.startTime, lesson.endTime), font = TypeScale.detail.timeStyle())
    StatusBadge(lesson, state)
}

@Composable
private fun DayOffHero(state: TodayState, text: TodayHeroText) {
    val status = text.dayOff(state.header, state.holidayEnd, state.date)
    AdaptiveStack(horizontalAlignment = Alignment.Top, spacing = 12.dp) {
        ScaledIcon(status.symbolName, base = 26.dp, maximum = 40.dp, color = Color.ink)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(status.title, font = Font.title3.semibold())
            status.detail?.let { Text(it, font = Font.subheadline) }
        }
    }
    Divider()
    val next = state.header.next
    if (next != null) NextLine(next, "today.header.nextLesson", state, text)
    else Text(l10n("today.header.nothingAhead"), font = Font.subheadline, color = Color.secondary)
}

@Composable
private fun HeroTitle(lesson: ResolvedLesson) =
    Text(lesson.subject.name, font = TypeScale.currentLesson, strikethrough = lesson.status == ResolvedLesson.Status.cancelled)

/** Room and building (and the teacher at ordinary sizes). */
@Composable
private fun Places(lesson: ResolvedLesson, visibility: FieldVisibility, includesTeacher: Boolean) = LessonFieldLinesView(
    LessonFieldLines.make(lesson, visibility, setOfNotNull(LessonField.room, LessonField.building, LessonField.teacher.takeIf { includesTeacher })), TypeScale.detail, inList = true,
)

@Composable
private fun StatusBadge(lesson: ResolvedLesson, state: TodayState) {
    LessonStatusBadgeModel.make(lesson.status, state.reasonsByOccurrence[lesson.id].orEmpty())?.let { LessonStatusBadge(it, inList = true) }
    if (LocalLessonWork.current.badges(lesson.id)?.isAbsent == true) LessonWorkBadgeRow(LessonBadges(openTasks = 0, hasExam = false, isAbsent = true), inList = true)
}

/** "Next   10:55 · Biology · 214", stacked at accessibility sizes. */
@Composable
private fun NextLine(lesson: ResolvedLesson, captionKey: String, state: TodayState, text: TodayHeroText) = AdaptiveStack(horizontalAlignment = Alignment.Top, spacing = 8.dp) {
    Text(l10n(captionKey), font = Font.subheadline.semibold(), color = Color.secondary)
    Text(text.line(lesson, state.date), font = Font.subheadline.monospacedDigit())
}
