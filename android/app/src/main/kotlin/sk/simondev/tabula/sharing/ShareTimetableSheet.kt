package sk.simondev.tabula.sharing

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.SheetCloseButton
import sk.simondev.tabula.design.l10n

/** Placeholder of `ShareTimetableSheet.swift`. */
@Composable
fun ShareTimetableSheet(timetableID: EntityID<Timetable>) = NavigationStack { NavigationPage(l10n("share.menu.share"), leading = { SheetCloseButton(LocalDismiss.current) }) {} }
