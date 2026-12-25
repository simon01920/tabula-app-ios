package sk.simondev.tabula.tasks

import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.design.LocalDismiss
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.SheetCloseButton
import sk.simondev.tabula.design.l10n

/** Placeholder of `TaskDetailView.swift`. */
@Composable
fun TaskDetailView(taskID: EntityID<TaskItem>) = NavigationStack { NavigationPage(l10n("tasks.detail.title"), leading = { SheetCloseButton(LocalDismiss.current) }) {} }
