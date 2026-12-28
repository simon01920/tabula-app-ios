package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

/**
 * App-wide settings. Exactly one live instance exists, always with [singletonID], so that settings created independently on
 * two devices merge field by field instead of duplicating.
 */
data class AppSettings(
    /** Always [singletonID]. */
    override val id: EntityID<AppSettings> = singletonID,
    override val meta: EntityMeta,
    /** Who the user is (drives presets; changeable later). */
    val profile: UserProfile = UserProfile.other,
    /** Null = onboarding not completed. */
    val onboardingCompletedAt: Instant? = null,
    /** Timetable shown at launch. */
    val activeTimetableID: EntityID<Timetable>? = null,
    /** Null = the locale's first weekday. */
    val weekStartOverride: Weekday? = null,
    val hourCycle: HourCycle = HourCycle.auto,
    val timeZoneMode: TimeZoneMode = TimeZoneMode.FollowDevice,
    val appearance: Appearance = Appearance.auto,
    val palettePackID: PalettePackID = PalettePackID.classic,
    /** Quiet hours for every rule. */
    val globalQuietHours: QuietHours? = null,
    val timeSensitivePolicy: TimeSensitivePolicy = TimeSensitivePolicy(),
    val alarmPolicy: AlarmPolicy = AlarmPolicy(),
    val syncEnabled: Boolean = true,
    /** Null (stores written before the field existed) = `daysAsRows`. Use [effectiveGridLayout]. */
    val gridLayout: GridLayoutStyle? = null,
    // Absence tracking: read through `absenceSettings`, write with `withAbsenceSettings`. Until `absenceSettingsCustomized` is
    // true the first four follow the profile.
    val absenceTrackingEnabled: Boolean? = null,
    val absenceMode: AbsenceMode? = null,
    /** Only meaningful once customized: null = unset. */
    val absenceDefaultAllowance: Int? = null,
    val absencePeriod: AbsencePeriod? = null,
    /** Default allowance per lesson type, keyed by `AbsenceSettings.key(type)`. */
    val absenceTypeAllowances: Map<String, Int>? = null,
    /** Lesson types that are not tracked (ascending keys). */
    val absenceUntrackedTypes: List<String>? = null,
    /** True once the user (or onboarding) chose absence settings; a later profile change then keeps them. */
    val absenceSettingsCustomized: Boolean? = null,
    /** "Quiet During Lessons": reminders due during a lesson wait until it ends (`ReminderPlanner`). Null = off; omitted when unset. */
    val quietDuringLessons: Boolean? = null,
) : SyncEntity {
    override val entityType get() = EntityType.settings
    override fun withMeta(meta: EntityMeta) = copy(meta = meta)

    /** The Grid layout to draw: the stored choice when known, else `daysAsRows`. */
    val effectiveGridLayout: GridLayoutStyle get() = gridLayout?.effective ?: GridLayoutStyle.daysAsRows

    override fun toJSON() = jsonObject(
        "id" to id, "meta" to meta, "profile" to profile, "onboardingCompletedAt" to onboardingCompletedAt,
        "activeTimetableID" to activeTimetableID, "weekStartOverride" to weekStartOverride, "hourCycle" to hourCycle,
        "timeZoneMode" to timeZoneMode, "appearance" to appearance, "palettePackID" to palettePackID,
        "globalQuietHours" to globalQuietHours, "timeSensitivePolicy" to timeSensitivePolicy, "alarmPolicy" to alarmPolicy,
        "syncEnabled" to syncEnabled, "gridLayout" to gridLayout, "absenceTrackingEnabled" to absenceTrackingEnabled,
        "absenceMode" to absenceMode, "absenceDefaultAllowance" to absenceDefaultAllowance, "absencePeriod" to absencePeriod,
        "absenceTypeAllowances" to absenceTypeAllowances, "absenceUntrackedTypes" to absenceUntrackedTypes,
        "absenceSettingsCustomized" to absenceSettingsCustomized, "quietDuringLessons" to quietDuringLessons,
    )

    companion object : SyncEntityType<AppSettings> {
        override val entityType = EntityType.settings

        /** The fixed identifier of the settings entity on every device. */
        val singletonID: EntityID<AppSettings> = EntityID.parse("7AB01A00-5E77-4000-8000-000000000001")!!

        /**
         * Settings holding only defaults, with zero metadata. Every device starts from this value; real choices are stamped on
         * top of it, so untouched defaults never overwrite another device's edits.
         */
        val untouchedDefaults: AppSettings get() = AppSettings(meta = EntityMeta.untouchedSingleton)

        override fun fromJSON(json: JSONValue) = AppSettings(
            id = json.need("id", EntityID.json()),
            meta = json.need("meta", EntityMeta),
            profile = json.need("profile", UserProfile),
            onboardingCompletedAt = json.opt("onboardingCompletedAt", Decode.instant),
            activeTimetableID = json.opt("activeTimetableID", EntityID.json()),
            weekStartOverride = json.opt("weekStartOverride", Weekday),
            hourCycle = json.need("hourCycle", HourCycle),
            timeZoneMode = json.need("timeZoneMode", TimeZoneMode),
            appearance = json.need("appearance", Appearance),
            palettePackID = json.need("palettePackID", PalettePackID),
            globalQuietHours = json.opt("globalQuietHours", QuietHours),
            timeSensitivePolicy = json.need("timeSensitivePolicy", TimeSensitivePolicy),
            alarmPolicy = json.need("alarmPolicy", AlarmPolicy),
            syncEnabled = json.need("syncEnabled", Decode.bool),
            gridLayout = json.opt("gridLayout", GridLayoutStyle),
            absenceTrackingEnabled = json.opt("absenceTrackingEnabled", Decode.bool),
            absenceMode = json.opt("absenceMode", AbsenceMode),
            absenceDefaultAllowance = json.opt("absenceDefaultAllowance", Decode.int),
            absencePeriod = json.opt("absencePeriod", AbsencePeriod),
            absenceTypeAllowances = json.opt("absenceTypeAllowances", Decode.map(Decode.int)),
            absenceUntrackedTypes = json.opt("absenceUntrackedTypes", Decode.list(Decode.string)),
            absenceSettingsCustomized = json.opt("absenceSettingsCustomized", Decode.bool),
            quietDuringLessons = json.opt("quietDuringLessons", Decode.bool),
        )
    }
}

/** Time Sensitive notification policy. JSON: `{"isEnabled":true,"maxLeadMinutes":60}`. */
data class TimeSensitivePolicy(
    /** False = every Time Sensitive request is delivered as standard. */
    val isEnabled: Boolean = true,
    /** Reminders with a longer lead time than this are downgraded to standard. */
    val maxLeadMinutes: Int = 60,
) : JSONEncodable {
    override fun toJSON() = jsonObject("isEnabled" to isEnabled, "maxLeadMinutes" to maxLeadMinutes)

    companion object : JSONDecodable<TimeSensitivePolicy> {
        override fun fromJSON(json: JSONValue) =
            TimeSensitivePolicy(json.need("isEnabled", Decode.bool), json.need("maxLeadMinutes", Decode.int))
    }
}

/** Loud alarm policy. JSON: `{"allowsPresetRules":false,"isEnabled":false}`. */
data class AlarmPolicy(
    /** The user opted in to loud alarms. */
    val isEnabled: Boolean = false,
    /** Whether preset rules may produce alarms (default: only user rules). */
    val allowsPresetRules: Boolean = false,
) : JSONEncodable {
    override fun toJSON() = jsonObject("isEnabled" to isEnabled, "allowsPresetRules" to allowsPresetRules)

    companion object : JSONDecodable<AlarmPolicy> {
        override fun fromJSON(json: JSONValue) =
            AlarmPolicy(json.need("isEnabled", Decode.bool), json.need("allowsPresetRules", Decode.bool))
    }
}
