package sk.simondev.tabula.exams

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.Exam
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.SheetCloseButton
import sk.simondev.tabula.design.l10n

/** Placeholder of `ExamDetailView.swift`. */
@Composable
fun ExamDetailSheet(examID: EntityID<Exam>) = NavigationStack { NavigationPage(l10n("exams.detail.title"), leading = { SheetCloseButton(LocalDismiss.current) }) {} }
