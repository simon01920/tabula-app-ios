package sk.simondev.tabula.appshell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.design.ContentUnavailableView
import sk.simondev.tabula.design.Font
import sk.simondev.tabula.design.Icon
import sk.simondev.tabula.design.IconButton
import sk.simondev.tabula.design.LocalSafeArea
import sk.simondev.tabula.design.Text
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.design.secondary
import sk.simondev.tabula.design.semibold
import sk.simondev.tabula.design.bar
import sk.simondev.tabula.design.systemBackground
import sk.simondev.tabula.logic.state.StoreBanner
import sk.simondev.tabula.logic.state.StoreProblem

/** One banner above the app: what happened to the data. Never blocks. */
@Composable
fun StoreBannerView(banner: StoreBanner, dismiss: () -> Unit) = Row(
    Modifier.fillMaxWidth().background(Color.bar).padding(top = LocalSafeArea.current.top).padding(horizontal = 16.dp, vertical = 8.dp),
    Arrangement.spacedBy(12.dp),
) {
    Icon(banner.symbolName, font = Font.body.semibold())
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(2.dp)) {
        Text(l10n(banner.titleKey), font = Font.subheadline.semibold())
        Text(l10n(banner.messageKey), font = Font.footnote, color = Color.secondary)
    }
    if (banner.isDismissible) IconButton("xmark", l10n("store.banner.dismiss"), dismiss, Modifier.align(Alignment.CenterVertically))
}

/** Nothing can be shown. Never offers onboarding: it would overwrite data that may be recoverable. */
@Composable
fun StoreProblemView(problem: StoreProblem) =
    ContentUnavailableView(l10n(problem.titleKey), "externaldrive.badge.exclamationmark", Modifier.background(Color.systemBackground), l10n(problem.messageKey))
