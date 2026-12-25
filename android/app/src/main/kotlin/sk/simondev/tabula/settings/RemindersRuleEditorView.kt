package sk.simondev.tabula.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.settings.TimeSensitiveAvailability
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.reminders.*

// Settings → Reminders → <kind>. Edits one `ReminderRule`: "Remind me" (the ONLY switch of a kind), offsets, follow-up ("only if
// not done"), delivery tier with honest explanations, quiet hours. A rule that saved Time Sensitive is shown as Standard where
// the tier is unavailable and its stored value is left alone until the user picks a tier. Every change is written at once and
// marks the rule user-made (which the planner requires for loud alarms). A kind without a rule yet shows the profile's default
// switched off; switching it on creates the rule. Picking "Loud alarm" turns the alarm policy on and asks for the permission;
// switching a rule on while notifications are not asked yet shows the pre-explainer first.

@Composable
fun RemindersRuleEditorView(target: ReminderTarget) {
    val model = appModel
    val context = LocalContext.current
    val health = rememberReminderHealth()
    val newID = remember { EntityID<ReminderRule>(java.util.UUID.randomUUID()) }
    var showsExplainer by remember { mutableStateOf(false) }
    var alarmAuthorization by remember { mutableStateOf<AlarmAuthorization?>(null) }
    fun stored(): ReminderRule = ReminderRuleDefaults.rule(target, model.database?.reminderRules.orEmpty())
        ?: ReminderRuleDefaults.rule(target, model.settings.profile, newID).copy(isEnabled = false)
    val current = stored()
    val timeSensitiveAvailable = TimeSensitiveAvailability.isAvailable(health.input.notifications.timeSensitive)
    val alarmsAllowed = model.entitlements.isAllowed(ProFeature.loudAlarms)

    fun edit(change: (ReminderRule) -> ReminderRule) {
        model.apply(DatabaseMutation.upsert(ReminderRuleEditing.touched(change(stored()))))
    }

    NavigationPage(l10n(ReminderKindList.titleKey(target, ProfilePreset.of(model.settings.profile).terminology))) {
        Form {
            Section(footer = if (ReminderRuleEditing.isIncomplete(current)) l10n("reminders.rule.incomplete") else null) {
                Toggle(l10n("reminders.rule.enabled"), current.isEnabled, { on ->
                    edit { it.copy(isEnabled = on) }
                    if (on) {
                        if (ReminderSystemState.shouldExplainNotificationPermission(context, model)) showsExplainer = true
                        if (stored().tier.effective == DeliveryTier.alarm) alarmAuthorization = ReminderSystemState.alarmAuthorization(context)
                    }
                }, Modifier.heightIn(min = 44.dp), enabled = !model.isReadOnly)
            }
            if (current.isEnabled) {
                Section(header = l10n("reminders.rule.offsets.title"), footer = l10n("reminders.rule.offsets.footer")) {
                    ReminderOffsetsRows(current.offsets) { value -> edit { it.copy(offsets = value) } }
                }
                Section(footer = l10n("reminders.followUp.footer")) {
                    FollowUpRows(
                        forOverride = false,
                        kind = FollowUpEditing.kind(current.followUp),
                        onKind = { kind -> edit { it.copy(followUp = FollowUpEditing.followUp(kind, it.followUp)) } },
                        followUp = current.followUp,
                        onFollowUp = { value -> edit { it.copy(followUp = value) } },
                    )
                }
                val shown = TimeSensitiveAvailability.displayedTier(current.tier, timeSensitiveAvailable)
                val downgraded = TimeSensitiveAvailability.needsDowngradeFootnote(current.tier, timeSensitiveAvailable)
                Section(
                    headerContent = { Text(l10n("reminders.tier.title")) },
                    footerContent = if (!downgraded && shown == DeliveryTier.standard) null else {
                        {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (downgraded) Text(l10n("reminders.tier.timeSensitive.unavailable"))
                                if (shown == DeliveryTier.timeSensitive) RenderedText(ReminderTierInfo.timeSensitivePolicyText(model.settings.timeSensitivePolicy))
                                if (shown == DeliveryTier.alarm) {
                                    Text(l10n("reminders.tier.alarm.footer"))
                                    if (alarmAuthorization == AlarmAuthorization.denied || alarmAuthorization == AlarmAuthorization.unavailable) {
                                        Text(l10n("health.alarms.denied"))
                                        Button(l10n("health.action.openSettings"), {
                                            ReminderSystemState.alarmSettings(context)?.let(context::startSafely)
                                        })
                                    }
                                }
                            }
                        }
                    },
                ) {
                    for (tier in TimeSensitiveAvailability.offeredTiers(timeSensitiveAvailable)) {
                        ReminderTierRow(tier, shown == tier, isAvailable = (tier != DeliveryTier.alarm || alarmsAllowed) && !model.isReadOnly) {
                            edit { it.copy(tier = tier) }
                            if (tier == DeliveryTier.alarm) alarmAuthorization = ReminderAlarmOptIn.enable(model, context)
                        }
                    }
                }
                Section(footer = l10n("reminders.quiet.rule.footer")) {
                    QuietHoursRows("reminders.quiet.rule", current.quietHours) { value -> edit { it.copy(quietHours = value) } }
                }
            }
        }
    }
    ReminderPermissionSheetHost(showsExplainer) { showsExplainer = false }
}
