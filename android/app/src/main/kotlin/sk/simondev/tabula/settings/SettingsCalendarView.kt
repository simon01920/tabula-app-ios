package sk.simondev.tabula.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.settings.HourCycleChoice
import sk.simondev.tabula.logic.settings.TimeZoneChoices
import sk.simondev.tabula.logic.settings.TimeZoneModeKind
import sk.simondev.tabula.logic.settings.WeekStartChoice
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.core.calendar.TimeZoneMode

// Settings → Date & Time: week start, time format with a live sample, and the time-zone override inside a collapsed
// "Advanced" group (students rarely need it). An explicit 12-/24-hour value written by an older build is kept and shown as
// chosen; an unknown stored value behaves as System. A null week start = System (the locale's first weekday).

@Composable
fun SettingsCalendarView() {
    val model = appModel
    val enabled = !model.isReadOnly
    // Collapsed unless a fixed zone is already in use (then the override is visible, not hidden).
    var showsAdvanced by rememberSaveable { mutableStateOf<Boolean?>(null) }
    NavigationPage(l10n("settings.datetime.title")) {
        Form {
            Section {
                val systemName = l10n("settings.calendar.weekstart.system")
                MenuPicker(
                    l10n("settings.calendar.weekstart.title"), WeekStartChoice.options(model.settings.weekStartOverride),
                    WeekStartChoice.of(model.settings.weekStartOverride),
                    { choice -> model.apply(DatabaseMutation.settings { it.copy(weekStartOverride = choice.override) }) },
                    enabled = enabled,
                ) { choice -> if (choice is WeekStartChoice.Weekday) model.formatter.weekdayName(choice.override) else systemName }
            }
            Section {
                val titles = mapOf(
                    HourCycleChoice.system to l10n("settings.calendar.hourcycle.system"),
                    HourCycleChoice.h12 to l10n("settings.calendar.hourcycle.h12"),
                    HourCycleChoice.h24 to l10n("settings.calendar.hourcycle.h24"),
                )
                MenuPicker(
                    l10n("settings.calendar.hourcycle.title"), HourCycleChoice.entries, HourCycleChoice.of(model.settings.hourCycle),
                    { choice -> model.apply(DatabaseMutation.settings { it.copy(hourCycle = choice.hourCycle) }) },
                    enabled = enabled,
                ) { titles.getValue(it) }
                // The current time as the stored preference shows it (follows the picker immediately).
                LabeledContent(l10n("settings.calendar.hourcycle.example"), model.formatter.time(model.now))
            }
            Section {
                val mode = model.settings.timeZoneMode
                DisclosureGroup(showsAdvanced ?: (TimeZoneModeKind.of(mode) == TimeZoneModeKind.fixed), { showsAdvanced = it }, {
                    Text(l10n("settings.datetime.advanced"))
                }) {
                    val kinds = mapOf(
                        TimeZoneModeKind.followDevice to l10n("settings.calendar.timezone.follow"),
                        TimeZoneModeKind.fixed to l10n("settings.calendar.timezone.fixed"),
                    )
                    MenuPicker(
                        l10n("settings.calendar.timezone.title"), TimeZoneModeKind.entries, TimeZoneModeKind.of(mode),
                        { kind ->
                            val device = model.environment.deviceTimeZone()
                            val next = TimeZoneChoices.mode(kind, model.settings.timeZoneMode, device)
                            model.apply(DatabaseMutation.settings { it.copy(timeZoneMode = next) })
                        },
                        enabled = enabled,
                    ) { kinds.getValue(it) }
                    if (mode is TimeZoneMode.Fixed) {
                        NavigationLink({ TimeZonePickerView(mode.identifier) }, enabled = enabled) {
                            LabeledContent(l10n("settings.calendar.timezone.zone"), TimeZoneChoices.displayName(mode.identifier))
                        }
                        Text(l10n("settings.calendar.timezone.footer.fixed"), font = Font.footnote, color = Color.secondary)
                    } else {
                        LabeledContent(l10n("settings.calendar.timezone.device"), TimeZoneChoices.displayName(model.environment.deviceTimeZone().id))
                        Text(l10n("settings.calendar.timezone.footer.follow"), font = Font.footnote, color = Color.secondary)
                    }
                }
            }
        }
    }
}

/** Searchable list of IANA time zones; choosing one stores a fixed zone. */
@Composable
fun TimeZonePickerView(selected: String) {
    val model = appModel
    val navigator = LocalNavigator.current
    var query by rememberSaveable { mutableStateOf("") }
    val rows = remember(query, selected) { TimeZoneChoices.identifiers(query, selected) }
    NavigationPage(l10n("settings.calendar.timezone.zone")) {
        val prompt = l10n("settings.calendar.timezone.search")
        GroupedList {
            section(background = Color.Transparent) { SearchField(query, { query = it }, prompt) }
            rows(rows, { it }) { identifier ->
                CheckRow(identifier == selected, {
                    model.apply(DatabaseMutation.settings { it.copy(timeZoneMode = TimeZoneMode.Fixed(identifier)) })
                    navigator?.pop()
                }, enabled = !model.isReadOnly) { Text(TimeZoneChoices.displayName(identifier)) }
            }
        }
    }
}
