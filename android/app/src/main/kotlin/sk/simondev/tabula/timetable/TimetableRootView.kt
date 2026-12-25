package sk.simondev.tabula.timetable

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.l10n

@Composable
fun TimetableRootView() = NavigationStack { NavigationPage(l10n("shell.tab.timetable")) {} }
