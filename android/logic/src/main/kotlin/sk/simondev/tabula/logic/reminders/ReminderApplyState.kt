package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.reminders.DropReason
import sk.simondev.tabula.core.reminders.PlannedAlarm
import sk.simondev.tabula.core.reminders.ReminderPlan
import sk.simondev.tabula.core.support.*
import java.time.Duration
import java.time.Instant
import java.util.UUID

// What the adapter remembers between runs: the last APPLIED plan (what is pending in the system right now), the ledger of loud-alarm ids it
// scheduled, and the alarm limit it learned from a refusal.

internal val uuidDecoder = JSONDecodable { json ->
    val text = Decode.string.fromJSON(json)
    parseUUID(text) ?: throw DecodingError("Invalid UUID '$text'")
}

/** A loud-alarm limit learned from the system refusing an alarm. The learned value expires and the default is tried again later. */
data class LearnedAlarmLimit(
    /** Planner alarms that were scheduled when the next one was refused (≥ 0). */
    val count: Int,
    val learnedAt: Instant,
) : JSONEncodable {
    /** The soft limit to plan with at [now]: the learned count while valid (never above [defaultLimit]), else [defaultLimit]. */
    fun softLimit(defaultLimit: Int, now: Instant): Int =
        if (now >= learnedAt && now < learnedAt + validity) minOf(defaultLimit, count) else defaultLimit

    override fun toJSON() = jsonObject("count" to count, "learnedAt" to learnedAt)

    companion object : JSONDecodable<LearnedAlarmLimit> {
        /** How long a learned limit is trusted. */
        val validity: Duration = Duration.ofHours(24)

        override fun fromJSON(json: JSONValue) = LearnedAlarmLimit(json.need("count", Decode.int), json.need("learnedAt", Decode.instant))
    }
}

/**
 * What rendered notification text depends on besides the plan: when any of it changes, every pending planner notification is replaced so its
 * language, date/time format and wording are current.
 */
data class ReminderRenderSignature(
    /** The app's chosen language. */
    val language: String,
    /** The formatter's locale identifier. */
    val localeIdentifier: String,
    /** `AppSettings.hourCycle.rawValue`. */
    val hourCycle: String,
    /** The plan's zone identifier. */
    val timeZoneIdentifier: String,
    /**
     * The loud alarms' button policy (`AlarmSecondaryAction.policyID`): the alarm diff compares planned values only, not buttons, so a policy
     * change must change the signature.
     */
    val alarmButtons: String? = null,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "language" to language, "localeIdentifier" to localeIdentifier, "hourCycle" to hourCycle, "timeZoneIdentifier" to timeZoneIdentifier,
        "alarmButtons" to alarmButtons,
    )

    companion object : JSONDecodable<ReminderRenderSignature> {
        override fun fromJSON(json: JSONValue) = ReminderRenderSignature(
            json.need("language", Decode.string), json.need("localeIdentifier", Decode.string), json.need("hourCycle", Decode.string),
            json.need("timeZoneIdentifier", Decode.string), json.opt("alarmButtons", Decode.string),
        )
    }
}

/** Counts and problems of one apply pass (debug screen, health check). */
data class ReminderApplyReport(
    val notificationsAdded: Int = 0,
    val notificationsRemoved: Int = 0,
    val notificationsUnchanged: Int = 0,
    val alarmsScheduled: Int = 0,
    val alarmsCancelled: Int = 0,
    val alarmsUnchanged: Int = 0,
    /** Snooze requests removed because their task/exam was completed or deleted. */
    val staleSnoozesRemoved: Int = 0,
    /** Add failures (id + message). */
    val notificationFailures: List<String> = emptyList(),
    /** Alarms that could not be scheduled (reminder ids). */
    val alarmFailures: List<String> = emptyList(),
    /** True when the system refused an alarm because of its limit in this run. */
    val alarmLimitReached: Boolean = false,
    /** In-progress (ringing / snoozed) alarms kept despite not being in the new plan. */
    val alarmsInProgressKept: Int = 0,
    /** True when the render signature changed and every planner notification was replaced. */
    val renderSignatureChanged: Boolean = false,
) : JSONEncodable {
    /** True when nothing had to change. */
    val isNoOp: Boolean
        get() = notificationsAdded == 0 && notificationsRemoved == 0 && alarmsScheduled == 0 && alarmsCancelled == 0 && staleSnoozesRemoved == 0

    /** The report of a run whose earlier pass was this one: work adds up, the state after the run is the later pass's. */
    internal fun followedBy(pass: ReminderApplyReport) = pass.copy(
        notificationsAdded = notificationsAdded + pass.notificationsAdded, notificationsRemoved = notificationsRemoved + pass.notificationsRemoved,
        alarmsScheduled = alarmsScheduled + pass.alarmsScheduled, alarmsCancelled = alarmsCancelled + pass.alarmsCancelled,
        staleSnoozesRemoved = staleSnoozesRemoved + pass.staleSnoozesRemoved,
        notificationFailures = notificationFailures + pass.notificationFailures,
        alarmLimitReached = alarmLimitReached || pass.alarmLimitReached,
        renderSignatureChanged = renderSignatureChanged || pass.renderSignatureChanged,
    )

    override fun toJSON() = jsonObject(
        "notificationsAdded" to notificationsAdded, "notificationsRemoved" to notificationsRemoved,
        "notificationsUnchanged" to notificationsUnchanged, "alarmsScheduled" to alarmsScheduled, "alarmsCancelled" to alarmsCancelled,
        "alarmsUnchanged" to alarmsUnchanged, "staleSnoozesRemoved" to staleSnoozesRemoved, "notificationFailures" to notificationFailures,
        "alarmFailures" to alarmFailures, "alarmLimitReached" to alarmLimitReached, "alarmsInProgressKept" to alarmsInProgressKept,
        "renderSignatureChanged" to renderSignatureChanged,
    )

    companion object : JSONDecodable<ReminderApplyReport> {
        override fun fromJSON(json: JSONValue): ReminderApplyReport {
            fun count(key: String) = json.need(key, Decode.int)
            return ReminderApplyReport(
                count("notificationsAdded"), count("notificationsRemoved"), count("notificationsUnchanged"), count("alarmsScheduled"),
                count("alarmsCancelled"), count("alarmsUnchanged"), count("staleSnoozesRemoved"),
                json.need("notificationFailures", Decode.list(Decode.string)), json.need("alarmFailures", Decode.list(Decode.string)),
                json.need("alarmLimitReached", Decode.bool), count("alarmsInProgressKept"), json.need("renderSignatureChanged", Decode.bool),
            )
        }
    }
}

/** The adapter's persisted state. */
data class AppliedReminderState(
    /**
     * The plan as applied: only notifications/alarms that are really pending (failed adds are left out so the next run retries them). Null =
     * nothing applied yet (first launch, lost state).
     */
    val plan: ReminderPlan? = null,
    /**
     * Alarm ids scheduled from plans that may still exist. Written **before** scheduling, so an alarm can never exist without being in the
     * ledger (a lost plan must not leave an orphan alarm ringing for a completed exam). Test alarms are never in it and therefore never
     * cancelled by the diff.
     */
    val alarmLedger: Set<UUID> = emptySet(),
    /**
     * Planner alarms that are past their fire time but still there (ringing, snoozed). Kept so a re-plan never cancels them unless their
     * task/exam is no longer open.
     */
    val activeAlarms: List<PlannedAlarm> = emptyList(),
    /** The render signature of the applied notifications (null before the first run). */
    val renderSignature: ReminderRenderSignature? = null,
    val learnedAlarmLimit: LearnedAlarmLimit? = null,
    val lastReport: ReminderApplyReport? = null,
    /** When the last run finished. */
    val lastRunAt: Instant? = null,
    /**
     * Moved reminders of applied plans whose time has passed, by ID, kept for a day: a reminder delivered at the start of a lesson block must
     * not come again during it.
     */
    val deliveredMoved: Map<String, Instant>? = null,
) : JSONEncodable {
    /** Notes the moved reminders of [plan] that are due by [now], before a new plan replaces it. */
    internal fun notingDelivered(now: Instant): AppliedReminderState {
        val recent = deliveredMoved.orEmpty().filterValues { it > now.minus(Duration.ofDays(1)) }
        val due = plan?.notifications.orEmpty().filter { it.movedByQuietHours && it.fireDate <= now }.associate { it.id.rawValue to it.fireDate }
        // Another reminder of the same item, moved to the same instant and left out for that, counts as delivered with it.
        val shown = (plan?.notifications.orEmpty().map { it.source to it.fireDate } + plan?.alarms.orEmpty().map { it.source to it.fireDate }).toSet()
        val merged = plan?.dropped.orEmpty().mapNotNull { item ->
            val fire = item.fireDate?.takeIf { it <= now && item.reason == DropReason.duplicate && (item.source to it) in shown }
            fire?.let { item.id.rawValue to it }
        }
        return copy(deliveredMoved = (recent + due + merged).ifEmpty { null })
    }

    override fun toJSON() = jsonObject(
        "version" to currentVersion, "plan" to plan, "alarmLedger" to alarmLedger.map { it.uuidString }.sorted(), "activeAlarms" to activeAlarms,
        "renderSignature" to renderSignature, "learnedAlarmLimit" to learnedAlarmLimit, "lastReport" to lastReport, "lastRunAt" to lastRunAt,
        "deliveredMoved" to deliveredMoved,
    )

    companion object : JSONDecodable<AppliedReminderState> {
        /** Bumped when the shape changes incompatibly (an unreadable state is treated as "nothing applied"). */
        const val currentVersion = 2

        override fun fromJSON(json: JSONValue): AppliedReminderState {
            val version = json.need("version", Decode.int)
            if (version != currentVersion) throw DecodingError("Reminder state version $version")
            return AppliedReminderState(
                json.opt("plan", ReminderPlan), json.need("alarmLedger", Decode.list(uuidDecoder)).toSet(),
                json.need("activeAlarms", Decode.list(PlannedAlarm)), json.opt("renderSignature", ReminderRenderSignature),
                json.opt("learnedAlarmLimit", LearnedAlarmLimit), json.opt("lastReport", ReminderApplyReport), json.opt("lastRunAt", Decode.instant),
                json.opt("deliveredMoved", Decode.map(Decode.instant)),
            )
        }

        /** The stored state, or null when there is none or it cannot be read. */
        fun decode(stored: String?): AppliedReminderState? = try {
            stored?.let { TabulaJSON.decode(this, it.toByteArray()) }
        } catch (_: DecodingError) {
            null
        }
    }
}

/**
 * Where [AppliedReminderState] lives. The app keeps `TabulaJSON.encodeToString(state)` in one preference (never in a cloud backup: it
 * describes this device's alarms) and reads it with [AppliedReminderState.decode].
 */
interface ReminderStateStore {
    fun load(): AppliedReminderState?
    fun save(state: AppliedReminderState)
}

/** In memory (tests, `-TabulaSeed`). */
class InMemoryReminderStateStore(@Volatile private var state: AppliedReminderState? = null) : ReminderStateStore {
    override fun load(): AppliedReminderState? = state
    override fun save(state: AppliedReminderState) { this.state = state }
}
