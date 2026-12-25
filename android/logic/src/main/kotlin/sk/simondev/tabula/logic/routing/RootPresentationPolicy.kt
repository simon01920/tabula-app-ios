package sk.simondev.tabula.logic.routing

/**
 * What the shell does with a sheet it wants to show from the root: a deep link (the item's detail sheet, or just its tab) or the
 * in-context notification pre-explainer. A root sheet cannot appear while a tab's own sheet is on screen, so:
 * - nothing on screen → present;
 * - a deep link and only the shell's own sheet is up → present (it replaces that sheet);
 * - anything with unsaved work open (a dirty or busy editor, a voice recording) → wait: it is never closed for us; the request is shown
 *   once that sheet has closed;
 * - a deep link and other sheets are up, nothing unsaved → ask the tab sheets to close once, then wait for them;
 * - the permission offer never closes or replaces anything: it waits until no sheet is on screen and no root sheet is set or shown;
 * - a request older than [maxAge] is dropped (a tap from ten minutes ago must not pop up unexpectedly).
 *
 * The root sheet's own state comes from its content appearing and disappearing: one that was set but has not appeared [appearTimeout]
 * later (it lost a race with a tab sheet) is cleared and its request queued again, so the link is retried instead of lost.
 */
object RootPresentationPolicy {
    /** What the shell wants to show. */
    enum class Request {
        /** A notification tap (deep link). */
        deepLink,
        /** The in-context notification pre-explainer. */
        permissionOffer,
    }

    /** The shell's own root sheet, as its content reported it. */
    sealed interface RootSheetState {
        data object None : RootSheetState
        /** Set, but its content has not appeared, [age] seconds after it was set. */
        data class Pending(val age: Double) : RootSheetState
        /** Its content appeared and has not disappeared. */
        data object Shown : RootSheetState
    }

    /** The screen as the shell sees it. */
    data class Screen(
        /** Any sheet, alert or dialog is presented over the root (including the shell's own sheet). */
        val isAnySheetShown: Boolean,
        val rootSheet: RootSheetState = RootSheetState.None,
        /** An open sheet holds unsaved work (registered by the editors and the voice recorder). */
        val hasUnsavedWork: Boolean = false,
        /** This request already asked the tab sheets to close. */
        val dismissRequested: Boolean = false,
    )

    /** The next step for a request. */
    enum class Step {
        /** Show it now. */
        present,
        /** Ask the tab sheets to close (nothing unsaved is open), then check again. */
        dismissSheets,
        /** Keep it and check again later. */
        wait,
        /** Too old: drop it. */
        expire,
        /** The root sheet was set but never appeared: clear it, queue its request again, then check again. */
        clearStaleRootSheet,
    }

    /** Requests older than this (seconds) are dropped. */
    const val maxAge = 600.0
    /** A root sheet whose content has not appeared this long (seconds) after it was set failed to present. */
    const val appearTimeout = 2.0

    /** The step for the root sheet itself, whatever is pending; null when there is nothing to watch (none, or shown). */
    fun rootSheetStep(state: RootSheetState): Step? =
        (state as? RootSheetState.Pending)?.let { if (it.age > appearTimeout) Step.clearStaleRootSheet else Step.wait }

    /** The next step for [request] on [screen], [age] seconds after it was made. */
    fun step(request: Request, screen: Screen, age: Double): Step {
        if (age > maxAge) return Step.expire
        // A root sheet on its way up is never overwritten; a stale one is cleared first.
        rootSheetStep(screen.rootSheet)?.let { return it }
        return when (request) {
            Request.deepLink -> when {
                // Nothing presented: nothing can be lost (a stale unsaved-work entry must not block it).
                !screen.isAnySheetShown -> Step.present
                screen.hasUnsavedWork -> Step.wait
                screen.rootSheet == RootSheetState.Shown -> Step.present // only the shell's own sheet is up: replace it
                screen.dismissRequested -> Step.wait
                else -> Step.dismissSheets
            }
            Request.permissionOffer ->
                if (!screen.isAnySheetShown && screen.rootSheet == RootSheetState.None) Step.present else Step.wait
        }
    }
}
