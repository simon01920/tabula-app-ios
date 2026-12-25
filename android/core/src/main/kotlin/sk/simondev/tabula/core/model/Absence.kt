package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*

// Absence tracking (docs/specs/ABSENCES.md): a record of **missed lessons**, not attendance. No record means "nothing
// recorded", never "attended". Synced and in backups, never shared or exported.

/**
 * One missed occurrence of a recurring lesson.
 *
 * Identity is the occurrence ([lessonID], [date]); the ID is derived from that pair, so marking the same occurrence twice, or
 * on two devices, always yields the same entity. [subjectID]/[lessonType] are a snapshot taken when marking, used **only**
 * when the lesson no longer exists; otherwise the lesson's current subject and type decide the group.
 */
data class Absence(
    /** `Absence.id(lessonID, date)`. */
    override val id: EntityID<Absence>,
    /** Clearing a mark tombstones the record; marking again restores it. */
    override val meta: EntityMeta,
    val timetableID: EntityID<Timetable>,
    val lessonID: EntityID<Lesson>,
    /** The occurrence's scheduled date (wall-clock). */
    val date: LocalDate,
    val subjectID: EntityID<Subject>,
    /** Null = no type. */
    val lessonType: LessonType? = null,
) : SyncEntity {
    /** Creates a record with the derived ID. */
    constructor(
        meta: EntityMeta, timetableID: EntityID<Timetable>, lessonID: EntityID<Lesson>, date: LocalDate,
        subjectID: EntityID<Subject>, lessonType: LessonType? = null,
    ) : this(id(lessonID, date), meta, timetableID, lessonID, date, subjectID, lessonType)

    override val entityType get() = EntityType.absence
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    /** The occurrence this record marks. */
    val occurrenceID: OccurrenceID get() = OccurrenceID.lesson(lessonID, on = date)

    /** False for data that did not come from this app's mutations (validation reports it). */
    val hasDerivedID: Boolean get() = id == id(lessonID, date)

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "timetableID" to timetableID, "lessonID" to lessonID, "date" to date,
        "subjectID" to subjectID, "lessonType" to lessonType,
    )

    companion object : SyncEntityType<Absence> {
        override val entityType = EntityType.absence

        /** Frozen (shared with iOS): changing the name would duplicate records. */
        fun id(lessonID: EntityID<Lesson>, date: LocalDate): EntityID<Absence> =
            EntityID(DerivedUUID.make("tabula.absence.v1|${lessonID.uuidString}|${date.isoString}"))

        override fun fromJSON(json: JSONValue) = Absence(
            json.need("id", EntityID.json()), json.need("meta", EntityMeta), json.need("timetableID", EntityID.json()),
            json.need("lessonID", EntityID.json()), json.need("date", LocalDate), json.need("subjectID", EntityID.json()),
            json.opt("lessonType", LessonType),
        )
    }
}

/**
 * Which dates absences are counted over.
 * JSON: `{"kind":"currentTerm"}`, `{"kind":"schoolYear"}`, `{"kind":"range","range":{…}}`, `{"kind":"term","termID":"…"}`.
 * **Open union**: an unknown kind, or a known kind with a malformed payload, is preserved as [Unknown] and counted as the
 * school year (settings are the root: a bad payload must not fail the whole decode).
 */
sealed interface AbsencePeriod : JSONEncodable {
    /** The timetable's term containing today; none → the school year. */
    data object CurrentTerm : AbsencePeriod
    /** 1 September – 31 August containing today. */
    data object SchoolYear : AbsencePeriod
    data class Range(val range: LocalDateRange) : AbsencePeriod
    /** One term; missing or deleted → the current term. */
    data class Term(val termID: EntityID<sk.simondev.tabula.core.model.Term>) : AbsencePeriod
    data class Unknown(val raw: JSONValue) : AbsencePeriod

    /** The inclusive date range counted on [today]. [terms]: the timetable's terms (tombstones are skipped). */
    fun dateRange(today: LocalDate, terms: List<sk.simondev.tabula.core.model.Term>): LocalDateRange = when (this) {
        SchoolYear, is Unknown -> schoolYear(today)
        is Range -> range
        is Term -> terms.firstOrNull { !it.isDeleted && it.id == termID }?.range ?: CurrentTerm.dateRange(today, terms)
        CurrentTerm -> terms.filter { !it.isDeleted && today in it.range }
            .minWithOrNull(compareBy({ it.range.start }, { it.id }))?.range ?: schoolYear(today)
    }

    override fun toJSON() = when (this) {
        CurrentTerm -> jsonObject("kind" to "currentTerm")
        SchoolYear -> jsonObject("kind" to "schoolYear")
        is Range -> jsonObject("kind" to "range", "range" to range)
        is Term -> jsonObject("kind" to "term", "termID" to termID)
        is Unknown -> raw
    }

    companion object : JSONDecodable<AbsencePeriod> {
        /** 1 September – 31 August containing [containing]. */
        fun schoolYear(containing: LocalDate): LocalDateRange {
            val startYear = if (containing.month >= 9) containing.year else containing.year - 1
            return LocalDateRange(
                LocalDate.of(startYear.coerceAtLeast(LocalDate.validYears.first), 9, 1)!!,
                LocalDate.of((startYear + 1).coerceAtMost(LocalDate.validYears.last), 8, 31)!!,
            )
        }

        override fun fromJSON(json: JSONValue): AbsencePeriod = try {
            when (json["kind"]?.stringValue) {
                "currentTerm" -> CurrentTerm
                "schoolYear" -> SchoolYear
                "range" -> Range(json.need("range", LocalDateRange))
                "term" -> Term(json.need("termID", EntityID.json()))
                else -> Unknown(json)
            }
        } catch (_: DecodingError) {
            Unknown(json)
        }
    }
}

/** The allowance that applies to one group. */
sealed interface AbsenceAllowance {
    /** The lesson type is not tracked: no comparison, not listed per course. */
    data object Untracked : AbsenceAllowance
    /** No allowance set anywhere. */
    data object Unset : AbsenceAllowance
    /** At most this many absences (0 allowed). */
    data class Limit(val count: Int) : AbsenceAllowance
}

/**
 * The effective absence settings (not persisted as such; read with `AppSettings.absenceSettings`, stored with
 * `AppSettings.withAbsenceSettings`). Lesson-type keys: [key], the type's raw value, `""` for "no type".
 */
data class AbsenceSettings(
    /** Tracking switched on. */
    val isEnabled: Boolean,
    val mode: AbsenceMode,
    /** App-wide default allowance; null = unset. */
    val defaultAllowance: Int?,
    /** Counting period. */
    val period: AbsencePeriod,
    /** Default allowance per lesson type (between the subject override and the app-wide default). */
    val typeAllowances: Map<String, Int> = emptyMap(),
    /** Lesson types that are not tracked. */
    val untrackedTypes: Set<String> = emptySet(),
) {
    /** The default allowance of [type], if set. */
    fun typeAllowance(type: LessonType?): Int? = typeAllowances[key(type)]

    /** Sets (null removes) the default allowance of [type]. */
    fun withTypeAllowance(allowance: Int?, type: LessonType?): AbsenceSettings =
        copy(typeAllowances = typeAllowances.with(key(type), allowance))

    /** False when [type] is not tracked. */
    fun isTracked(type: LessonType?): Boolean = key(type) !in untrackedTypes

    fun withTracked(tracked: Boolean, type: LessonType?): AbsenceSettings =
        copy(untrackedTypes = if (tracked) untrackedTypes - key(type) else untrackedTypes + key(type))

    /**
     * The allowance of the group [type] of [subject]. Order: the subject × type override (which also makes an untracked type
     * tracked for that subject), "not tracked", the type default, the app-wide default, unset.
     */
    fun allowance(type: LessonType?, subject: Subject?): AbsenceAllowance {
        subject?.absenceAllowance(type)?.let { return AbsenceAllowance.Limit(it) }
        if (!isTracked(type)) return AbsenceAllowance.Untracked
        return (typeAllowance(type) ?: defaultAllowance)?.let(AbsenceAllowance::Limit) ?: AbsenceAllowance.Unset
    }

    companion object {
        /** An allowance is a count of lessons, 0…999 (`AbsenceCounter.maxAllowance` in Swift). */
        const val maxAllowance = 999

        /** The defaults for [profile], used while the user has not set anything. */
        fun defaults(profile: UserProfile): AbsenceSettings = when (profile.effective) {
            UserProfile.university -> AbsenceSettings(true, AbsenceMode.perCourse, 2, AbsencePeriod.CurrentTerm)
            UserProfile.elementary, UserProfile.secondary ->
                AbsenceSettings(false, AbsenceMode.overall, null, AbsencePeriod.SchoolYear)
            else -> AbsenceSettings(false, AbsenceMode.perCourse, null, AbsencePeriod.CurrentTerm)
        }

        /** The map key of [type]: its raw value, `""` for "no type". */
        fun key(type: LessonType?): String = type?.rawValue ?: ""
    }
}

/**
 * The effective absence settings: the stored choice once the user (or onboarding) set it, else the defaults of the profile, so
 * a later profile change never overwrites a choice. Type defaults and untracked types are stored values in both cases.
 */
val AppSettings.absenceSettings: AbsenceSettings
    get() {
        val defaults = AbsenceSettings.defaults(profile)
        val chosen = if (absenceSettingsCustomized == true) {
            AbsenceSettings(
                absenceTrackingEnabled ?: defaults.isEnabled, absenceMode ?: defaults.mode,
                absenceDefaultAllowance, // null = explicitly unset
                absencePeriod ?: defaults.period,
            )
        } else {
            defaults
        }
        return chosen.copy(
            typeAllowances = absenceTypeAllowances.orEmpty(), untrackedTypes = absenceUntrackedTypes.orEmpty().toSet(),
        )
    }

/** Stores [settings] as the user's explicit choice (Swift `setAbsenceSettings`). */
fun AppSettings.withAbsenceSettings(settings: AbsenceSettings): AppSettings = copy(
    absenceSettingsCustomized = true,
    absenceTrackingEnabled = settings.isEnabled,
    absenceMode = settings.mode,
    absenceDefaultAllowance = settings.defaultAllowance,
    absencePeriod = settings.period,
    absenceTypeAllowances = settings.typeAllowances.ifEmpty { null },
    absenceUntrackedTypes = settings.untrackedTypes.sortedByScalars().ifEmpty { null },
)

/** This subject's own allowance for lessons of [type], if set (null → type default / app default). */
fun Subject.absenceAllowance(type: LessonType?): Int? = absenceAllowances?.get(AbsenceSettings.key(type))

/** Sets (null removes) this subject's allowance for lessons of [type] (Swift `setAbsenceAllowance`). */
fun Subject.withAbsenceAllowance(allowance: Int?, type: LessonType?): Subject =
    copy(absenceAllowances = absenceAllowances.orEmpty().with(AbsenceSettings.key(type), allowance).ifEmpty { null })

private fun Map<String, Int>.with(key: String, value: Int?): Map<String, Int> = if (value == null) this - key else this + (key to value)
