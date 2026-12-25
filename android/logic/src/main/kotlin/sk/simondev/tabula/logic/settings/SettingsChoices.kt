package sk.simondev.tabula.logic.settings

import sk.simondev.tabula.core.calendar.TimeZoneMode
import sk.simondev.tabula.core.calendar.Weekday as CoreWeekday
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.model.PalettePackID
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.support.sortedByScalars
import sk.simondev.tabula.core.theme.PaletteColor
import sk.simondev.tabula.core.theme.PalettePack
import java.time.ZoneId

// Pure choice models of the Settings screens: which options a picker offers and how a choice maps to the stored `AppSettings` value.

/** Week start picker: follow the system, or one fixed weekday. */
sealed interface WeekStartChoice {
    /** The value to store (null = follow the locale's first weekday). */
    val override: CoreWeekday?

    data object System : WeekStartChoice { override val override get() = null }
    data class Weekday(override val override: CoreWeekday) : WeekStartChoice

    companion object {
        /** The offered fixed weekdays (the common conventions). */
        val offeredWeekdays = listOf(
            CoreWeekday.monday, CoreWeekday.sunday,
            CoreWeekday.saturday,
        )

        /** The choice for a stored override (null = system). */
        fun of(override: CoreWeekday?): WeekStartChoice = override?.let(::Weekday) ?: System

        /**
         * System first, then the offered weekdays; a stored weekday outside the offered set (synced from elsewhere) is appended so the
         * picker never shows a selection that is not in its list.
         */
        fun options(including: CoreWeekday?): List<WeekStartChoice> =
            listOf(System) + (offeredWeekdays + listOfNotNull(including)).distinct().map(::Weekday)
    }
}

/** 12/24 h picker. Unknown stored values behave as `system` (`HourCycle.effective`). */
enum class HourCycleChoice(val hourCycle: HourCycle) {
    system(HourCycle.auto), h12(HourCycle.h12), h24(HourCycle.h24);

    companion object {
        fun of(hourCycle: HourCycle): HourCycleChoice = entries.firstOrNull { it.hourCycle == hourCycle.effective } ?: system
    }
}

/** Time-zone mode picker kind. */
enum class TimeZoneModeKind {
    followDevice, fixed;

    companion object {
        fun of(mode: TimeZoneMode): TimeZoneModeKind = if (mode is TimeZoneMode.Fixed) fixed else followDevice
    }
}

/** Fixed-time-zone choices. */
object TimeZoneChoices {
    private val regions = setOf("Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

    /** The zones a person can pick: places and GMT, without the system's aliases and fixed offsets. */
    val knownIdentifiers: List<String> by lazy { ZoneId.getAvailableZoneIds().filter { it == "GMT" || it.substringBefore('/') in regions } }

    /**
     * The mode after the user picks [kind]: switching to `fixed` keeps a stored identifier if there is one, else starts from the device
     * zone, so the first fixed value is the zone the user is already in.
     */
    fun mode(kind: TimeZoneModeKind, current: TimeZoneMode, deviceZone: ZoneId): TimeZoneMode = when (kind) {
        TimeZoneModeKind.followDevice -> TimeZoneMode.FollowDevice
        TimeZoneModeKind.fixed -> if (current is TimeZoneMode.Fixed) current else TimeZoneMode.Fixed(deviceZone.id)
    }

    /**
     * All selectable identifiers matching [query] (case-insensitive; underscores match spaces), sorted. [current] is listed first when it
     * matches, even if the platform does not list it.
     */
    fun identifiers(query: String, current: String?, known: List<String> = knownIdentifiers): List<String> {
        val needle = normalized(query)
        val matching = (known + listOfNotNull(current)).distinct().filter { needle in normalized(it) }.sortedByScalars()
        return if (current in matching) listOf(current!!) + (matching - current) else matching
    }

    /** "America/New_York" -> "America / New York" (readable row text; the identifier stays the stored value). */
    fun displayName(identifier: String): String = identifier.replace("_", " ").replace("/", " / ")

    private fun normalized(text: String) = text.replace("_", " ").trim().lowercase()
}

/** One palette pack as the picker shows it. */
data class PalettePackChoice(
    val pack: PalettePack,
    /** False when the pack needs a feature the current tier lacks (shown disabled with a Pro label). */
    val isSelectable: Boolean,
) {
    val id: PalettePackID get() = pack.id

    companion object {
        /** The packs in presentation order for an entitlement check. */
        fun all(isAllowed: (ProFeature) -> Boolean): List<PalettePackChoice> =
            PalettePack.all.map { PalettePackChoice(it, isSelectable = !it.requiresPro || isAllowed(ProFeature.themePacks)) }

        /** The pack whose colours are shown for [id]; an unknown stored ID shows Classic (what the app renders with). */
        fun displayedPack(id: PalettePackID): PalettePack = PalettePack.pack(id) ?: PalettePack.classic

        /** The colour used for the live preview tile: the pack's first colour. */
        fun previewColor(of: PalettePack): PaletteColor = of.colors[0]
    }
}

/** The profiles offered in Settings, in onboarding order. */
object ProfileChoices {
    val offered = listOf(UserProfile.elementary, UserProfile.secondary, UserProfile.university, UserProfile.other)

    /** The profile to show as selected; a stored unknown profile (newer app version) shows its `effective` one. */
    fun selection(profile: UserProfile): UserProfile = profile.effective

    /** Catalog key of the terminology the profile uses (`terminology.lesson` / `terminology.classLecture`). */
    fun terminologyKey(profile: UserProfile): String = ProfilePreset.of(profile).terminologyKey
}
