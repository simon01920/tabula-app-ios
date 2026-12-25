package sk.simondev.tabula.exams

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.design.Font
import sk.simondev.tabula.design.Icon
import sk.simondev.tabula.design.scaledMetric
import sk.simondev.tabula.design.secondary
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.SubjectBadge

/** The subject's badge, or the exam symbol for an exam without a subject. */
@Composable
fun ExamBadge(subject: SubjectSummary?, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    val side = minOf(scaledMetric(size), size * 1.6f)
    if (subject != null) SubjectBadge(subject, modifier, side)
    else Box(modifier.size(side), Alignment.Center) { Icon(AppSymbol.exam, font = Font.system(side * .5f), color = Color.secondary) }
}
