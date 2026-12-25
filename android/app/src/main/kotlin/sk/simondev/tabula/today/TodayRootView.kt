package sk.simondev.tabula.today

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.TitleMode
import sk.simondev.tabula.design.l10n
import java.time.Instant

@Composable
fun TodayRootView(fixedNow: Instant? = null) = NavigationStack { NavigationPage(l10n("shell.tab.today"), TitleMode.Large) {} }
