package sk.simondev.tabula.timetable.export

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.SheetCloseButton
import sk.simondev.tabula.design.l10n

/** Placeholder of `ExportSheet.swift`. */
@Composable
fun ExportSheet() = NavigationStack { NavigationPage(l10n("export.menu"), leading = { SheetCloseButton(LocalDismiss.current) }) {} }
