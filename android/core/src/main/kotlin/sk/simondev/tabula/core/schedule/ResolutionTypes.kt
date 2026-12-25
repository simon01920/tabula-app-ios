package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

// Result types that complement `model/ScheduleTypes.kt`. Derived, never persisted; coded only for snapshots and debugging.

data class ResolutionOptions(val appliesBreaks: Boolean, val appliesOverrides: Boolean, val appliesValidity: Boolean) {
    companion object {
        val actual = ResolutionOptions(appliesBreaks = true, appliesOverrides = true, appliesValidity = true)
        val regular = ResolutionOptions(appliesBreaks = false, appliesOverrides = false, appliesValidity = true)
        val allLessons = ResolutionOptions(appliesBreaks = false, appliesOverrides = false, appliesValidity = false)
    }
}

enum class ModificationReason {
    timeChanged, subjectChanged, roomChanged, buildingChanged, teacherChanged, lessonTypeChanged, notesChanged, bringListChanged;

    val l10nKey: String get() = "schedule.change.$name"
}

@ConsistentCopyVisibility
data class OccurrenceChanges private constructor(val occurrenceID: OccurrenceID, val reasons: List<ModificationReason>) : JSONEncodable {
    override fun toJSON() = jsonObject("occurrenceID" to occurrenceID, "reasons" to reasons)

    companion object : JSONDecodable<OccurrenceChanges> {
        /** Sorts the reasons and drops repeated ones. */
        fun of(occurrenceID: OccurrenceID, reasons: List<ModificationReason>) = OccurrenceChanges(occurrenceID, reasons.toSortedSet().toList())

        override fun fromJSON(json: JSONValue) = OccurrenceChanges(
            json.need("occurrenceID", OccurrenceID), json.need("reasons", Decode.list(Decode.enumeration<ModificationReason>())),
        )
    }
}

data class ResolutionWarning(
    val kind: Kind,
    val date: LocalDate,
    val occurrenceID: OccurrenceID? = null,
    val lessonID: EntityID<Lesson>? = null,
    val overrideID: EntityID<ScheduleOverride>? = null,
    val supersededByID: EntityID<ScheduleOverride>? = null,
    val periodID: EntityID<Period>? = null,
    val bellScheduleID: EntityID<BellSchedule>? = null,
    val subjectID: EntityID<Subject>? = null,
) : JSONEncodable {
    enum class Kind {
        periodNotInSchedule, periodMappedByOrdinal, spanExceedsSchedule, missingBellSchedule, missingSubject, invalidTimeRange,
        supersededOverride, overrideTargetNotScheduled, followDayKindMismatch, unknownOverride;

        val l10nKey: String get() = "schedule.warning.$name"
    }

    val message: LocalizedText get() = LocalizedText(kind.l10nKey)

    override fun toJSON() = jsonObject(
        "kind" to kind, "date" to date, "occurrenceID" to occurrenceID, "lessonID" to lessonID, "overrideID" to overrideID,
        "supersededByID" to supersededByID, "periodID" to periodID, "bellScheduleID" to bellScheduleID, "subjectID" to subjectID,
    )

    companion object : JSONDecodable<ResolutionWarning> {
        override fun fromJSON(json: JSONValue) = ResolutionWarning(
            json.need("kind", Decode.enumeration<Kind>()), json.need("date", LocalDate), json.opt("occurrenceID", OccurrenceID),
            json.opt("lessonID", EntityID.json()), json.opt("overrideID", EntityID.json()), json.opt("supersededByID", EntityID.json()),
            json.opt("periodID", EntityID.json()), json.opt("bellScheduleID", EntityID.json()), json.opt("subjectID", EntityID.json()),
        )
    }
}

data class DayResolution(
    val schedule: DaySchedule,
    val naturalDayKey: DayKey? = null,
    val naturalCycleWeek: Int? = null,
    val followDayOverrideID: EntityID<ScheduleOverride>? = null,
    val bellScheduleOverrideID: EntityID<ScheduleOverride>? = null,
    val changes: List<OccurrenceChanges> = emptyList(),
    val warnings: List<ResolutionWarning> = emptyList(),
) : JSONEncodable {
    fun reasons(occurrenceID: OccurrenceID): List<ModificationReason> =
        changes.firstOrNull { it.occurrenceID == occurrenceID }?.reasons.orEmpty()

    override fun toJSON() = jsonObject(
        "schedule" to schedule, "naturalDayKey" to naturalDayKey, "naturalCycleWeek" to naturalCycleWeek,
        "followDayOverrideID" to followDayOverrideID, "bellScheduleOverrideID" to bellScheduleOverrideID, "changes" to changes,
        "warnings" to warnings,
    )

    companion object : JSONDecodable<DayResolution> {
        override fun fromJSON(json: JSONValue) = DayResolution(
            json.need("schedule", DaySchedule), json.opt("naturalDayKey", DayKey), json.opt("naturalCycleWeek", Decode.int),
            json.opt("followDayOverrideID", EntityID.json()), json.opt("bellScheduleOverrideID", EntityID.json()),
            json.need("changes", Decode.list(OccurrenceChanges)), json.need("warnings", Decode.list(ResolutionWarning)),
        )
    }
}

object ScheduleL10n {
    val allKeys: List<String> get() = ModificationReason.entries.map { it.l10nKey } + ResolutionWarning.Kind.entries.map { it.l10nKey }
}
