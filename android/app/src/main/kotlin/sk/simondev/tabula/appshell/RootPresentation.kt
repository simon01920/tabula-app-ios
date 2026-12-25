package sk.simondev.tabula.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import sk.simondev.tabula.design.Detent
import sk.simondev.tabula.design.LocalIsActive
import sk.simondev.tabula.design.Sheet
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.logic.routing.RootPresentationPolicy
import sk.simondev.tabula.reminders.ReminderPermissionSheet
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.routing.RootSheet
import sk.simondev.tabula.routing.RouteRegistry
import sk.simondev.tabula.sharing.ShareImportView
import java.time.Duration
import java.time.Instant

/**
 * Closes this screen's sheets when a notification deep link needs the screen. Use it in each tab root (and in any screen whose sheets
 * are not nested in a tab root's sheet); [close] sets the sheet state to null.
 */
@Composable
fun ClosesForDeepLink(close: () -> Unit) {
    val request = appNavigation.sheetDismissRequest
    val action by rememberUpdatedState(close)
    val seen = remember { intArrayOf(request) }
    LaunchedEffect(request) { if (seen[0] != request) { seen[0] = request; action() } }
}

/** Marks unsaved work held by this sheet (dirty or busy editor, a recording): a deep link never closes it, root sheets wait. */
@Composable
fun ProtectsUnsavedWork(isActive: Boolean) {
    val navigation = appNavigation
    if (isActive) DisposableEffect(navigation) {
        val token = Any()
        navigation.unsavedWork += token
        onDispose { navigation.unsavedWork -= token }
    }
}

private enum class Source { link, shareImport, offer }
private class Pending(val source: Source, val kind: RootPresentationPolicy.Request, val requestedAt: Instant, val dismissRequested: Boolean)

/** The shell's root sheet (deep links, share links, the notification pre-explainer) and the loop that decides when it may appear. */
@Composable
internal fun RootPresenter() {
    val navigation = appNavigation
    val reminders = LocalServices.current.reminders
    // Any sheet, alert or menu above the tabs makes them inactive.
    val covered by rememberUpdatedState(!LocalIsActive.current)
    Sheet(navigation.rootSheet, navigation::rootSheetDismissed, rootDetents(navigation.rootSheet)) { sheet ->
        DisposableEffect(sheet) { navigation.rootSheetAppeared(sheet); onDispose { navigation.rootSheetDisappeared(sheet) } }
        when (sheet) {
            is RootSheet.Item -> AppNavigation.detailRouteID(sheet.link)?.let(RouteRegistry::route)?.view?.invoke()
            RootSheet.PermissionOffer -> ReminderPermissionSheet()
            is RootSheet.ShareImport -> ShareImportView(sheet.inbound)
        }
    }

    fun next(): Pending? {
        navigation.pendingLink?.let { return Pending(Source.link, RootPresentationPolicy.Request.deepLink, it.requestedAt, it.dismissRequested) }
        navigation.pendingImport?.let { return Pending(Source.shareImport, RootPresentationPolicy.Request.deepLink, it.requestedAt, it.dismissRequested) }
        return reminders.permissionOffer?.let { Pending(Source.offer, RootPresentationPolicy.Request.permissionOffer, it.requestedAt, false) }
    }
    // Restarts when a request arrives, was shown or dropped, or a root sheet was set or appeared.
    LaunchedEffect(navigation.pendingLink?.id, navigation.pendingImport?.id, reminders.permissionOffer?.id, navigation.rootSheetLaunch?.id) {
        while (true) {
            val now = Instant.now()
            val state = navigation.rootSheetState(now)
            val pending = next()
            val step = if (pending != null) RootPresentationPolicy.step(
                pending.kind,
                RootPresentationPolicy.Screen(covered, state, navigation.unsavedWork.isNotEmpty(), pending.dismissRequested),
                Duration.between(pending.requestedAt, now).toMillis() / 1000.0,
            ) else RootPresentationPolicy.rootSheetStep(state) ?: return@LaunchedEffect   // nothing pending, nothing on its way up
            when (step) {
                RootPresentationPolicy.Step.present -> {
                    when (pending?.source) {
                        Source.link -> navigation.showPendingLink()
                        Source.shareImport -> navigation.showPendingImport()
                        Source.offer -> { navigation.presentRootSheet(RootSheet.PermissionOffer, pending.requestedAt); reminders.permissionOfferShown() }
                        null -> {}
                    }
                    return@LaunchedEffect
                }
                RootPresentationPolicy.Step.dismissSheets -> navigation.requestSheetDismissal()
                RootPresentationPolicy.Step.wait -> {}
                RootPresentationPolicy.Step.expire -> {
                    when (pending?.source) {
                        Source.link -> navigation.dropPendingLink()
                        Source.shareImport -> navigation.dropPendingImport()
                        Source.offer -> reminders.permissionOfferShown()   // the next save may offer it again
                        null -> {}
                    }
                    return@LaunchedEffect
                }
                RootPresentationPolicy.Step.clearStaleRootSheet -> {
                    navigation.clearStaleRootSheet()?.let { (sheet, requestedAt) -> if (sheet == RootSheet.PermissionOffer) reminders.restorePermissionOffer(requestedAt) }
                    continue
                }
            }
            delay(300)
        }
    }
}

private fun rootDetents(sheet: RootSheet?): List<Detent> =
    ((sheet as? RootSheet.Item)?.let { AppNavigation.detailRouteID(it.link) }?.let(RouteRegistry::route)?.detents) ?: listOf(Detent.Large)
