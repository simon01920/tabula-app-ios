package sk.simondev.tabula.routing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.routing.RootPresentationPolicy
import sk.simondev.tabula.logic.tasks.TaskSegment
import sk.simondev.tabula.logic.sharing.ShareInbound
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The sheet the shell presents from the root of the tab view. */
sealed interface RootSheet {
    /** A deep link's detail route (`tasks.detail`, `exams.detail`). */
    data class Item(val link: ItemLink) : RootSheet
    /** The in-context notification pre-explainer. */
    data object PermissionOffer : RootSheet
    /** An incoming share link: the import screen, opened on that link (null: its choices). */
    data class ShareImport(val inbound: ShareInbound?) : RootSheet
}

/**
 * The selected tab, deep links and the shell's root sheet. A link is not shown at once: it waits until the screen allows it
 * ([RootPresentationPolicy]), so an editor with unsaved changes is never closed and no link is lost behind another sheet.
 */
class AppNavigation {
    /** The tab the user (or a deep link) selected; null = not changed yet → the launch route's tab. */
    var selectedTab by mutableStateOf<AppTab?>(null)
    /** The item a deep link presents with its feature's detail route. Kept after the sheet closed, so the closing sheet does not change. */
    var presentedItem by mutableStateOf<ItemLink?>(null)
        private set
    /** What the shell presents from the root (null = nothing). */
    var rootSheet by mutableStateOf<RootSheet?>(null)
        private set
    /** The root sheet as its content reported it: null while none is on screen. */
    var visibleRootSheet by mutableStateOf<RootSheet?>(null)
        private set
    /** The root sheet that was set and has not appeared yet. */
    var rootSheetLaunch by mutableStateOf<RootSheetLaunch?>(null)
        private set
    /** A deep link waiting to be shown. */
    var pendingLink by mutableStateOf<PendingLink?>(null)
        private set
    /** An incoming share link waiting to be shown (after a deep link). */
    var pendingImport by mutableStateOf<PendingImport?>(null)
        private set
    /** Bumped to ask every tab root to close its sheets (`ClosesForDeepLink`). */
    var sheetDismissRequest by mutableIntStateOf(0)
        private set
    /** Open sheets that hold unsaved work (`ProtectsUnsavedWork`); a deep link never closes them. */
    val unsavedWork = HashSet<Any>()
    /** The last in-app request to show the Tasks tab on a segment. */
    var taskSegmentRequest by mutableStateOf<TaskSegmentRequest?>(null)
        private set

    data class RootSheetLaunch(val sheet: RootSheet, val setAt: Instant, /** Kept when the request is queued again, so its age still counts. */ val requestedAt: Instant, val id: UUID = UUID.randomUUID())
    /** A new [id] per request rebuilds the tab even for the same segment. */
    data class TaskSegmentRequest(val segment: TaskSegment, val id: UUID = UUID.randomUUID())
    data class PendingLink(val link: ItemLink, val requestedAt: Instant, /** The tab sheets were already asked to close for it. */ val dismissRequested: Boolean = false, val id: UUID = UUID.randomUUID())
    data class PendingImport(val inbound: ShareInbound?, val requestedAt: Instant, val dismissRequested: Boolean = false, val id: UUID = UUID.randomUUID())

    /** Selects the Tasks tab on [segment] (Today's overdue row). */
    fun showTasks(segment: TaskSegment) {
        taskSegmentRequest = TaskSegmentRequest(segment)
        selectedTab = AppTab.tasks
    }

    /** Opens [link] (notification tap, widget, shortcut); a newer link replaces one still waiting. */
    fun open(link: ItemLink?) { if (link != null) pendingLink = PendingLink(link, Instant.now()) }

    /** Opens the import screen on [inbound]; a newer link replaces one still waiting. */
    fun openImport(inbound: ShareInbound?) { pendingImport = PendingImport(inbound, Instant.now()) }

    fun showPendingImport() {
        val pending = pendingImport ?: return
        pendingImport = null
        presentRootSheet(RootSheet.ShareImport(pending.inbound), pending.requestedAt)
    }

    /** Drops the pending share link (too old, or taken over by the onboarding screen). */
    fun dropPendingImport() { pendingImport = null }

    // Shell (RootPresentation.kt)

    /** Shows the pending link now: its tab and, when the feature registered one, its detail route. */
    fun showPendingLink() {
        val pending = pendingLink ?: return
        pendingLink = null
        selectedTab = tab(pending.link)
        if (detailRouteID(pending.link)?.let(RouteRegistry::route) != null) {
            presentedItem = pending.link
            presentRootSheet(RootSheet.Item(pending.link), pending.requestedAt)
        }
    }

    fun presentRootSheet(sheet: RootSheet, requestedAt: Instant) {
        rootSheet = sheet
        // The same sheet already on screen (the same item tapped again): nothing will appear.
        rootSheetLaunch = if (visibleRootSheet == sheet) null else RootSheetLaunch(sheet, Instant.now(), requestedAt)
    }

    fun rootSheetDismissed() { rootSheet = null; rootSheetLaunch = null }

    fun rootSheetAppeared(sheet: RootSheet) {
        visibleRootSheet = sheet
        if (rootSheetLaunch?.sheet == sheet) rootSheetLaunch = null
    }

    /** A replacement may already have appeared: only clears our own. */
    fun rootSheetDisappeared(sheet: RootSheet) { if (visibleRootSheet == sheet) visibleRootSheet = null }

    fun rootSheetState(now: Instant): RootPresentationPolicy.RootSheetState {
        rootSheetLaunch?.let { return RootPresentationPolicy.RootSheetState.Pending(Duration.between(it.setAt, now).toMillis() / 1000.0) }
        if (visibleRootSheet != null) return RootPresentationPolicy.RootSheetState.Shown
        // Set, never appeared and no launch record: stale.
        return if (rootSheet == null) RootPresentationPolicy.RootSheetState.None else RootPresentationPolicy.RootSheetState.Pending(Double.POSITIVE_INFINITY)
    }

    /** Clears a root sheet that never appeared and returns it with its request time. A link is queued again unless a newer one is waiting. */
    fun clearStaleRootSheet(): Pair<RootSheet, Instant>? {
        val sheet = rootSheet ?: return null
        val requestedAt = rootSheetLaunch?.requestedAt ?: Instant.now()
        rootSheetDismissed()
        if (sheet is RootSheet.Item && pendingLink == null) pendingLink = PendingLink(sheet.link, requestedAt)
        if (sheet is RootSheet.ShareImport && pendingImport == null) pendingImport = PendingImport(sheet.inbound, requestedAt)
        return sheet to requestedAt
    }

    fun dropPendingLink() { pendingLink = null }

    /** Asks the tab roots to close their sheets for the pending link (once per link). */
    fun requestSheetDismissal() {
        pendingLink = pendingLink?.copy(dismissRequested = true)
        pendingImport = pendingImport?.copy(dismissRequested = true)
        sheetDismissRequest += 1
    }

    companion object {
        /** The tab that shows [link]. */
        fun tab(link: ItemLink): AppTab = when (link) {
            is ItemLink.Task, ItemLink.NewTask -> AppTab.tasks
            is ItemLink.Exam -> AppTab.exams
            is ItemLink.Lesson -> AppTab.timetable
            is ItemLink.PackTonight, ItemLink.Today -> AppTab.today
        }

        /** The detail route for [link], or null. */
        fun detailRouteID(link: ItemLink): String? = when (link) {
            is ItemLink.Task -> "tasks.detail"
            ItemLink.NewTask -> "tasks.editor-new"
            is ItemLink.Exam -> "exams.detail"
            is ItemLink.Lesson, is ItemLink.PackTonight, ItemLink.Today -> null
        }
    }
}
