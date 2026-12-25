package sk.simondev.tabula.editors

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.TimetableFormatter

/** One toggle per weekday in the user's week order. On = filled, off = outlined (shape, not colour alone). */
@Composable
fun WeekdayChips(days: List<Weekday>, isOn: (Weekday) -> Boolean, setOn: (Weekday, Boolean) -> Unit) {
    val formatter = appModel.formatter
    @Composable
    fun Chip(day: Weekday, modifier: Modifier) {
        val on = isOn(day)
        val name = formatter.weekdayName(day)
        Box(
            modifier.heightIn(min = 44.dp).toggleable(on, null, null, LocalEnabled.current, Role.Switch) { setOn(day, it) }
                .semantics { contentDescription = name }
                .background(if (on) Color.ink else Color.Transparent, CapsuleShape).border(1.dp, if (on) Color.ink else Color.secondary, CapsuleShape)
                .padding(horizontal = 4.dp),
            Alignment.Center,
        ) {
            // Abbreviated at every size: the full name would truncate.
            Text(formatter.weekdayName(day, TimetableFormatter.WeekdayWidth.abbreviated), font = Font.subheadline.semibold(), color = if (on) Color.onInk else Color.primary, maxLines = 1, minScale = .75f)
        }
    }
    val padding = Modifier.padding(vertical = 4.dp)
    if (AdaptiveLayout.isStacked) AdaptiveGrid(140.dp, padding) { days.forEach { Chip(it, Modifier) } }
    else BoxWithConstraints(padding) {
        // One row only while every chip keeps its 44dp target, else four columns.
        if (maxWidth >= 44.dp * days.size + 6.dp * (days.size - 1)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { days.forEach { Chip(it, Modifier.weight(1f)) } }
        else AdaptiveGrid((maxWidth - 18.dp) / 4, spacing = 6.dp) { days.forEach { Chip(it, Modifier) } }
    }
}
