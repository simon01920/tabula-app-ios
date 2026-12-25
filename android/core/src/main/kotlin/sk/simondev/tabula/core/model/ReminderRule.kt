package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

/**
 * A reminder rule: for a target kind, fire at these offsets before the due/start time, with this tier. Presets create rules
 * with `origin == preset` and never use the alarm tier; the UI switches [origin] to `user` when the user edits a rule.
 */
data class ReminderRule(
    override val id: EntityID<ReminderRule>,
    override val meta: EntityMeta,
    val target: ReminderTarget,
    val offsets: List<ReminderOffset>,
    /** Second reminder if the item is still not completed. */
    val followUp: FollowUp? = null,
    val tier: DeliveryTier = DeliveryTier.standard,
    /** Rule-specific quiet hours (in addition to `AppSettings.globalQuietHours`). */
    val quietHours: QuietHours? = null,
    /** Off rules are kept but plan nothing. */
    val isEnabled: Boolean = true,
    val origin: RuleOrigin = RuleOrigin.user,
) : SyncEntity {
    override val entityType get() = EntityType.reminderRule
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "target" to target, "offsets" to offsets, "followUp" to followUp, "tier" to tier,
        "quietHours" to quietHours, "isEnabled" to isEnabled, "origin" to origin,
    )

    companion object : SyncEntityType<ReminderRule> {
        override val entityType = EntityType.reminderRule
        override fun fromJSON(json: JSONValue) = ReminderRule(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            target = json.need("target", ReminderTarget),
            offsets = json.need("offsets", Decode.list(ReminderOffset)),
            followUp = json.opt("followUp", FollowUp),
            tier = json.need("tier", DeliveryTier),
            quietHours = json.opt("quietHours", QuietHours),
            isEnabled = json.need("isEnabled", Decode.bool),
            origin = json.need("origin", Decode.enumeration<RuleOrigin>()),
        )
    }
}

/**
 * When a reminder fires relative to the item. "Morning of at 07:00" is `DaysBefore(0, 07:00)`.
 * JSON: `{"kind":"minutesBefore","minutes":15}` or `{"kind":"daysBefore","days":1,"at":"19:00"}`. **Open union.**
 */
sealed interface ReminderOffset : JSONEncodable {
    /** [minutes] (≥ 0) before the due/start instant. */
    data class MinutesBefore(val minutes: Int) : ReminderOffset
    /** At wall-clock [at] on the day [days] (≥ 0) calendar days before the due/start date. */
    data class DaysBefore(val days: Int, val at: LocalTime) : ReminderOffset
    /** A kind from a newer app version; preserved, never planned. */
    data class Unknown(val raw: JSONValue) : ReminderOffset

    override fun toJSON() = when (this) {
        is MinutesBefore -> jsonObject("kind" to "minutesBefore", "minutes" to minutes)
        is DaysBefore -> jsonObject("kind" to "daysBefore", "days" to days, "at" to at)
        is Unknown -> raw
    }

    companion object : JSONDecodable<ReminderOffset> {
        override fun fromJSON(json: JSONValue): ReminderOffset = when (json["kind"]?.stringValue) {
            "minutesBefore" -> MinutesBefore(json.need("minutes", Decode.int))
            "daysBefore" -> DaysBefore(json.need("days", Decode.int), json.need("at", LocalTime))
            else -> Unknown(json)
        }
    }
}

/**
 * A second reminder for items still incomplete.
 * JSON: `{"kind":"afterMinutes","minutes":120}` or `{"kind":"nextMorning","at":"07:00"}`. **Open union.**
 */
sealed interface FollowUp : JSONEncodable {
    /** [minutes] after the first reminder. */
    data class AfterMinutes(val minutes: Int) : FollowUp
    data class NextMorning(val at: LocalTime) : FollowUp
    /** A kind from a newer app version; preserved, never planned. */
    data class Unknown(val raw: JSONValue) : FollowUp

    val isKnown: Boolean get() = this !is Unknown

    override fun toJSON() = when (this) {
        is AfterMinutes -> jsonObject("kind" to "afterMinutes", "minutes" to minutes)
        is NextMorning -> jsonObject("kind" to "nextMorning", "at" to at)
        is Unknown -> raw
    }

    companion object : JSONDecodable<FollowUp> {
        override fun fromJSON(json: JSONValue): FollowUp = when (json["kind"]?.stringValue) {
            "afterMinutes" -> AfterMinutes(json.need("minutes", Decode.int))
            "nextMorning" -> NextMorning(json.need("at", LocalTime))
            else -> Unknown(json)
        }
    }
}

/**
 * A daily quiet window `[start, end)`. `end < start` spans midnight (22:00–07:00); `start == end` is an empty window.
 * JSON: `{"end":"07:00","start":"22:00"}`.
 */
data class QuietHours(val start: LocalTime, val end: LocalTime) : JSONEncodable {
    val spansMidnight: Boolean get() = end < start

    operator fun contains(time: LocalTime): Boolean = when {
        start == end -> false
        spansMidnight -> time >= start || time < end
        else -> time >= start && time < end
    }

    override fun toJSON() = jsonObject("start" to start, "end" to end)

    companion object : JSONDecodable<QuietHours> {
        override fun fromJSON(json: JSONValue) = QuietHours(json.need("start", LocalTime), json.need("end", LocalTime))
    }
}

/**
 * Per-task / per-exam replacement of the matching rules' behaviour.
 * JSON: `{"followUp":{"kind":"inherit"},"isEnabled":true,"offsets":[…],"tier":"standard"}` (`offsets`/`tier` omitted = inherit).
 */
data class ReminderOverride(
    /** False = no reminders at all for this item. */
    val isEnabled: Boolean = true,
    /** Null = the rule's. */
    val offsets: List<ReminderOffset>? = null,
    /** Null = the rule's. */
    val tier: DeliveryTier? = null,
    val followUp: FollowUpOverride = FollowUpOverride.Inherit,
) : JSONEncodable {
    override fun toJSON() = jsonObject("isEnabled" to isEnabled, "offsets" to offsets, "tier" to tier, "followUp" to followUp)

    companion object : JSONDecodable<ReminderOverride> {
        override fun fromJSON(json: JSONValue) = ReminderOverride(
            json.need("isEnabled", Decode.bool), json.opt("offsets", Decode.list(ReminderOffset)),
            json.opt("tier", DeliveryTier), json.need("followUp", FollowUpOverride),
        )
    }
}

/**
 * Follow-up part of a [ReminderOverride]. Closed union.
 * JSON: `{"kind":"inherit"}`, `{"kind":"none"}` or `{"kind":"custom","followUp":{…}}`.
 */
sealed interface FollowUpOverride : JSONEncodable {
    data object Inherit : FollowUpOverride
    /** No follow-up for this item. */
    data object None : FollowUpOverride
    data class Custom(val followUp: FollowUp) : FollowUpOverride

    override fun toJSON() = when (this) {
        Inherit -> jsonObject("kind" to "inherit")
        None -> jsonObject("kind" to "none")
        is Custom -> jsonObject("kind" to "custom", "followUp" to followUp)
    }

    companion object : JSONDecodable<FollowUpOverride> {
        override fun fromJSON(json: JSONValue): FollowUpOverride = when (val kind = json.need("kind", Decode.string)) {
            "inherit" -> Inherit
            "none" -> None
            "custom" -> Custom(json.need("followUp", FollowUp))
            else -> unknownKind(kind, "FollowUpOverride")
        }
    }
}
