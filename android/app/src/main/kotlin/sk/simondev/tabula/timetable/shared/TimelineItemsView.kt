package sk.simondev.tabula.timetable.shared

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.DaySchedule
import sk.simondev.tabula.core.model.Density
import sk.simondev.tabula.core.model.FieldVisibility
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.TodayItem
import sk.simondev.tabula.logic.theme.AppSymbol
import java.util.Locale

/** The lessons and gaps of a day, one below the other. Children of the caller's column. */
@Composable
fun TimelineItemsView(
    items: List<TodayItem>, visibility: FieldVisibility, onOpen: (ResolvedLesson) -> Unit,
    size: LessonTileSize = LessonTileSize.regular, density: Density = Density.comfortable,
) = items.forEach { item ->
    when (item) {
        is TodayItem.Lesson -> LessonTileView(item.lesson, item.reasons, visibility, { onOpen(item.lesson) }, item.timing, size, density)
        is TodayItem.Gap -> GapSeparatorView(item)
    }
}

/** "Break · 10 min" between two lines. */
@Composable
fun GapSeparatorView(gap: TodayItem.Gap) {
    val model = appModel
    val (key, symbol) = when (gap.kind) {
        TodayItem.GapKind.lunch -> "today.gap.lunch" to "fork.knife"
        TodayItem.GapKind.freePeriod -> "today.gap.free" to "cup.and.heat.waves"
        TodayItem.GapKind.breakTime -> "today.gap.break" to "figure.walk"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(1.dp).background(Color.secondary.copy(alpha = .18f)))
        Styled(color = Color.secondary) { TitleAndIconLabel(model.renderer.format(key, duration(gap.gapMinutes, model.formatter.locale)), symbol, font = Font.footnote) }
        Box(Modifier.weight(1f).height(1.dp).background(Color.secondary.copy(alpha = .18f)))
    }
}

/** "10 min", "1 hr, 5 min". */
private fun duration(minutes: Int, locale: Locale): String {
    val parts = listOf(Measure(minutes / 60, MeasureUnit.HOUR), Measure(minutes % 60, MeasureUnit.MINUTE)).filter { it.number.toInt() != 0 }
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.SHORT).formatMeasures(*parts.ifEmpty { listOf(Measure(0, MeasureUnit.MINUTE)) }.toTypedArray())
}

/** A day without lessons: holiday (its name), cancelled, or nothing planned. */
@Composable
fun DayEmptyView(schedule: DaySchedule) {
    val model = appModel
    val holiday = schedule.activeBreakID?.let { id -> model.database?.breaks?.firstOrNull { it.id == id }?.name?.trim()?.ifEmpty { null } }
    val (key, symbol) = when {
        schedule.activeBreakID != null -> "timetable.day.holiday" to AppSymbol.holiday.rawValue
        schedule.cancellingOverrideID != null -> "timetable.day.cancelled" to AppSymbol.cancelled.rawValue
        else -> "timetable.day.noLessons" to "moon.zzz"
    }
    ContentUnavailableView(holiday ?: l10n(key), symbol, description = model.formatter.contextualDate(schedule.date, model.today))
}
