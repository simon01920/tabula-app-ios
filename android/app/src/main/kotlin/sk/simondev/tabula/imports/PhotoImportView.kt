package sk.simondev.tabula.imports

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.SheetCloseButton
import sk.simondev.tabula.design.l10n

/** Placeholder of `PhotoImportView.swift`. */
@Composable
fun PhotoImportView() = NavigationStack { NavigationPage(l10n("import.menu.photo"), leading = { SheetCloseButton(LocalDismiss.current) }) {} }
