package sk.simondev.tabula.imports

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.imports.NormalizedRect
import sk.simondev.tabula.core.model.RotationScheme
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.model.WeekCycle
import sk.simondev.tabula.core.model.WeekCycleAnchor
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.imports.ImportReview
import sk.simondev.tabula.logic.sharing.ShareImportSummary
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.sharing.ResolvedShare
import sk.simondev.tabula.sharing.ShareImportPreview

private enum class Pane { image, timetable }

/**
 * The review of the photo import: Image / Timetable (side by side in a wide window) over the [ImportReview] of [flow].
 *   Image      the picture, zoomable, uncertain cells outlined
 *   Timetable  name · counts · notices · Questions (one-tap answers) · the grid (a list per day at accessibility text sizes) · "Needs checking" ·
 *              the bell schedule
 * Tap a lesson → [ImportLessonEditor]. Approve builds the payload and pushes the share import preview; nothing is saved before that. [onFinish]:
 * the import was saved (true).
 */
@Composable
fun ImportReviewScreen(flow: PhotoImportModel, profile: UserProfile?, cancel: @Composable () -> Unit, onFinish: (Boolean) -> Unit) {
    val model = appModel
    val review = flow.review ?: return
    var pane by remember { mutableStateOf(Pane.timetable) }
    var editing by remember { mutableStateOf<Int?>(null) }
    var resolved by remember { mutableStateOf<ResolvedShare?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val bellScheduleName = l10n("import.review.bellScheduleName")
    val needsWeekA = review.candidate.weekCycleLength != null && flow.weekAIsThisWeek == null

    fun approve() {
        if (needsWeekA) return
        try {
            var payload = review.approve(bellScheduleName)
            // A/B weeks: the core anchors them on ISO-week parity; the user's answer pins week A to a real week.
            val length = review.candidate.weekCycleLength
            val thisWeek = flow.weekAIsThisWeek
            if (length != null && thisWeek != null) {
                val anchor = WeekCycleAnchor.ReferenceWeek(model.today.adding(days = if (thisWeek) 0 else 7), cycleWeek = 1)
                payload = payload.copy(timetable = payload.timetable.copy(rotation = RotationScheme.WeekCycle(WeekCycle(length, anchor))))
            }
            resolved = ResolvedShare(payload, ShareImportSummary.of(payload, model.calendarContext))
        } catch (error: ShareError) {
            problem = model.renderer.string(error.text)
        }
    }

    NavigationPage(l10n("import.review.title"), leading = cancel, background = Color.systemBackground, bottomBar = {
        Button(
            ::approve, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 50.dp), ButtonStyle.BorderedProminent,
            enabled = review.lessons.isNotEmpty() && review.timetableName.isNotBlank() && !needsWeekA && !model.isReadOnly,
        ) { Text(l10n("import.review.approve")) }
    }) {
        val safe = LocalSafeArea.current
        val edit = { id: Int -> editing = id }
        BoxWithConstraints(Modifier.padding(top = safe.top)) {
            val isWide = maxWidth >= 600.dp
            CompositionLocalProvider(LocalSafeArea provides safe.copy(top = 0.dp)) {
                val image: @Composable () -> Unit = { ImagePane(flow, review) }
                if (isWide) Row {
                    Box(Modifier.weight(1f)) { image() }
                    Box(Modifier.width(1.dp).fillMaxHeight().background(Color.separator))
                    Box(Modifier.weight(1f)) { ImportReviewList(review, flow, edit) }
                } else Column {
                    PaneSwitch(pane) { pane = it }
                    if (pane == Pane.image) image() else ImportReviewList(review, flow, edit)
                }
            }
        }
    }
    NavigationDestination(resolved, { resolved = null }) { ShareImportPreview(l10n("import.approve.title"), it, profile, onFinish = onFinish) }
    Sheet(editing, {
        editing = null
        // An added lesson that was never given a subject goes away again.
        flow.review = flow.review?.let { current -> current.lessons.filter { it.subject.isEmpty() }.fold(current) { rest, lesson -> rest.removingLesson(lesson.id) } }
    }) { id ->
        val lesson = remember(id) { review.lesson(id) }
        if (lesson != null) ImportLessonEditor(
            lesson, if (review.candidate.isTimed) emptyList() else review.periods, remember(id) { review.identicalLessonIDs(id).size },
        ) { change -> flow.review = flow.review?.applying(change, id) }
    }
    Alert(l10n("import.error.title"), problem != null, { problem = null }, problem, listOf(AlertAction(l10n("editor.warnings.ok"))))
}

private fun ImportReview.applying(change: ImportLessonChange, id: Int): ImportReview = when (change) {
    is ImportLessonChange.Values -> change.values.fold(this) { review, (field, value) -> review.settingValue(value, field, id, change.applyToIdentical) }
    is ImportLessonChange.Slot -> movingLesson(id, change.day, change.period, change.span)
    is ImportLessonChange.Times -> movingLesson(id, change.day, change.start, change.end)
    is ImportLessonChange.Confirm -> confirming(id, change.applyToIdentical)
    is ImportLessonChange.Remove -> removingLesson(id, change.applyToIdentical)
}

@Composable
private fun PaneSwitch(pane: Pane, onSelect: (Pane) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
    val titles = mapOf(Pane.image to l10n("import.review.pane.image"), Pane.timetable to l10n("import.review.pane.timetable"))
    val label = l10n("import.review.pane")
    // The menu at accessibility sizes shows only the choice, so its label stands above it (TalkBack reads it with the menu).
    if (AdaptiveLayout.isStacked) {
        Text(label, Modifier.clearAndSetSemantics {}, Font.subheadline, Color.secondary)
        MenuPicker(label, Pane.entries, pane, onSelect, showsLabel = false) { titles.getValue(it) }
    } else SegmentedPicker(Pane.entries, pane, onSelect) { titles.getValue(it) }
}

@Composable
private fun ImagePane(flow: PhotoImportModel, review: ImportReview) {
    val image = flow.image
    val highlights: List<NormalizedRect> = remember(review) { review.lessons.filter { it.needsReview }.mapNotNull { it.box } }
    if (image != null) ZoomableImportImage(image, highlights, Modifier.padding(bottom = LocalSafeArea.current.bottom))
    else ContentUnavailableView(l10n("import.review.noImage"), "photo")
}

@Composable
private fun ImportReviewList(review: ImportReview, flow: PhotoImportModel, edit: (Int) -> Unit) = Box(Modifier.fillMaxSize()) {
    val model = appModel
    val scroll = rememberScrollState()
    // Screenshot routes start at the grid.
    var top by remember { mutableFloatStateOf(0f) }
    var grid by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(grid != null) {
        val target = grid
        if (flow.startsAtGrid && target != null) {
            flow.startsAtGrid = false
            scroll.scrollBy(target - top)
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { top = it.positionInRoot().y }.background(Surface.page)) {
        Form(state = scroll) {
            Section {
                TextField(
                    // It wraps at large text sizes; a name stays one line.
                    review.timetableName, { flow.review = flow.review?.copy(timetableName = it.replace("\n", "")) }, l10n("import.review.name"),
                    prompt = l10n("import.review.name"), font = Font.title3.semibold(), wraps = true,
                )
                ImportCountsRows(review.counts, review.hasLessonsWithoutDay)
            }
            if (review.notices.isNotEmpty() || review.hasLessonsWithoutDay) Section {
                if (review.hasLessonsWithoutDay) Label(l10n("import.notice.lessonsWithoutDay"), AppSymbol.warning, iconColor = Color.changed)
                for (notice in review.notices) Label(l10n(notice.l10nKey), AppSymbol.info)
            }
            val questions = review.questions
            val hasWeeks = review.candidate.weekCycleLength != null
            if (questions.isNotEmpty() || hasWeeks) Section(header = l10n("import.review.questions")) {
                if (hasWeeks) ImportWeekAQuestion(flow.weekAIsThisWeek) { flow.weekAIsThisWeek = it }
                for (question in questions) key(question.id) {
                    ImportQuestionRow(question) { option -> flow.review = flow.review?.answering(question.id, option) }
                }
            }
            val add: @Composable () -> Unit = {
                ButtonRow(l10n("timetable.options.addLesson"), {
                    flow.review?.addingLesson()?.let { (next, id) ->
                        flow.review = next
                        edit(id)
                    }
                }, icon = "plus")
            }
            if (AdaptiveLayout.isStacked) {
                ImportDayLists(review, edit)
                Section { add() }
            } else Section(header = l10n("import.review.grid"), footer = l10n("import.review.grid.footer")) {
                ImportReviewGrid(review, Modifier.listRowInsets(PaddingValues(0.dp)).onGloballyPositioned { if (grid == null) grid = it.positionInRoot().y }, edit)
                add()
            }
            val flagged = review.lessons.filter { it.needsReview }
            if (flagged.isNotEmpty()) Section(header = l10n("import.review.needsChecking")) {
                for (lesson in flagged) TapRow({ edit(lesson.id) }) { ImportFlaggedRow(lesson) }
            }
            if (review.periods.isNotEmpty() && !review.candidate.isTimed) {
                Section(header = l10n("import.review.bellSchedule"), footer = l10n("import.review.bellSchedule.footer")) {
                    for (period in review.periods) LabeledContent(model.formatter.number(period.number), model.formatter.timeRange(period.start, period.end))
                }
            }
        }
    }
}
