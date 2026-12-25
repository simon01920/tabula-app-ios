package sk.simondev.tabula.logic.launch

import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.logic.LaunchArguments
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField

/** Which deterministic data set `-TabulaSeed` loads into an in-memory repository. */
enum class SeedKind {
    /** No database at all: first launch, onboarding is shown. */
    empty,
    /** Onboarding finished (secondary profile) but nothing entered yet: empty states of Today/Timetable. */
    blank,
    /** Primary school (ZŠ), big vertical tiles. */
    elementary,
    /** Secondary school (gymnázium) with A/B weeks and overrides. */
    secondary,
    /** University (free-form times, lectures/seminars/labs, buildings). */
    university,
    /** English store preview data: UK class 11B, one plain week, Europe/London, Tue 2026-11-10 10:20. */
    preview,
    /** Same setup as `preview` (class 11B, 6-period bell grid, term, London) but no subjects, lessons or tasks. */
    previewBlank,
}

/** How the app gets the current instant. */
sealed interface ClockOverride {
    /** The real clock. */
    data object Live : ClockOverride
    /** Always this instant (screenshots: countdowns and "today" are stable). */
    data class Fixed(val date: Instant) : ClockOverride
}

/**
 * Launch options for deterministic screenshots and developers:
 *
 *     -TabulaScreen <route id>                   first screen
 *     -TabulaSeed <SeedKind>                     in-memory repository with deterministic sample data
 *     -TabulaNow <ISO-8601 instant> | live       fixed clock ("live" = real clock); only together with -TabulaSeed
 *     -TabulaTimeZone <IANA id>                  device time zone override, only with -TabulaSeed (default: the scenario's zone)
 *     -TabulaReminders fake|live                 with -TabulaSeed: `fake` (default, nothing reaches the system) or `live`
 *
 * Release builds ignore ALL of them: the app allows developer overrides only in debug builds.
 */
data class LaunchOptions(
    /** Requested first screen, unvalidated. Resolve it with a `RouteTable`. */
    val screen: String? = null,
    /** Seed data set, or null for the real on-disk store. */
    val seed: SeedKind? = null,
    /** Clock override; null = default (live without a seed, the scenario's reference instant with a seed). */
    val clock: ClockOverride? = null,
    /** Device time-zone override. */
    val timeZone: ZoneId? = null,
    /** With a seed: use the real notifications and alarms. Without one the real store always uses the real clients. */
    val liveReminders: Boolean = false,
    /** Problems with the given arguments, in argument order. Developer-facing text, shown by the debug screen. */
    val problems: List<String> = emptyList(),
) {
    companion object {
        const val seedKey = "TabulaSeed"
        const val nowKey = "TabulaNow"
        const val timeZoneKey = "TabulaTimeZone"
        const val remindersKey = "TabulaReminders"

        /** Every key the app reads from the launch intent. */
        val keys = listOf(LaunchArguments.screenKey, seedKey, nowKey, timeZoneKey, remindersKey)

        /** Parses [arguments]. Without [allowsDeveloperOverrides] (Release) every option is ignored and reported in `problems`. */
        fun of(arguments: LaunchArguments, allowsDeveloperOverrides: Boolean): LaunchOptions {
            val raw = keys.associateWith(arguments::value).filterValues { it != null }
            if (!allowsDeveloperOverrides) return LaunchOptions(problems = raw.keys.map { "-$it ignored in Release builds" })

            val problems = mutableListOf<String>()
            val screen = raw[LaunchArguments.screenKey]
            val seed = raw[seedKey]?.let { name ->
                SeedKind.entries.firstOrNull { it.name == name }
                    .also { if (it == null) problems += "-$seedKey \"$name\" unknown (${SeedKind.entries.joinToString("|")})" }
            }
            // A fixed clock or zone would stamp the real on-disk data (and the persisted clock) with fake times: both apply only to the
            // in-memory seed store.
            if (seed == null) {
                problems += (raw.keys - LaunchArguments.screenKey - seedKey)
                    .map { "-$it ignored without -$seedKey (only the in-memory seed store may use it)" }
                return LaunchOptions(screen, problems = problems)
            }
            val clock = raw[nowKey]?.let { text ->
                if (text == "live") ClockOverride.Live else parseInstant(text)?.let(ClockOverride::Fixed)
                    .also { if (it == null) problems += "-$nowKey \"$text\" is not ISO-8601 (e.g. 2026-10-13T10:20:00+02:00)" }
            }
            val zone = raw[timeZoneKey]?.let { id ->
                timeZone(id).also { if (it == null) problems += "-$timeZoneKey \"$id\" is not a known time zone" }
            }
            val reminders = raw[remindersKey]
            if (reminders != null && reminders != "fake" && reminders != "live") problems += "-$remindersKey \"$reminders\" unknown (fake|live)"
            return LaunchOptions(screen, seed, clock, zone, liveReminders = reminders == "live", problems = problems)
        }

        private val instantFormat: DateTimeFormatter = DateTimeFormatterBuilder().appendPattern("uuuu-MM-dd'T'HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd().appendOffsetId().toFormatter()

        /**
         * Parses an ISO-8601 instant with a UTC offset or `Z`, with or without fractional seconds. A value without an offset is rejected
         * (it would silently depend on the machine's zone).
         */
        fun parseInstant(text: String): Instant? = try {
            OffsetDateTime.parse(text, instantFormat).toInstant()
        } catch (_: DateTimeParseException) {
            null
        }
    }
}
