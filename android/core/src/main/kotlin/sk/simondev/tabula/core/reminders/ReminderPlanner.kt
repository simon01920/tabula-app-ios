package sk.simondev.tabula.core.reminders

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.LessonIntervals
import sk.simondev.tabula.core.support.EncodingError
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.compareScalars

object ReminderPlanner {
    fun plan(input: PlannerInput): ReminderPlan = Engine(input).run()
}

private class Engine(private val input: PlannerInput) {
    private val context = input.context
    private val now = input.now
    private val today: LocalDate
    private val horizonEnd: Instant
    private val replanBeforeHorizon: Instant
    private val rulesByTarget: Map<ReminderTarget, List<ReminderRule>> =
        input.rules.filter { !it.isDeleted && it.isEnabled }.sortedBy { it.id }.groupBy { it.target }
    private val lessonsByID: Map<OccurrenceID, ResolvedLesson> =
        input.lessons.filter { it.status != ResolvedLesson.Status.cancelled }.distinctBy { it.id }.associateBy { it.id }

    /** Quiet windows of "Quiet During Lessons"; empty when it is off. */
    private val lessonWindows = if (input.settings.quietDuringLessons == true) LessonIntervals.merged(input.lessons) else emptyList()

    private var candidates: List<Candidate> = emptyList()
    private val dropped = ArrayList<DroppedReminder>()
    private val seenKeys = HashSet<String>()
    private val overflow = ArrayList<ReminderID>()

    init {
        val local = context.local(now)
        today = local.date
        val days = maxOf(1, input.horizonDays)
        horizonEnd = context.date(today.adding(days = days), local.time)
        replanBeforeHorizon = if (days >= 2) context.date(today.adding(days = days - 1), local.time) else horizonEnd
    }

    fun run(): ReminderPlan {
        val placed = ArrayList<Candidate>()
        for (item in collectItems()) for (rule in appliedRules(item)) planRule(rule, item, placed)
        candidates = placed.filter { it.fire > now && it.fire <= horizonEnd }
        deduplicate()
        applyAlarmSoftLimit()
        applyTimeSensitivePolicy()
        return finish()
    }

    // Items

    private fun collectItems(): List<PlanItem> {
        val items = ArrayList<PlanItem>()
        for (task in input.tasks) {
            if (task.isDeleted || task.isCompleted) continue
            // No due date, or a due kind from a newer version (`TaskDue.Unknown`): undated, no reminders.
            val due = task.due ?: continue
            val date = due.date ?: continue
            val source = ReminderSource.Task(task.id)
            val target = ReminderTarget(task.kind.rawValue)
            val link = task.linkedLesson
            val time = due.time ?: link?.takeIf { it.date == date }?.let { lessonsByID[OccurrenceID.lesson(it.lessonID, on = date)]?.startTime }
            items += item(source, target, date, time, task.reminderOverride) { fire, isFollowUp ->
                ReminderContentBuilder.task(task.title, date, due.time, fire, isFollowUp, start = task.studyStart)
            }
        }
        for (exam in input.exams) {
            if (exam.isDeleted || exam.isCompleted) continue
            items += item(ReminderSource.Exam(exam.id), ReminderTarget.exam, exam.date, exam.start, exam.reminderOverride) { fire, isFollowUp ->
                ReminderContentBuilder.exam(exam.title, exam.date, exam.start, exam.room, fire, isFollowUp)
            }
        }
        for (lesson in lessonsByID.values.sortedBy { it.id }) {
            items += item(ReminderSource.Lesson(lesson.id), ReminderTarget.lesson, lesson.date, lesson.startTime, null) { fire, _ ->
                ReminderContentBuilder.lesson(lesson, fire)
            }
        }
        for (day in input.packTonight) {
            if (day.itemCount <= 0) continue
            items += item(ReminderSource.PackTonight(day.date), ReminderTarget.packTonight, day.date, day.firstLessonStart, null) { fire, _ ->
                ReminderContentBuilder.packTonight(day, fire)
            }
        }
        return items
    }

    /** Without a [time] the item is anchored in the morning and may still remind until its day ends. */
    private fun item(
        source: ReminderSource, target: ReminderTarget, date: LocalDate, time: LocalTime?, override: ReminderOverride?,
        content: (LocalDate, Boolean) -> ReminderContent,
    ): PlanItem {
        val anchorTime = time ?: input.dateOnlyAnchorTime
        val anchor = context.date(date, anchorTime)
        val deadline = if (time != null) anchor else context.startOfDay(date.adding(days = 1))
        return PlanItem(source, target, date, anchorTime, anchor, deadline, override, content)
    }

    // Rules

    private fun appliedRules(item: PlanItem): List<AppliedRule> {
        val override = item.override
        if (item.deadline <= now || override?.isEnabled == false) return emptyList()
        val custom = (override?.followUp as? FollowUpOverride.Custom)?.followUp
        val matching = rulesByTarget[item.target].orEmpty()
        if (matching.isEmpty()) {
            val offsets = override?.offsets ?: return emptyList()
            return listOf(AppliedRule(null, offsets, override.tier ?: DeliveryTier.standard, custom, null, RuleOrigin.user))
        }
        return matching.map { rule ->
            AppliedRule(
                rule.id, override?.offsets ?: rule.offsets, override?.tier ?: rule.tier,
                if (override?.followUp == FollowUpOverride.None) null else custom ?: rule.followUp, rule.quietHours,
                if (override?.tier != null) RuleOrigin.user else rule.origin,
            )
        }
    }

    // Primaries and follow-ups

    private fun planRule(rule: AppliedRule, item: PlanItem, placed: MutableList<Candidate>) {
        for (offset in rule.offsets) {
            var wallClock = "${item.date.isoString}T${item.anchorTime.isoString}"
            val descriptor: String
            var nominal: Instant? = null
            when (offset) {
                is ReminderOffset.MinutesBefore -> {
                    descriptor = "m${offset.minutes}"
                    if (offset.minutes >= 0) nominal = representable(item.anchor, -offset.minutes * 60L)
                }
                is ReminderOffset.DaysBefore -> {
                    descriptor = "d${offset.days}@${offset.at.isoString}"
                    val date = if (offset.days >= 0) item.date.addingIfValid(days = -offset.days) else null
                    if (date != null) {
                        wallClock = "${date.isoString}T${offset.at.isoString}"
                        nominal = context.date(date, offset.at)
                    }
                }
                is ReminderOffset.Unknown -> descriptor = "u:" + canonicalJSON(offset.raw)
            }
            val key = listOf("r1", item.source.rawValue, rule.ruleKey, descriptor, wallClock).joinToString("|")
            // The very same reminder generated twice (an offset listed twice, an item passed twice) is one reminder.
            if (!seenKeys.add(key)) continue
            val id = ReminderID.make(key)
            if (nominal == null) {
                if (item.anchor <= horizonEnd) {
                    val reason = if (offset is ReminderOffset.Unknown) DropReason.unsupportedOffset else DropReason.invalidOffset
                    drop(id, item, rule, null, isFollowUp = false, reason)
                }
                continue
            }
            val primary = place(id, key, item, rule, nominal, isFollowUp = false, placed) ?: continue
            if (item.source.isCompletable && rule.followUp != null) planFollowUp(rule.followUp, primary, item, rule, placed)
        }
    }

    private fun planFollowUp(followUp: FollowUp, primary: Candidate, item: PlanItem, rule: AppliedRule, placed: MutableList<Candidate>) {
        val descriptor: String
        var nominal: Instant? = null
        when (followUp) {
            is FollowUp.AfterMinutes -> {
                descriptor = "a${followUp.minutes}"
                if (followUp.minutes > 0) nominal = representable(primary.fire, followUp.minutes * 60L)
            }
            is FollowUp.NextMorning -> {
                descriptor = "n${followUp.at.isoString}"
                nominal = context.localDate(primary.fire).addingIfValid(days = 1)?.let { context.date(it, followUp.at) }
            }
            is FollowUp.Unknown -> descriptor = "u:" + canonicalJSON(followUp.raw)
        }
        val key = primary.key + "|f|" + descriptor
        if (!seenKeys.add(key)) return
        val id = ReminderID.make(key)
        if (nominal == null) {
            if (primary.fire > now && primary.fire <= horizonEnd) {
                drop(id, item, rule, null, isFollowUp = true, if (followUp.isKnown) DropReason.invalidOffset else DropReason.unsupportedOffset)
            }
            return
        }
        place(id, key, item, rule, nominal, isFollowUp = true, placed)
    }

    private fun place(
        id: ReminderID, key: String, item: PlanItem, rule: AppliedRule, nominal: Instant, isFollowUp: Boolean, placed: MutableList<Candidate>,
    ): Candidate? {
        var tier = rule.requestedTier.effective
        val changes = ArrayList<TierChangeReason>()
        if (!rule.requestedTier.isKnown) changes += TierChangeReason.unknownTier
        if (tier == DeliveryTier.alarm) {
            alarmBlocker(isFollowUp, rule.origin)?.let {
                tier = DeliveryTier.timeSensitive
                changes += it
            }
        }
        val windows = listOfNotNull(input.settings.globalQuietHours.takeIf { tier != DeliveryTier.alarm }, rule.quietHours)
        var (fire, moved) = QuietHoursShift.apply(nominal, windows, context, if (tier == DeliveryTier.alarm) emptyList() else lessonWindows)
        if (fire > item.deadline && tier != DeliveryTier.alarm && item.source.isCompletable) {
            // Quiet lessons lose no reminder of a task or exam: too late after the lessons → when they start, or, when that has passed, at the
            // time it would have without them (unless it was delivered at the start already).
            val plain = QuietHoursShift.apply(nominal, windows, context).first
            val block = lessonWindows.firstOrNull { it.start <= plain && plain < it.end }
            if (plain <= item.deadline && block != null) {
                val startIsFree = !QuietHoursShift.apply(block.start, windows, context).second
                fire = if (startIsFree && (block.start > now || id in input.deliveredEarly)) block.start else plain
                moved = fire != nominal
            }
        }
        if (fire > item.deadline) {
            if (nominal > now && nominal <= horizonEnd) {
                val reason = if (moved && nominal <= item.deadline) DropReason.quietHoursAfterDue else DropReason.afterDue
                drop(id, item, rule, fire, isFollowUp, reason)
            }
            return null
        }
        return Candidate(id, key, item, rule.ruleID, rule.requestedTier, tier, changes, fire, moved, isFollowUp).also { placed += it }
    }

    private fun alarmBlocker(isFollowUp: Boolean, origin: RuleOrigin): TierChangeReason? {
        val policy = input.settings.alarmPolicy
        return when {
            isFollowUp -> TierChangeReason.followUpNeverAlarm
            origin == RuleOrigin.preset && !policy.allowsPresetRules -> TierChangeReason.presetRuleAlarm
            !policy.isEnabled -> TierChangeReason.alarmsDisabled
            !input.canScheduleAlarms -> TierChangeReason.alarmsUnavailable
            else -> null
        }
    }

    private fun drop(id: ReminderID, item: PlanItem, rule: AppliedRule, fire: Instant?, isFollowUp: Boolean, reason: DropReason) {
        dropped += DroppedReminder(id, item.source, rule.ruleID, fire, isFollowUp, reason)
    }

    private fun drop(candidate: Candidate, reason: DropReason) {
        dropped += DroppedReminder(candidate.id, candidate.item.source, candidate.ruleID, candidate.fire, candidate.isFollowUp, reason)
    }

    // Window-wide passes

    /** One reminder per item and instant: the loudest, then a primary, then the lowest ID. */
    private fun deduplicate() {
        val keep = HashSet<ReminderID>()
        for (group in candidates.groupBy { it.item.source to it.fire }.values) {
            val ranked = group.sortedWith(compareByDescending(Candidate::tier).thenBy { it.isFollowUp }.thenBy { it.id })
            keep += ranked[0].id
            ranked.drop(1).forEach { drop(it, DropReason.duplicate) }
        }
        candidates = candidates.filter { it.id in keep }
    }

    private fun applyAlarmSoftLimit() {
        for (candidate in candidates.filter { it.tier == DeliveryTier.alarm }.sortedWith(scheduleOrder).drop(maxOf(0, input.alarmSoftLimit))) {
            candidate.tier = DeliveryTier.timeSensitive
            candidate.changes += TierChangeReason.alarmLimitReached
            overflow += candidate.id
        }
    }

    private fun applyTimeSensitivePolicy() {
        val policy = input.settings.timeSensitivePolicy
        val maxLead = Duration.ofMinutes(maxOf(0, policy.maxLeadMinutes).toLong())
        for (candidate in candidates) {
            if (candidate.tier != DeliveryTier.timeSensitive) continue
            candidate.changes += when {
                !policy.isEnabled -> TierChangeReason.timeSensitiveDisabled
                Duration.between(candidate.fire, candidate.item.anchor) > maxLead -> TierChangeReason.leadTimeTooLong
                else -> continue
            }
            candidate.tier = DeliveryTier.standard
        }
    }

    // Output

    private fun finish(): ReminderPlan {
        val (alarmCandidates, notificationCandidates) = candidates.sortedWith(scheduleOrder).partition { it.tier == DeliveryTier.alarm }
        val available = input.budget.available
        val overBudget = notificationCandidates.drop(available)
        overBudget.forEach { drop(it, DropReason.budget) }
        val notifications = notificationCandidates.take(available).map(::makeNotification)
        val alarms = alarmCandidates.map(::makeAlarm)

        var next = replanBeforeHorizon
        (notifications.map { it.fireDate } + alarms.map { it.fireDate }).maxOrNull()?.let { next = minOf(next, it) }
        val sources = notifications.map { it.source } + alarms.map { it.source } + dropped.map { it.source }
        if (sources.any { !it.isCompletable }) next = minOf(next, context.startOfDay(today.adding(days = 1)))
        return ReminderPlan(
            now, horizonEnd, notifications, alarms,
            dropped.sortedWith(compareBy<DroppedReminder, Instant?>(nullsLast()) { it.fireDate }.thenBy { it.id }
                .thenComparing { a, b -> compareScalars(a.reason.name, b.reason.name) }),
            overBudget.isNotEmpty(), overflow.sorted(), next,
        )
    }

    private fun makeNotification(candidate: Candidate): PlannedNotification {
        val local = context.local(candidate.fire)
        val source = candidate.item.source
        return PlannedNotification(
            candidate.id, candidate.fire, local, candidate.requestedTier, candidate.tier, candidate.changes,
            candidate.item.content(local.date, candidate.isFollowUp), source.threadID, source.category, source, candidate.ruleID,
            candidate.isFollowUp, candidate.moved, candidate.item.target,
        )
    }

    private fun makeAlarm(candidate: Candidate): PlannedAlarm {
        val local = context.local(candidate.fire)
        return PlannedAlarm(
            candidate.id, StableHash.uuid(candidate.key), candidate.fire, local, candidate.item.content(local.date, false),
            candidate.item.source, candidate.ruleID, candidate.moved,
        )
    }

    companion object {
        /** [date] plus [seconds], or null when a hostile offset leaves the persistable years. */
        private fun representable(date: Instant, seconds: Long): Instant? = try {
            date.plusSeconds(seconds).takeIf { TabulaJSON.checkedMilliseconds(it) != null }
        } catch (_: DateTimeException) {
            null
        }

        private fun canonicalJSON(value: JSONValue): String = try {
            TabulaJSON.encodeToString(value)
        } catch (_: EncodingError) {
            "?"
        }

        private val scheduleOrder = compareBy(Candidate::fire).thenByDescending { it.tier }.thenBy { it.id }
    }
}

// Engine values

private class PlanItem(
    val source: ReminderSource, val target: ReminderTarget, val date: LocalDate, val anchorTime: LocalTime, val anchor: Instant,
    val deadline: Instant, val override: ReminderOverride?,
    /** The text for a fire date, as primary or follow-up. */
    val content: (LocalDate, Boolean) -> ReminderContent,
)

private class AppliedRule(
    val ruleID: EntityID<ReminderRule>?, val offsets: List<ReminderOffset>, val requestedTier: DeliveryTier, val followUp: FollowUp?,
    val quietHours: QuietHours?, val origin: RuleOrigin,
) {
    val ruleKey: String get() = ruleID?.uuidString ?: "override"
}

private class Candidate(
    val id: ReminderID, val key: String, val item: PlanItem, val ruleID: EntityID<ReminderRule>?, val requestedTier: DeliveryTier,
    var tier: DeliveryTier, val changes: MutableList<TierChangeReason>, val fire: Instant, val moved: Boolean, val isFollowUp: Boolean,
)

val ReminderSource.threadID: String
    get() = when (this) {
        is ReminderSource.Task, is ReminderSource.Exam -> rawValue
        is ReminderSource.Lesson -> "lessons"
        is ReminderSource.PackTonight -> "packTonight"
    }

val ReminderSource.category: ReminderCategory
    get() = when (this) {
        is ReminderSource.Task -> ReminderCategory.task
        is ReminderSource.Exam -> ReminderCategory.exam
        is ReminderSource.Lesson -> ReminderCategory.lesson
        is ReminderSource.PackTonight -> ReminderCategory.packTonight
    }

// Quiet hours

object QuietHoursShift {
    /** [instant] moved to the end of every window it falls into, and whether it moved. [lessons]: merged lesson intervals, further windows. */
    fun apply(
        instant: Instant, windows: List<QuietHours>, context: CalendarContext, lessons: List<DateInterval> = emptyList(),
    ): Pair<Instant, Boolean> {
        val active = windows.filter { it.start != it.end }
        var current = instant
        for (round in 0 until 8) {
            val before = current
            lessons.firstOrNull { it.start <= current && current < it.end }?.let { current = it.end }
            for (window in active) {
                val local = context.local(current)
                if (local.time !in window) continue
                val endDate = if (window.spansMidnight && local.time >= window.start) local.date.adding(days = 1) else local.date
                // In a fall-back overlap the window end can occur twice; take the first occurrence after `current`
                // (inside the repeated hour the earlier one may already be past).
                val resolution = context.resolve(endDate, window.end)
                val end = if (resolution is CalendarContext.Resolution.Repeated && resolution.earlier <= current) resolution.later else resolution.date
                if (end > current) current = end
            }
            if (current == before) break
        }
        return current to (current != instant)
    }
}
