package sk.simondev.tabula.reminders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.settings.TimeSensitiveAvailability

// Per-item reminder override section, embedded by the task and exam editors in their Form. The editor hosts the notification
// pre-explainer once, outside its Form (`ReminderPermissionSheetHost`), and [onExplain] asks for it. A null [override] =
// follow the rules ("Use default reminders" on). Saving is the editor's job, which re-plans automatically.

@Composable
fun ReminderOverrideSection(override: ReminderOverride?, onChange: (ReminderOverride?) -> Unit, target: ReminderTarget, onExplain: () -> Unit) {
    val model = appModel
    val context = LocalContext.current
    val defaultRule = ReminderRuleDefaults.rule(target, model.database?.reminderRules.orEmpty())?.takeIf { it.isEnabled }
    val custom = override ?: ReminderOverride()
    val timeSensitiveAvailable = TimeSensitiveAvailability.isAvailable(rememberReminderHealth().input.notifications.timeSensitive)

    fun update(edit: (ReminderOverride) -> ReminderOverride) = onChange(edit(custom))

    val footer: (@Composable () -> Unit)? = when {
        defaultRule != null && (override == null || override.isEnabled) -> {
            {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(l10n("reminders.override.defaultIs"))
                    for (line in ReminderRuleSummary.lines(defaultRule)) RenderedText(line)
                }
            }
        }
        defaultRule == null && override == null -> { { Text(l10n("reminders.override.noDefault")) } }
        else -> null
    }

    Section(headerContent = { Text(l10n("reminders.override.title")) }, footerContent = footer) {
        Toggle(l10n("reminders.override.useDefault"), override == null, { useDefault ->
            onChange(if (useDefault) null else ReminderOverride())
            if (!useDefault && ReminderSystemState.shouldExplainNotificationPermission(context, model)) onExplain()
        }, Modifier.heightIn(min = 44.dp))
        if (override != null) {
            Toggle(l10n("reminders.override.enabled"), override.isEnabled, { on -> update { it.copy(isEnabled = on) } }, Modifier.heightIn(min = 44.dp))
            if (override.isEnabled) {
                val offsetTitles = mapOf(false to l10n("reminders.override.offsets.inherit"), true to l10n("reminders.override.offsets.custom"))
                MenuPicker(
                    l10n("reminders.override.offsets"), listOf(false, true), override.offsets != null,
                    { isCustom ->
                        val seed = defaultRule?.offsets ?: listOf(ReminderOffset.DaysBefore(1, at = ReminderOffsetEditing.defaultEvening))
                        update { it.copy(offsets = if (isCustom) seed else null) }
                    },
                ) { offsetTitles.getValue(it) }
                override.offsets?.let { offsets -> ReminderOffsetsRows(offsets) { new -> update { it.copy(offsets = new) } } }
                // Time Sensitive is offered only where available; a stored one shows as Standard there and is not rewritten
                // until the user picks something.
                val inherit = l10n("reminders.override.tier.inherit")
                val tierTitles = ReminderTierInfo.choices.associateWith { l10n(ReminderTierInfo.titleKey(it)) }
                val options: List<DeliveryTier?> = listOf(null) + TimeSensitiveAvailability.offeredTiers(timeSensitiveAvailable)
                MenuPicker(
                    l10n("reminders.override.tier"), options,
                    override.tier?.let { TimeSensitiveAvailability.displayedTier(it, timeSensitiveAvailable) },
                    { tier ->
                        update { it.copy(tier = tier) }
                        if (tier == DeliveryTier.alarm) ReminderAlarmOptIn.enable(model, context)
                    },
                ) { tier -> tier?.let { tierTitles.getValue(it) } ?: inherit }
                FollowUpRows(
                    forOverride = true,
                    kind = FollowUpEditing.kind(override.followUp),
                    onKind = { kind -> update { it.copy(followUp = FollowUpEditing.override(kind, it.followUp)) } },
                    followUp = FollowUpEditing.followUp(override.followUp),
                    onFollowUp = { value -> update { it.copy(followUp = FollowUpOverride.Custom(value)) } },
                )
            }
        }
    }
}
