package sk.simondev.tabula.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.settings.ReminderHealthTriage
import sk.simondev.tabula.logic.settings.TimeSensitiveAvailability
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.theme.AppSymbol
import sk.simondev.tabula.reminders.*

// Settings → Reminders. One row per kind (`Homework   1 day before, 17:00 ›` / `Assignments   Off ›`) that only NAVIGATES to the
// kind page, where the single "Remind me" switch lives; rows never appear or disappear when something is switched. Below: quiet
// hours, loud alarms (Pro), the Priority (Time Sensitive) limit and the delivery check. An attention row on top shows only for
// user-fixable problems. "Pack tonight" is absent while the bring list is a disabled lesson field (unless such a rule is on).

@Composable
fun SettingsRemindersView() {
    val model = appModel
    val context = LocalContext.current
    val health = rememberReminderHealth()
    var alarmAuthorization by remember { mutableStateOf<AlarmAuthorization?>(null) }
    val rules = model.database?.reminderRules.orEmpty()
    val terminology = ProfilePreset.of(model.settings.profile).terminology
    val timeSensitiveAvailable = TimeSensitiveAvailability.isAvailable(health.input.notifications.timeSensitive)
    val enabled = !model.isReadOnly

    val rowHeight = Modifier.heightIn(min = 44.dp)
    NavigationPage(l10n("settings.reminders.title")) {
        Form {
            val status = ReminderHealthTriage.summaryStatus(health.items)
            if (status >= ReminderHealthStatus.warning) Section {
                NavigationLink({ RemindersHealthView() }) {
                    Label(icon = { HealthStatusIcon(status) }, style = LabelStyle.Adaptive) { Text(l10n(ReminderHealthPresentation.summaryKey(status))) }
                }
            }

            Section(header = l10n("settings.reminders.kinds.title")) {
                val bringList = model.activeTimetable?.fieldVisibility?.isVisible(LessonField.bringList) ?: false
                val off = l10n("settings.value.off")
                for (target in ReminderKindList.visibleTargets(bringList, rules)) {
                    val rule = ReminderRuleDefaults.rule(target, rules)
                    // A rule that saved Time Sensitive reads as Standard where the tier is unavailable.
                    val summary = if (rule == null || !rule.isEnabled) off else model.formatter.list(
                        ReminderRuleSummary.lines(rule.copy(tier = TimeSensitiveAvailability.displayedTier(rule.tier, timeSensitiveAvailable)))
                            .map { model.renderer.string(it) },
                    )
                    NavigationLink({ RemindersRuleEditorView(target) }) {
                        KindRow(l10n(ReminderKindList.titleKey(target, terminology)), symbol(target), summary)
                    }
                }
            }

            Section(footer = l10n("settings.reminders.quiet.footer")) {
                QuietHoursRows("settings.reminders.quiet.toggle", model.settings.globalQuietHours) { value ->
                    model.apply(DatabaseMutation.settings { it.copy(globalQuietHours = value) })
                }
            }

            Section {
                val isQuiet = model.settings.quietDuringLessons == true ||
                    model.environment.seed == null && (context.applicationContext as TabulaApplication).silence.isWanted
                NavigationLink({ SettingsQuietView() }) { LabeledContent(l10n("settings.quiet.title"), l10n(if (isQuiet) "settings.value.on" else "settings.value.off")) }
            }

            val allowed = model.entitlements.isAllowed(ProFeature.loudAlarms)
            Section(footerContent = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(l10n(if (allowed) "settings.reminders.alarms.footer" else "reminders.tier.proOnly"))
                    if (alarmAuthorization == AlarmAuthorization.denied) Text(l10n("health.alarms.denied"))
                }
            }) {
                Toggle(l10n("settings.reminders.alarms.toggle"), model.settings.alarmPolicy.isEnabled, { on ->
                    if (on) alarmAuthorization = ReminderAlarmOptIn.enable(model, context)
                    else model.apply(DatabaseMutation.settings { it.copy(alarmPolicy = it.alarmPolicy.copy(isEnabled = false)) })
                }, rowHeight, enabled = allowed && enabled)
            }

            if (timeSensitiveAvailable) {
                val policy = model.settings.timeSensitivePolicy
                Section(footer = l10n("settings.reminders.timeSensitive.footer")) {
                    Toggle(l10n("settings.reminders.timeSensitive.toggle"), policy.isEnabled, { on ->
                        model.apply(DatabaseMutation.settings { it.copy(timeSensitivePolicy = it.timeSensitivePolicy.copy(isEnabled = on)) })
                    }, rowHeight, enabled = enabled)
                    if (policy.isEnabled) {
                        val range = ReminderTierInfo.leadRange
                        fun set(value: Int) {
                            model.apply(DatabaseMutation.settings { it.copy(timeSensitivePolicy = it.timeSensitivePolicy.copy(maxLeadMinutes = value.coerceIn(range))) })
                        }
                        val text = model.renderer.string(LocalizedText("settings.reminders.timeSensitive.lead", listOf(LocalizedArgument.Integer(policy.maxLeadMinutes))))
                        Stepper(
                            { set(policy.maxLeadMinutes - ReminderTierInfo.leadStep) }, { set(policy.maxLeadMinutes + ReminderTierInfo.leadStep) },
                            canDecrement = enabled && policy.maxLeadMinutes > range.first, canIncrement = enabled && policy.maxLeadMinutes < range.last,
                            valueText = text,
                        ) { Text(text) }
                    }
                }
            }

            Section(header = l10n("settings.reminders.delivery.title")) {
                NavigationLink({ RemindersHealthView() }) {
                    Label(l10n("settings.reminders.delivery.row"), "stethoscope", style = LabelStyle.Adaptive)
                }
            }
        }
    }
}

/** `LabeledContent` of one kind: a value that does not fit beside its name goes under it. */
@Composable
private fun KindRow(title: String, icon: String, value: String) = BoxWithConstraints {
    val measurer = rememberTextMeasurer()
    val font = LocalFont.current
    val needed = with(LocalDensity.current) { (measurer.measure(title, font).size.width + measurer.measure(value, font).size.width).toDp() }
    // 48: the icon column and both gaps.
    if (needed + 48.dp <= maxWidth || AdaptiveLayout.isStacked) {
        LabeledContent({ Label(title, icon, style = LabelStyle.Adaptive) }) { Text(value, color = Color.secondary) }
    } else {
        Label(icon = { Icon(icon, color = Color.ink) }) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title)
                Text(value, color = Color.secondary)
            }
        }
    }
}

/** An app symbol where the concept has one; homework and assignment have no symbol of their own. */
private fun symbol(target: ReminderTarget): String = when (target) {
    ReminderTarget.homework -> "pencil"
    ReminderTarget.assignment -> "doc.text"
    ReminderTarget.exam -> AppSymbol.exam.rawValue
    ReminderTarget.packTonight -> AppSymbol.bringList.rawValue
    ReminderTarget.todo -> AppSymbol.task.rawValue
    else -> AppSymbol.reminder.rawValue
}
