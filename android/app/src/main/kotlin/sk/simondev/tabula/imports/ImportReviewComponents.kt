package sk.simondev.tabula.imports

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.imports.ImportLesson
import sk.simondev.tabula.core.imports.NormalizedRect
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.imports.ImportQuestion
import sk.simondev.tabula.logic.imports.ImportReview
import sk.simondev.tabula.logic.imports.ImportReviewCounts
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.timetable.shared.ViewThatFits
import sk.simondev.tabula.timetable.shared.plainButton
import java.text.NumberFormat

// Parts of the import review screen: counts, questions, the grid, the per-day lists (accessibility text sizes), the "Needs checking" rows and the
// zoomable picture. Uncertain cells have an outline in `changed` PLUS the warning symbol and the reason in TalkBack, so colour is never the only
// signal. User text (subjects, rooms, recognised text) is shown as it is.

// Counts

/** "32 lessons" · "12 subjects" · "3 need checking" (or "All checked", unless a day [isIncomplete]), one row each. */
@Composable
fun ImportCountsRows(counts: ImportReviewCounts, isIncomplete: Boolean) {
    val renderer = appModel.renderer
    Label(renderer.format("import.review.count.lessons", counts.lessons), "square.grid.3x3")
    Label(renderer.format("import.review.count.subjects", counts.subjects), "books.vertical")
    if (counts.needsReview > 0) Label(renderer.format("import.review.count.needsReview", counts.needsReview), AppSymbol.warning, iconColor = Color.changed)
    else if (!isIncomplete) Label(l10n("import.review.count.allChecked"), "checkmark.circle")
}

// Questions

/** The answers beside each other when they fit, else below each other. */
@Composable
private fun Answers(buttons: @Composable () -> Unit) = ViewThatFits(
    Orientation.Horizontal, { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() } },
    { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons() } },
)

/** "Is “Bio” Biology?" with one button per answer; the first answer is the value now in use. */
@Composable
fun ImportQuestionRow(question: ImportQuestion, answer: (String) -> Unit) = Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(10.dp)) {
    val renderer = appModel.renderer
    Text(renderer.string(question.prompt))
    if (question.lessonIDs.size > 1) Text(renderer.format("import.question.appliesTo", question.lessonIDs.size), font = Font.footnote, color = Color.secondary)
    val hints = listOf(l10n("import.question.keep.hint"), l10n("import.question.use.hint"))
    val none = l10n("import.question.none")
    Answers {
        for ((index, option) in question.options.withIndex()) {
            Button(
                { answer(option) }, Modifier.semantics { onClick(hints[minOf(index, 1)], null) }, ButtonStyle.Bordered,
                tint = if (index == 0) Color.secondary else Color.ink,
            ) { AnswerText(option.ifEmpty { none }) }
        }
    }
}

@Composable
private fun AnswerText(text: String) = Box(Modifier.heightIn(min = 32.dp), Alignment.Center) { Text(text, maxLines = 2) }

/** "Which week is A: this week or next week?" for A/B timetables (the parser cannot know); Approve waits for it. */
@Composable
fun ImportWeekAQuestion(answer: Boolean?, onAnswer: (Boolean) -> Unit) = Column(Modifier.padding(vertical = 4.dp), Arrangement.spacedBy(10.dp)) {
    Text(l10n("import.question.weekA"))
    Answers {
        for ((value, key) in listOf(true to "import.question.weekA.this", false to "import.question.weekA.next")) {
            Button({ onAnswer(value) }, Modifier.semantics { selected = answer == value }, ButtonStyle.Bordered, tint = if (answer == value) Color.ink else Color.secondary) {
                Row(Modifier.heightIn(min = 32.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    if (answer == value) Icon("checkmark")
                    Text(l10n(key))
                }
            }
        }
    }
    if (answer == null) Text(l10n("import.question.weekA.footer"), font = Font.footnote, color = Color.secondary)
}

// Grid

private val ImportReview.days: List<Weekday> get() = candidate.days.ifEmpty { lessons.map { it.day }.distinct().sorted() }

/** The day's slots in period order: one per lesson start (with its span) and one per free period. */
private class Slot(val span: Int, val lessons: List<ImportLesson>)

private fun ImportReview.slots(day: Weekday): List<Slot> {
    val lessons = lessons.filter { it.day == day }
    val numbers = periods.map { it.number }
    val result = ArrayList<Slot>()
    var index = 0
    while (index < numbers.size) {
        // Lessons that overlap (groups, calendars) share one slot, so none is hidden behind a longer one.
        val stacked = ArrayList<ImportLesson>()
        var end = index + 1
        var next = index
        while (next < end) {
            val starting = lessons.filter { it.period == numbers[next] }
            stacked += starting
            end = minOf(numbers.size, maxOf(end, next + (starting.maxOfOrNull { it.span } ?: 1)))
            next += 1
        }
        result += Slot(end - index, stacked)
        index = end
    }
    return result
}

/**
 * Days as rows, periods across; a lesson spanning periods spans columns. Cycle-week lessons in one slot stack. Each filled cell is a button that
 * opens the editor; empty slots are quiet and hidden from TalkBack.
 */
@Composable
fun ImportReviewGrid(review: ImportReview, modifier: Modifier = Modifier, edit: (Int) -> Unit) {
    val model = appModel
    val formatter = model.formatter
    val column = scaledMetric(78.dp, FontRole.Footnote)
    val height = scaledMetric(58.dp, FontRole.Footnote)
    val gap = Arrangement.spacedBy(4.dp)
    Column(modifier.horizontalScroll(rememberScrollState()).padding(12.dp), gap) {
        Row(Modifier.clearAndSetSemantics {}, gap, Alignment.CenterVertically) {
            Spacer(Modifier.width(36.dp))
            for (period in review.periods) Column(Modifier.width(column), horizontalAlignment = Alignment.CenterHorizontally) {
                if (!review.candidate.isTimed) Text(formatter.number(period.number), font = Font.footnote.semibold())
                Text(formatter.time(period.start), font = Font.caption2.monospacedDigit(), color = Color.secondary)
            }
        }
        for (day in review.days) Row(horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            Text(formatter.weekdayName(day, TimetableFormatter.WeekdayWidth.abbreviated), Modifier.width(36.dp).clearAndSetSemantics {}, Font.footnote.semibold())
            for (slot in review.slots(day)) {
                val width = column * slot.span + 4.dp * (slot.span - 1)
                if (slot.lessons.isEmpty()) Box(Modifier.size(width, height).background(Color.quaternaryFill, ContinuousShape(8.dp)))
                else Column(Modifier.size(width, height * slot.lessons.size), Arrangement.spacedBy(2.dp)) {
                    for (lesson in slot.lessons) ImportCell(lesson, Modifier.weight(1f)) { edit(lesson.id) }
                }
            }
        }
    }
}

/** One lesson inside a grid cell: subject (two lines at most), room at the bottom right. */
@Composable
private fun ImportCell(lesson: ImportLesson, modifier: Modifier, onClick: () -> Unit) {
    val model = appModel
    val shape = ContinuousShape(8.dp)
    Column(
        modifier.fillMaxWidth()
            .plainButton(ImportA11y.label(lesson, model.renderer, model.formatter), null, ImportA11y.reasons(lesson, model.renderer).ifEmpty { null }, onClick = onClick)
            // Lessons carry a light ink tint so they stand out from the quiet grey free slots in light and dark.
            .background(Color.ink.copy(alpha = .12f), shape)
            .border(if (lesson.needsReview) 2.dp else 1.dp, if (lesson.needsReview) Color.changed else Color.separator, shape).padding(6.dp),
    ) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(lesson.subject, Modifier.weight(1f), Font.footnote.semibold(), maxLines = 2, minScale = .8f, hyphenates = true)
            if (lesson.needsReview) Icon(AppSymbol.warning, font = Font.caption2.bold(), color = Color.changed)
        }
        lesson.room?.let { Text(it, Modifier.fillMaxWidth(), Font.caption2, Color.secondary, TextAlign.End, maxLines = 1) }
    }
}

// Accessibility text sizes: a list per day

@Composable
fun ImportDayLists(review: ImportReview, edit: (Int) -> Unit) {
    val formatter = appModel.formatter
    for (day in review.days) {
        val lessons = review.lessons.filter { it.day == day }.sortedBy { it.period }
        if (lessons.isNotEmpty()) Section(header = formatter.weekdayName(day)) {
            for (lesson in lessons) TapRow({ edit(lesson.id) }) { ImportFlaggedRow(lesson) }
        }
    }
}

/** A lesson as a row (Needs checking, per-day lists). */
@Composable
fun ImportFlaggedRow(lesson: ImportLesson) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    val model = appModel
    Text(ImportA11y.position(lesson, model.renderer, model.formatter), font = Font.footnote, color = Color.secondary)
    Text(lesson.subject, font = Font.body.semibold())
    for (value in listOfNotNull(lesson.room, lesson.teacher)) Text(value, font = Font.subheadline, color = Color.secondary)
    if (lesson.needsReview) for (reason in lesson.reasons.sorted()) Label(l10n(reason.l10nKey), AppSymbol.warning, font = Font.footnote, iconColor = Color.changed)
}

/** TalkBack text of an imported lesson. */
object ImportA11y {
    /** "Monday, period 3" (or "Monday, periods 3–4"). */
    fun position(lesson: ImportLesson, renderer: LocalizedTextRenderer, formatter: TimetableFormatter): String {
        val day = formatter.weekdayName(lesson.day)
        val times = lesson.times
        return when {
            times != null -> renderer.joined(listOf(day, formatter.timeRange(times.start, times.end)))
            lesson.span > 1 -> renderer.format("import.cell.positionSpan", day, lesson.period, lesson.period + lesson.span - 1)
            else -> renderer.format("import.cell.position", day, lesson.period)
        }
    }

    /** "Monday, period 3, Mathematics, 204, Needs checking". */
    fun label(lesson: ImportLesson, renderer: LocalizedTextRenderer, formatter: TimetableFormatter): String = renderer.joined(listOfNotNull(
        position(lesson, renderer, formatter), lesson.subject, lesson.room, lesson.teacher,
        if (lesson.needsReview) renderer.string("import.cell.needsChecking") else null,
    ))

    /** The reasons, one sentence each (empty when nothing needs checking). */
    fun reasons(lesson: ImportLesson, renderer: LocalizedTextRenderer): String =
        if (lesson.needsReview) lesson.reasons.sorted().joinToString(" ") { renderer.string(it.l10nKey) } else ""
}

// Zoomable picture

private const val maxZoom = 5f

/** The picture, fitted, with pinch / double-tap / TalkBack zoom (1×–5×) and the uncertain cells outlined. */
@Composable
fun ZoomableImportImage(image: Bitmap, highlights: List<NormalizedRect>, modifier: Modifier = Modifier) = BoxWithConstraints(
    modifier.fillMaxSize().background(if (LocalTraits.current.isDark) Surface.card else Surface.page).clipToBounds(),
) {
    val density = LocalDensity.current
    val area = Offset(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
    val factor = minOf(area.x / image.width, area.y / image.height)
    val fitted = Offset(image.width * factor, image.height * factor)
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) } // of the picture's centre from the middle
    fun set(newZoom: Float, move: Offset) {
        zoom = newZoom.coerceIn(1f, maxZoom)
        val reach = Offset(maxOf(0f, fitted.x * zoom - area.x) / 2, maxOf(0f, fitted.y * zoom - area.y) / 2)
        offset = Offset(move.x.coerceIn(-reach.x, reach.x), move.y.coerceIn(-reach.y, reach.y))
    }
    var isPinching by remember { mutableStateOf(false) }
    val animation = if (isPinching || LocalTraits.current.reduceMotion) snap<Float>() else spring(stiffness = 400f)
    val scale by animateFloatAsState(zoom, animation)
    val x by animateFloatAsState(offset.x, animation)
    val y by animateFloatAsState(offset.y, animation)
    val percent = NumberFormat.getPercentInstance(appModel.formatter.locale).format(zoom)
    val label = l10n("import.image.a11y")
    val size = with(density) { fitted.x.toDp() to fitted.y.toDp() }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(image, area) {
                detectTransformGestures { centroid, pan, change, _ ->
                    isPinching = true
                    val next = (zoom * change).coerceIn(1f, maxZoom)
                    // The point between the fingers stays under them.
                    val focus = centroid - area / 2f
                    set(next, focus - (focus - offset) * (next / zoom) + pan)
                }
            }
            .pointerInput(image, area) {
                detectTapGestures(onDoubleTap = {
                    isPinching = false
                    if (zoom > 1f) set(1f, Offset.Zero) else set(2.5f, (area / 2f - it) * 1.5f)
                })
            }
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = percent
                progressBarRangeInfo = ProgressBarRangeInfo(zoom, 1f..maxZoom)
                setProgress { set(it, offset); true }
            },
        Alignment.Center,
    ) {
        Box(Modifier.requiredSize(size.first, size.second).graphicsLayer { scaleX = scale; scaleY = scale; translationX = x; translationY = y }) {
            Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            val line: Dp = 2.dp / scale
            for (box in highlights) {
                Box(
                    Modifier.offset(size.first * box.x.toFloat(), size.second * box.y.toFloat()).size(size.first * box.width.toFloat(), size.second * box.height.toFloat())
                        .background(Color.changed.copy(alpha = .12f)).border(line, Color.changed, ContinuousShape(3.dp / scale)),
                )
            }
        }
    }
}
