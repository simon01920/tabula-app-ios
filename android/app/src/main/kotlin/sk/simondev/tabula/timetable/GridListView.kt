package sk.simondev.tabula.timetable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.PeriodKind
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.core.schedule.GridLayout
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.GridListItem
import sk.simondev.tabula.logic.components.GridPresentation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.LessonRowView
import sk.simondev.tabula.timetable.shared.lessonRowLabel
import sk.simondev.tabula.timetable.shared.mediumScale

/** The week as a list, one section per day: accessibility text sizes and very narrow screens. */
@Composable
fun GridListView(content: GridContent) = Box(Modifier.fillMaxSize().background(Surface.page)) {
    val layout = content.layout
    // The list starts under the title already.
    val safe = LocalSafeArea.current
    androidx.compose.runtime.CompositionLocalProvider(LocalSafeArea provides safe.copy(top = 0.dp)) {
        GroupedList {
            GridPresentation.listSections(layout).forEach { section ->
                val column = section.column
                section(key = column.index, headerContent = { DayHeader(content, column) }) {
                    if (section.items.isEmpty()) {
                        val (key, symbol) = when {
                            column.activeBreakID != null -> "timetable.day.holiday" to AppSymbol.holiday.rawValue
                            column.cancellingOverrideID != null -> "timetable.day.cancelled" to AppSymbol.cancelled.rawValue
                            else -> "timetable.day.noLessons" to "moon.zzz"
                        }
                        Label(l10n(key), symbol, color = Color.secondary)
                    }
                    section.items.forEach { item ->
                        when (item) {
                            is GridListItem.Lesson -> LessonRow(content, item.cell.entry, item.cell.isInConflict)
                            is GridListItem.Free -> FreeRow(content, item, column)
                            is GridListItem.BreakRow -> {
                                val lunch = item.row.kind == PeriodKind.lunch
                                Label(l10n(if (lunch) "timetable.list.lunch" else "timetable.list.break"), if (lunch) "fork.knife" else "cup.and.saucer", font = Font.footnote, color = Color.secondary)
                            }
                        }
                    }
                    GridPresentation.unplaced(layout, column).forEach { LessonRow(content, it, false) }
                }
            }
        }
    }
}

@Composable
private fun LessonRow(content: GridContent, lesson: ResolvedLesson, isInConflict: Boolean) {
    val reasons = content.reasons(lesson)
    val current = content.isCurrent(lesson)
    val label = lessonRowLabel(lesson, reasons, content.visibility)
    val hint = l10n("timetable.a11y.openHint"); val inProgress = l10n("today.a11y.inProgress")
    TapRow({ content.onOpen(lesson) }, Modifier.clearAndSetSemantics {
        contentDescription = label; role = Role.Button; if (current) stateDescription = inProgress; onClick(hint) { content.onOpen(lesson); true }
    }) { LessonRowView(lesson, reasons, content.visibility, isInConflict, current) }
}

@Composable
private fun FreeRow(content: GridContent, item: GridListItem.Free, column: GridLayout.Column) {
    val model = appModel
    val label = GridPresentation.freeSlotAccessibilityLabel(column, item.row, model.renderer)
    val hint = l10n("timetable.a11y.addHint")
    val add = { content.add(item.column, item.row.index) }
    TapRow(add, Modifier.clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick(hint) { add(); true } }) {
        Row(Modifier.heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon("plus.circle", font = Font.title3, color = Color.ink, scale = mediumScale)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(l10n("timetable.list.free"))
                Text(model.formatter.timeRange(item.row.start, item.row.end), font = Font.subheadline.monospacedDigit(), color = Color.secondary)
            }
        }
    }
}

@Composable
private fun DayHeader(content: GridContent, column: GridLayout.Column) {
    val model = appModel
    val day = content.strip.days.firstOrNull { it.date == column.date }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(model.formatter.contextualDate(column.date, model.today))
        if (day?.isToday == true) Chip(l10n("timetable.list.todayTag"), font = Font.caption.bold(), color = Color.onInk, fill = Color.ink)
        day?.cycleDay?.let { Text(it.text(model.renderer)) }
    }
}
