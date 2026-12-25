package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.TitleMode
import sk.simondev.tabula.design.l10n

/** Placeholder of `SettingsRootView.swift`. */
@Composable
fun SettingsRootView() = NavigationStack { NavigationPage(l10n("shell.tab.settings"), TitleMode.Large) {} }
