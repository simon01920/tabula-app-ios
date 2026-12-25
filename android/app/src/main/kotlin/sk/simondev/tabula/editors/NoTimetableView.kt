package sk.simondev.tabula.editors

import androidx.compose.runtime.Composable
import sk.simondev.tabula.design.ContentUnavailableView
import sk.simondev.tabula.design.l10n

/** Placeholder: the "Add" button of `NoTimetableView.swift` is missing. */
@Composable
fun NoTimetableView(titleKey: String, messageKey: String) = ContentUnavailableView(l10n(titleKey), "calendar.badge.exclamationmark", description = l10n(messageKey))
