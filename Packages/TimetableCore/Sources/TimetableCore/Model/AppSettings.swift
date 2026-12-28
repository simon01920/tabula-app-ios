import Foundation

/// App-wide settings. Exactly one live instance exists, always with `AppSettings.singletonID`, so that
/// settings created independently on two devices merge field by field instead of duplicating.
public struct AppSettings: SyncEntity {
    public typealias ID = EntityID<AppSettings>
    public static let entityType: EntityType = .settings

    /// The fixed identifier of the settings entity on every device.
    public static let singletonID = ID(UUID(uuidString: "7AB01A00-5E77-4000-8000-000000000001")!)

    /// Settings holding only defaults, with `EntityMeta.untouchedSingleton` metadata (`createdAt == .zero`,
    /// no field clocks). Every device starts from this value; real choices are stamped on top of it
    /// (`MutationStamper.stamp(old: .untouchedDefaults, new: …)`), so only fields the user actually set get
    /// clocks and untouched defaults never overwrite another device's edits.
    public static var untouchedDefaults: AppSettings { AppSettings(meta: .untouchedSingleton) }

    /// Always `singletonID`.
    public var id: ID
    /// Sync metadata.
    public var meta: EntityMeta
    /// Who the user is (drives presets; changeable later).
    public var profile: UserProfile
    /// When onboarding finished; `nil` = onboarding not completed.
    public var onboardingCompletedAt: Date?
    /// Timetable shown at launch.
    public var activeTimetableID: Timetable.ID?
    /// Week start; `nil` = the locale's first weekday.
    public var weekStartOverride: Weekday?
    /// 12/24 h preference.
    public var hourCycle: HourCycle
    /// Device-following or fixed time zone.
    public var timeZoneMode: TimeZoneMode
    /// Light/dark/auto.
    public var appearance: Appearance
    /// Default palette pack.
    public var palettePackID: PalettePackID
    /// Quiet hours for every rule.
    public var globalQuietHours: QuietHours?
    /// Time Sensitive delivery policy.
    public var timeSensitivePolicy: TimeSensitivePolicy
    /// Loud alarm (AlarmKit) policy.
    public var alarmPolicy: AlarmPolicy
    /// iCloud sync switch (default on).
    public var syncEnabled: Bool
    /// Grid view layout; `nil` (absent in stores written before 2026-11) = `.daysAsRows`. Use `effectiveGridLayout`.
    public var gridLayout: GridLayoutStyle?

    /// Absence tracking (2026-11-27, ABSENCES.md). All optional and omitted when unset; read them through
    /// `absenceSettings`, write them with `setAbsenceSettings(_:)`. Until `absenceSettingsCustomized` is `true` the
    /// first four follow `profile` (`AbsenceSettings.defaults(for:)`).
    /// Tracking switched on.
    public var absenceTrackingEnabled: Bool? = nil
    /// Summary mode.
    public var absenceMode: AbsenceMode? = nil
    /// App-wide default allowance (only meaningful once customized: `nil` = unset).
    public var absenceDefaultAllowance: Int? = nil
    /// Counting period.
    public var absencePeriod: AbsencePeriod? = nil
    /// Default allowance per lesson type, keyed by `AbsenceSettings.key(for:)` (`""` = no type).
    public var absenceTypeAllowances: [String: Int]? = nil
    /// Lesson types that are not tracked (ascending keys, `""` = no type).
    public var absenceUntrackedTypes: [String]? = nil
    /// `true` once the user (or onboarding) chose absence settings; a later `profile` change then keeps them.
    public var absenceSettingsCustomized: Bool? = nil

    /// "Quiet During Lessons" (STUDENT_TOOLS §2): reminders due during a lesson wait until it ends (`ReminderPlanner`).
    /// `nil` = off; omitted when unset.
    public var quietDuringLessons: Bool? = nil

    /// The Grid layout to draw: the stored choice when known, else `.daysAsRows`.
    public var effectiveGridLayout: GridLayoutStyle { gridLayout?.effective ?? .daysAsRows }

    /// Creates settings. `id` defaults to `singletonID`.
    public init(id: ID = AppSettings.singletonID, meta: EntityMeta, profile: UserProfile = .other,
                onboardingCompletedAt: Date? = nil, activeTimetableID: Timetable.ID? = nil,
                weekStartOverride: Weekday? = nil, hourCycle: HourCycle = .auto,
                timeZoneMode: TimeZoneMode = .followDevice, appearance: Appearance = .auto,
                palettePackID: PalettePackID = .classic, globalQuietHours: QuietHours? = nil,
                timeSensitivePolicy: TimeSensitivePolicy = TimeSensitivePolicy(),
                alarmPolicy: AlarmPolicy = AlarmPolicy(), syncEnabled: Bool = true,
                gridLayout: GridLayoutStyle? = nil) {
        self.id = id
        self.meta = meta
        self.profile = profile
        self.onboardingCompletedAt = onboardingCompletedAt
        self.activeTimetableID = activeTimetableID
        self.weekStartOverride = weekStartOverride
        self.hourCycle = hourCycle
        self.timeZoneMode = timeZoneMode
        self.appearance = appearance
        self.palettePackID = palettePackID
        self.globalQuietHours = globalQuietHours
        self.timeSensitivePolicy = timeSensitivePolicy
        self.alarmPolicy = alarmPolicy
        self.syncEnabled = syncEnabled
        self.gridLayout = gridLayout
    }
}

/// Time Sensitive notification policy. JSON: `{"isEnabled":true,"maxLeadMinutes":60}`.
public struct TimeSensitivePolicy: Hashable, Sendable, Codable {
    /// `false` = every Time Sensitive request is delivered as standard.
    public var isEnabled: Bool
    /// Reminders with a longer lead time than this are downgraded to standard (default 60; decision D6).
    public var maxLeadMinutes: Int

    /// Creates a policy.
    public init(isEnabled: Bool = true, maxLeadMinutes: Int = 60) {
        self.isEnabled = isEnabled
        self.maxLeadMinutes = maxLeadMinutes
    }
}

/// Loud alarm (AlarmKit) policy. JSON: `{"allowsPresetRules":false,"isEnabled":false}`.
public struct AlarmPolicy: Hashable, Sendable, Codable {
    /// The user opted in to loud alarms (separate AlarmKit authorisation). Default off.
    public var isEnabled: Bool
    /// Whether preset rules may produce alarms. Default `false`: alarms only from user rules (decision D7).
    public var allowsPresetRules: Bool

    /// Creates a policy.
    public init(isEnabled: Bool = false, allowsPresetRules: Bool = false) {
        self.isEnabled = isEnabled
        self.allowsPresetRules = allowsPresetRules
    }
}
