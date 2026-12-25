package sk.simondev.tabula.exams

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.TitleMode
import sk.simondev.tabula.design.l10n

/** Placeholder of `ExamsRootView.swift`. */
@Composable
fun ExamsRootView() = NavigationStack { NavigationPage(l10n("shell.tab.exams"), TitleMode.Large) {} }
