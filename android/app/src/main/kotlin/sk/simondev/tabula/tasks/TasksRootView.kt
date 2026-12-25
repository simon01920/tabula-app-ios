package sk.simondev.tabula.tasks

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.NavigationPage
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.TitleMode
import sk.simondev.tabula.design.l10n

/** Placeholder until `:logic` has it (`Tasks/TaskListModel.swift`): then delete this one. */
enum class TaskSegment { today, upcoming, overdue, completed }

/** Placeholder of `TasksRootView.swift`. */
@Composable
fun TasksRootView(initialSegment: TaskSegment? = null) = NavigationStack { NavigationPage(l10n("shell.tab.tasks"), TitleMode.Large) {} }
