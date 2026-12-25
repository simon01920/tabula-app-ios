package sk.simondev.tabula.reminders

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.settings.startSafely
import sk.simondev.tabula.state.AppModel

// Shared building blocks of the reminder screens: offset list and editor, follow-up rows, quiet-hours rows, tier radio rows and
// the loud-alarm opt-in. Used by the rule editor, the settings list and `ReminderOverrideSection`. Texts with arguments are
// rendered by `model.renderer` (one catalog format each), never built from fragments.

/** Text of a [LocalizedText] (key + typed arguments) in the user's language. */
@Composable
fun RenderedText(text: LocalizedText, modifier: Modifier = Modifier, color: Color = Color.Unspecified) =
    Text(appModel.renderer.string(text), modifier, color = color)

/** Whether the app's clock is 24-hour (setting, else the device). */
val AppModel.uses24HourClock: Boolean get() = formatter.locale.getUnicodeLocaleType("hc") != "h12"

object ReminderAlarmOptIn {
    /** Turns the loud-alarm policy on and opens the system page for what is still missing (explicit user action only). */
    fun enable(model: AppModel, context: Context): AlarmAuthorization {
        if (!model.settings.alarmPolicy.isEnabled) {
            model.apply(DatabaseMutation.settings { it.copy(alarmPolicy = it.alarmPolicy.copy(isEnabled = true)) })
        }
        if (model.environment.seed == null) ReminderSystemState.alarmSettings(context)?.let(context::startSafely)
        return ReminderSystemState.alarmAuthorization(context)
    }
}

// Offsets

/**
 * The offsets of a rule or override as rows: each opens an editor, a swipe removes, a menu adds. Place inside a `Section`.
 */
@Composable
fun ReminderOffsetsRows(offsets: List<ReminderOffset>, onChange: (List<ReminderOffset>) -> Unit) {
    val model = appModel
    val delete = l10n("system.delete")
    offsets.forEachIndexed { index, offset ->
        if (ReminderOffsetEditing.kind(offset) != null) {
            SwipeActions(trailing = listOf(SwipeAction(delete, "trash", Color.red) { onChange(offsets.filterIndexed { i, _ -> i != index }) }), trailingFullSwipe = true) {
                NavigationLink({
                    ReminderOffsetEditorView(offset) { new -> onChange(offsets.mapIndexed { i, old -> if (i == index) new else old }) }
                }) { RenderedText(ReminderOffsetEditing.text(offset), Modifier.heightIn(min = 44.dp).wrapContentHeight()) }
            }
        } else {
            SwipeActions(trailing = listOf(SwipeAction(delete, "trash", Color.red) { onChange(offsets.filterIndexed { i, _ -> i != index }) }), padded = true) {
                RenderedText(ReminderOffsetEditing.text(offset), Modifier.heightIn(min = 44.dp).wrapContentHeight(), Color.secondary)
            }
        }
    }
    val custom = l10n("reminders.offsets.addCustom")
    Menu({
        for (preset in ReminderOffsetEditing.availablePresets(offsets)) {
            MenuItem(model.renderer.string(ReminderOffsetEditing.text(preset))) { onChange(ReminderOffsetEditing.adding(preset, offsets)) }
        }
        MenuItem(custom) { onChange(ReminderOffsetEditing.adding(ReminderOffset.MinutesBefore(30), offsets)) }
    }) { Box(Modifier.heightIn(min = 44.dp), Alignment.CenterStart) { Label(l10n("reminders.offsets.add"), "plus.circle", color = Color.ink) } }
}

/** Edits one offset: kind picker, amount stepper, clock time for "days before". */
@Composable
fun ReminderOffsetEditorView(offset: ReminderOffset, onChange: (ReminderOffset) -> Unit) {
    val model = appModel
    NavigationPage(l10n("reminders.offset.title")) {
        Form {
            Section(footer = l10n("reminders.offset.footer")) {
                val kinds = ReminderOffsetKind.entries.associateWith { l10n(it.titleKey) }
                MenuPicker(
                    l10n("reminders.offset.kind"), ReminderOffsetKind.entries, ReminderOffsetEditing.kind(offset) ?: ReminderOffsetKind.minutesBefore,
                    { onChange(ReminderOffsetEditing.converting(offset, it)) },
                ) { kinds.getValue(it) }
                if (offset is ReminderOffset.MinutesBefore) {
                    val range = ReminderOffsetEditing.minutesRange
                    val step = if (offset.minutes >= 60) 15 else 5
                    fun set(value: Int) = onChange(ReminderOffset.MinutesBefore(value.coerceIn(range)))
                    Stepper(
                        { set(offset.minutes - step) }, { set(offset.minutes + step) },
                        canDecrement = offset.minutes > range.first, canIncrement = offset.minutes < range.last,
                        valueText = model.renderer.string(ReminderOffsetEditing.text(offset)),
                    ) { RenderedText(ReminderOffsetEditing.text(offset)) }
                } else if (offset is ReminderOffset.DaysBefore) {
                    val range = ReminderOffsetEditing.daysRange
                    fun set(value: Int) = onChange(ReminderOffset.DaysBefore(value.coerceIn(range), at = offset.at))
                    Stepper(
                        { set(offset.days - 1) }, { set(offset.days + 1) },
                        canDecrement = offset.days > range.first, canIncrement = offset.days < range.last,
                        valueText = model.renderer.string(ReminderOffsetEditing.text(offset)),
                    ) { RenderedText(ReminderOffsetEditing.text(offset)) }
                    TimePicker(l10n("reminders.offset.time"), offset.at, { onChange(ReminderOffset.DaysBefore(offset.days, at = it)) }, model.uses24HourClock)
                }
            }
        }
    }
}

// Follow-up

/** The follow-up picker and its detail row. [kind] and [followUp] adapt rules and overrides to one control. */
@Composable
fun FollowUpRows(forOverride: Boolean, kind: FollowUpMenuKind, onKind: (FollowUpMenuKind) -> Unit, followUp: FollowUp?, onFollowUp: (FollowUp) -> Unit) {
    val model = appModel
    val titles = FollowUpMenuKind.entries.associateWith { l10n(it.titleKey) }
    MenuPicker(l10n("reminders.followUp.title"), FollowUpEditing.options(forOverride, kind), kind, onKind) { titles.getValue(it) }
    if (followUp is FollowUp.AfterMinutes) {
        MenuPicker(
            l10n("reminders.followUp.delay"), FollowUpEditing.minuteOptions(followUp.minutes), followUp.minutes,
            { onFollowUp(FollowUp.AfterMinutes(it)) },
        ) { model.renderer.string(FollowUpEditing.delayText(it)) }
    } else if (followUp is FollowUp.NextMorning) {
        TimePicker(l10n("reminders.followUp.time"), followUp.at, { onFollowUp(FollowUp.NextMorning(at = it)) }, model.uses24HourClock)
    }
}

// Quiet hours

/**
 * The quiet-hours switch and its start / end times. Time changes are kept in a local draft ([QuietHoursDraft]) and written once:
 * shortly after the last change, when the rows disappear or when the app leaves the front. The switch writes at once.
 */
@Composable
fun QuietHoursRows(toggleKey: String, quietHours: QuietHours?, onChange: (QuietHours?) -> Unit) {
    val model = appModel
    val draft = remember { QuietHoursDraft() }
    var revision by remember { mutableIntStateOf(0) }
    val stored by rememberUpdatedState(quietHours)
    val write by rememberUpdatedState(onChange)
    fun commit() {
        val commit = draft.take(stored)
        if (commit is QuietHoursDraft.Commit.Write) write(commit.value)
        revision++
    }
    // A time edit restarts the pause; the switch empties the draft.
    var edits by remember { mutableIntStateOf(0) }
    LaunchedEffect(edits) {
        if (edits == 0) return@LaunchedEffect
        delay(QuietHoursDraft.commitDelay)
        commit()
    }
    DisposableEffect(Unit) { onDispose { commit() } }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { commit() }

    val shown = revision.let { draft.shown(quietHours) }
    fun edit(value: QuietHours) {
        draft.edit(value)
        edits++
        revision++
    }
    Toggle(l10n(toggleKey), shown != null, { on ->
        val value = if (on) shown ?: ReminderRuleEditing.defaultQuietHours else null
        draft.take(quietHours)   // a pending time edit is part of the new value or replaced by it
        if (value != quietHours) onChange(value)
        revision++
    }, Modifier.heightIn(min = 44.dp))
    if (shown != null) {
        TimePicker(l10n("reminders.quiet.start"), shown.start, { edit(QuietHours(start = it, end = shown.end)) }, model.uses24HourClock)
        TimePicker(l10n("reminders.quiet.end"), shown.end, { edit(QuietHours(start = shown.start, end = it)) }, model.uses24HourClock)
    }
}

// Tier

/** One selectable tier with its honest explanation (title + detail, check mark when selected). */
@Composable
fun ReminderTierRow(tier: DeliveryTier, isSelected: Boolean, isAvailable: Boolean = true, action: () -> Unit) {
    TapRow(action, Modifier.semantics(mergeDescendants = true) { selected = isSelected }, enabled = isAvailable) {
        Row(Modifier.heightIn(min = 44.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.width(28.dp), Alignment.Center) { Icon(ReminderTierInfo.symbolName(tier)) }
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Text(l10n(ReminderTierInfo.titleKey(tier)), font = Font.headline)
                Text(l10n(ReminderTierInfo.detailKey(tier)), font = Font.subheadline, color = Color.secondary)
                if (!isAvailable) Text(l10n("reminders.tier.proOnly"), font = Font.subheadline, color = Color.secondary)
            }
            if (isSelected) Icon("checkmark", color = Color.ink)
        }
    }
}
