package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.WeekStripDay
import sk.simondev.tabula.logic.components.WeekStripModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.timetable.shared.ViewThatFits

/** The days of the shown week as buttons (day and tiles views). */
@Composable
fun WeekDayStrip(strip: WeekStripModel, modifier: Modifier = Modifier, onSelect: (LocalDate) -> Unit) = Row(modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
    val haptics = rememberHaptics()
    strip.days.forEach { day ->
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        val label = WeekStripModel.accessibilityLabel(day, appModel.renderer)
        Box(
            Modifier.weight(1f).heightIn(min = 44.dp).selectable(day.isSelected, source, null, role = Role.Tab) { haptics.selection(); onSelect(day.date) }.semantics { contentDescription = label }.alpha(if (pressed) .5f else 1f),
            Alignment.Center,
        ) { DayColumnHeader(day, showsSelection = true) }
    }
}

/** Weekday, date (today on an ink circle), a mark for a day with changes, the cycle day. */
@Composable
fun DayColumnHeader(day: WeekStripDay, modifier: Modifier = Modifier, showsSelection: Boolean = false) {
    val model = appModel
    val selected = showsSelection && day.isSelected
    // In the strip the button around it has the sentence.
    val label = if (showsSelection) null else WeekStripModel.accessibilityLabel(day, model.renderer)
    val fill = if (selected) Color.secondary.copy(alpha = .1f) else if (!showsSelection && day.isToday) Color.ink.copy(alpha = .12f) else Color.Transparent
    Column(
        modifier.clearAndSetSemantics { if (label != null) contentDescription = label }.background(fill, ContinuousShape(12.dp)).padding(vertical = 4.dp),
        Arrangement.spacedBy(3.dp), Alignment.CenterHorizontally,
    ) {
        Text(
            model.formatter.weekdayName(day.date.weekday, TimetableFormatter.WeekdayWidth.abbreviated).uppercase(model.formatter.locale),
            font = Font.caption2.semibold(), color = if (selected || day.isToday) Color.primary else Color.secondary, maxLines = 1, minScale = .6f,
        )
        val circle = scaledMetric(30.dp)
        Box(Modifier.defaultMinSize(circle, circle).background(if (day.isToday) Color.ink else Color.Transparent, CapsuleShape), Alignment.Center) {
            Text(day.date.day.toString(), font = Font.callout.monospacedDigit().let { if (day.isToday || selected) it.bold() else it }, color = if (day.isToday) Color.onInk else Color.primary, maxLines = 1)
        }
        // A slot of fixed height keeps the headers aligned; the TalkBack sentence says the same.
        val mark = scaledMetric(11.dp, FontRole.Caption2)
        Box(Modifier.height(mark), Alignment.Center) { if (day.hasChanges) Icon("exclamationmark.circle", font = Font.system(mark).semibold(), color = Color.secondary) }
        day.cycleDay?.let { Text(it.text(model.renderer), font = Font.caption2, color = Color.secondary, maxLines = 1, minScale = .6f) }
    }
}

/** Previous day · date · next day, for accessibility text sizes. */
@Composable
fun DayPagerHeader(date: LocalDate, onPrevious: () -> Unit, onNext: () -> Unit, modifier: Modifier = Modifier, onPick: (LocalDate) -> Unit) {
    val previous = @Composable { IconButton("chevron.backward", l10n("timetable.day.previous"), onPrevious, font = Font.body.semibold()) }
    val next = @Composable { IconButton("chevron.forward", l10n("timetable.day.next"), onNext, font = Font.body.semibold()) }
    val first = appModel.calendarContext.firstWeekday
    val picker = @Composable { DatePicker(l10n("timetable.day.pick"), date, onPick, first, showsLabel = false) }
    ViewThatFits(
        Orientation.Horizontal,
        { Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { previous(); picker(); next() } },
        {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                picker()
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { previous(); next() }
            }
        },
        modifier = modifier,
    )
}
