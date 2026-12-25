package sk.simondev.tabula.logic.settings

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.theme.PalettePack
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.util.Locale

// Pure logic behind the settings screens. Everything reads the existing entities and writes through `DatabaseMutation`.

/** The Time Sensitive tier is offered only where the system reports support. */
object TimeSensitiveAvailability {
    /** Not supported, unknown and "health not read yet" (null) are all "not available": the tier is hidden and nothing is promised. */
    fun isAvailable(state: NotificationSettingState?): Boolean =
        state == NotificationSettingState.enabled || state == NotificationSettingState.disabled

    /** The tiers the delivery picker offers, quietest first. Loud alarms are a separate gate. */
    fun offeredTiers(timeSensitiveAvailable: Boolean): List<DeliveryTier> =
        ReminderTierInfo.choices.filter { it != DeliveryTier.timeSensitive || timeSensitiveAvailable }

    /**
     * The tier a rule is DISPLAYED with. A rule that saved Time Sensitive keeps working (no data change); where the tier is unavailable it is
     * shown, and planned by the system, as Standard.
     */
    fun displayedTier(stored: DeliveryTier, timeSensitiveAvailable: Boolean): DeliveryTier =
        if (needsDowngradeFootnote(stored, timeSensitiveAvailable)) DeliveryTier.standard else stored.effective

    /** True when the footnote "was Time Sensitive, shown as Standard" applies. */
    fun needsDowngradeFootnote(stored: DeliveryTier, timeSensitiveAvailable: Boolean): Boolean =
        stored.effective == DeliveryTier.timeSensitive && !timeSensitiveAvailable

    internal val keys = listOf("reminders.tier.timeSensitive.unavailable")
}

/** Which health rows are user-fixable warnings and which are technical. */
object ReminderHealthTriage {
    /**
     * A warning or problem the user can do something about: a permission, a system setting or battery saver. Rows that are only app-side
     * limits carry no action and are not counted.
     */
    fun isUserFixable(item: ReminderHealthItem): Boolean =
        item.status >= ReminderHealthStatus.warning && (item.kind == ReminderHealthItem.Kind.lowPower || item.action != null)

    /** The Time Sensitive row of a build or device without support: nothing to show at all. */
    fun isHidden(item: ReminderHealthItem): Boolean =
        item.kind == ReminderHealthItem.Kind.timeSensitive && item.status == ReminderHealthStatus.warning && item.action == null

    /** Informational rows for the collapsed "Technical details" group. */
    fun isTechnical(item: ReminderHealthItem): Boolean = when (item.kind) {
        ReminderHealthItem.Kind.pending, ReminderHealthItem.Kind.saturation, ReminderHealthItem.Kind.alarmOverflow,
        ReminderHealthItem.Kind.hiddenApp, ReminderHealthItem.Kind.silentMode -> true
        ReminderHealthItem.Kind.alarms -> item.status == ReminderHealthStatus.warning && item.action == null // "not available on this device"
        else -> false
    }

    /** The rows of the main list, in display order. */
    fun checks(items: List<ReminderHealthItem>): List<ReminderHealthItem> = items.filter { !isHidden(it) && !isTechnical(it) }

    /** The rows of the collapsed "Technical details" group, in display order. */
    fun technical(items: List<ReminderHealthItem>): List<ReminderHealthItem> = items.filter { !isHidden(it) && isTechnical(it) }

    /** The status of the summary: the worst user-fixable row, else `ok`. App-side limits never raise it. */
    fun summaryStatus(items: List<ReminderHealthItem>): ReminderHealthStatus = ReminderHealthCheck.overall(items.filter(::isUserFixable))

    /** True when the Reminders list should show the attention banner. */
    fun needsAttention(items: List<ReminderHealthItem>): Boolean = summaryStatus(items) >= ReminderHealthStatus.warning

    /** Extra button for rows that only point to a system screen (Do Not Disturb). */
    fun fallbackAction(item: ReminderHealthItem): ReminderHealthAction? =
        item.action ?: if (item.kind == ReminderHealthItem.Kind.focus) ReminderHealthAction.openAppSettings else null

    /** Keys the accessible status labels use. */
    internal val keys = ReminderHealthStatus.entries.map(ReminderHealthPresentation::statusKey)
}

/** "Apply to All Subjects": maps subject colours onto the chosen palette by index. */
object PaletteRemap {
    /** Index of [of]'s colour in the first built-in pack that contains it; null for custom colours. */
    internal fun packIndex(of: Subject): Int? =
        PalettePack.all.firstNotNullOfOrNull { pack -> pack.colors.indexOfFirst { it.value == of.color }.takeIf { it >= 0 } }

    /**
     * The NEW versions of the subjects whose colour changes when every live subject takes [to]'s colour at the same index (a subject with a
     * custom colour uses its position in the timetable's display order). Only timetables that follow the app's palette: one with its own
     * palette keeps it.
     */
    fun remapped(database: TabulaDatabase, to: PalettePack, locale: Locale): List<Subject> =
        database.timetables.filter { !it.isDeleted && it.palettePackID == null }.flatMap { timetable ->
            SubjectOrder.live(database, timetable.id, locale).mapIndexedNotNull { position, subject ->
                val target = to.colors[(packIndex(subject) ?: position) % to.colors.size]
                if (target.value == subject.color) null
                // A palette-name key follows the colour; a name the user wrote stays.
                else subject.copy(color = target.value, colorName = subject.colorName as? TextValue.Literal ?: TextValue.Key(target.nameKey))
            }
        }

    /**
     * Undo of a remap: the CURRENT live subjects with only `color` and `colorName` set back from [originals] (edits made since are kept;
     * subjects deleted since are skipped). Unchanged ones are left out.
     */
    fun restored(originals: List<Subject>, database: TabulaDatabase): List<Subject> = originals.mapNotNull { original ->
        val current = database.subjects.firstOrNull { it.id == original.id && !it.isDeleted }
        current?.copy(color = original.color, colorName = original.colorName)?.takeIf { it != current }
    }

    /** One batch of stamped upserts; null when nothing changes. */
    fun mutation(subjects: List<Subject>, label: String = "apply palette"): DatabaseMutation? =
        if (subjects.isEmpty()) null else DatabaseMutation.batch(subjects.map { DatabaseMutation.upsert(it) }, label)
}

/** The trailing values of the Settings list rows. */
object SettingsSummaries {
    /** Catalog key of a time-format value ("System", "12-hour", "24-hour"). */
    fun hourCycleKey(hourCycle: HourCycle): String = "settings.calendar.hourcycle.${HourCycleChoice.of(hourCycle)}"

    /** Number of periods of the timetable's default bell schedule, null for a timetable without one (the row then has no value). */
    fun periodCount(of: Timetable, database: TabulaDatabase): Int? = (of.timeStructure as? TimeStructure.BellSchedule)?.let { structure ->
        database.bellSchedules.firstOrNull { it.id == structure.defaultID && !it.isDeleted }?.periods?.size
    }

    /** Live subjects of one timetable. */
    fun subjectCount(of: EntityID<Timetable>, database: TabulaDatabase): Int =
        database.subjects.count { !it.isDeleted && it.timetableID == of }

    /** Reminder kinds with an enabled rule. */
    fun enabledReminderKinds(rules: List<ReminderRule>): Int =
        ReminderRuleDefaults.targets.count { ReminderRuleDefaults.rule(it, rules)?.isEnabled == true }

    internal val keys = HourCycleChoice.entries.map { hourCycleKey(it.hourCycle) }
}
