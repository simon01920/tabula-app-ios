package sk.simondev.tabula.logic.launch

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

class LaunchArgumentsTests {
    private fun value(name: String, vararg arguments: String) = LaunchArguments(listOf("app") + arguments).value(name)

    @Test fun values() {
        value("TabulaScreen", "-TabulaScreen", "debug") shouldBe "debug"
        value("TabulaScreen") shouldBe null
        value("TabulaScreen", "-TabulaScreen") shouldBe null
        value("TabulaScreen", "-TabulaScreen", "-Other", "x") shouldBe null
        value("TabulaScreen", "-TabulaScreen", "a", "-TabulaScreen", "b") shouldBe "b"
        val both = arrayOf("-AppleLanguages", "(sk)", "-TabulaScreen", "timetable-week")
        value("TabulaScreen", *both) shouldBe "timetable-week"
        value("AppleLanguages", *both) shouldBe "(sk)"
        value("TabulaScreen", "-TabulaScreenX", "debug") shouldBe null
    }
}

class LaunchOptionsTests {
    private fun parse(vararg arguments: String, debug: Boolean = true) = LaunchOptions.of(LaunchArguments(listOf("app") + arguments), debug)

    @Test fun noArgumentsMeansRealStoreAndLiveDefaults() = parse() shouldBe LaunchOptions()

    @Test fun seedNowZoneAndScreen() {
        parse(
            "-TabulaScreen", "today", "-TabulaSeed", "secondary", "-TabulaNow", "2026-10-13T10:20:00+02:00", "-TabulaTimeZone", "Europe/Bratislava",
        ) shouldBe LaunchOptions(
            "today", SeedKind.secondary, ClockOverride.Fixed(Instant.ofEpochSecond(1_791_879_600)), ZoneId.of("Europe/Bratislava"),
        )
    }

    @Test fun everySeedParses() = SeedKind.entries.forEach { parse("-TabulaSeed", it.name).seed shouldBe it }

    @Test fun instantFormats() {
        LaunchOptions.parseInstant("2026-10-13T08:20:00Z") shouldBe Instant.ofEpochSecond(1_791_879_600)
        LaunchOptions.parseInstant("2026-10-13T08:20:00.500Z") shouldBe Instant.ofEpochMilli(1_791_879_600_500)
        // Without an offset the instant would depend on the machine's zone: rejected.
        LaunchOptions.parseInstant("2026-10-13T10:20:00") shouldBe null
        LaunchOptions.parseInstant("13.10.2026") shouldBe null
    }

    @Test fun liveClockAndProblems() {
        parse("-TabulaSeed", "blank", "-TabulaNow", "live").clock shouldBe ClockOverride.Live
        // An unknown seed means the real store, so the clock and zone problems name the missing seed.
        val bad = parse("-TabulaSeed", "college", "-TabulaNow", "tomorrow", "-TabulaTimeZone", "Mars/Olympus")
        expect(bad.seed == null && bad.clock == null && bad.timeZone == null)
        bad.problems.size shouldBe 3
        expect("college" in bad.problems[0])
        parse("-TabulaSeed", "blank", "-TabulaNow", "tomorrow", "-TabulaTimeZone", "Mars/Olympus").problems.size shouldBe 2
    }

    @Test fun clockAndZoneNeedTheInMemorySeed() {
        // Never with the real file store: fixed times would be stamped into persisted data and the clock.
        parse("-TabulaNow", "2026-10-13T08:20:00Z", "-TabulaTimeZone", "Asia/Tokyo") shouldBe LaunchOptions(
            problems = listOf(
                "-TabulaNow ignored without -TabulaSeed (only the in-memory seed store may use it)",
                "-TabulaTimeZone ignored without -TabulaSeed (only the in-memory seed store may use it)",
            ),
        )
    }

    @Test fun releaseIgnoresEveryLaunchOptionIncludingTheScreen() {
        parse(
            "-TabulaScreen", "today", "-TabulaSeed", "secondary", "-TabulaNow", "2026-10-13T08:20:00Z", "-TabulaReminders", "live", debug = false,
        ) shouldBe LaunchOptions(
            problems = listOf("Screen", "Seed", "Now", "Reminders").map { "-Tabula$it ignored in Release builds" },
        )
    }

    @Test fun remindersAreFakeInSeedModeUnlessLiveIsRequested() {
        expect(!parse("-TabulaSeed", "secondary").liveReminders)
        expect(!parse("-TabulaSeed", "secondary", "-TabulaReminders", "fake").liveReminders)
        expect(parse("-TabulaSeed", "secondary", "-TabulaReminders", "live").liveReminders)
        val typo = parse("-TabulaSeed", "secondary", "-TabulaReminders", "real")
        expect(!typo.liveReminders)
        typo.problems shouldBe listOf("-TabulaReminders \"real\" unknown (fake|live)")
        parse("-TabulaReminders", "fake").problems shouldBe
            listOf("-TabulaReminders ignored without -TabulaSeed (only the in-memory seed store may use it)")
    }
}

class LaunchHoldTests {
    @Test fun alreadyLoadedNeverShowsTheMark() = expect(!LaunchHold.showsLaunch(isLoading = false, markAppeared = false, holdFinished = false))

    @Test fun aMarkOnScreenStaysForItsSwipe() {
        expect(LaunchHold.showsLaunch(isLoading = true, markAppeared = false, holdFinished = false))
        expect(LaunchHold.showsLaunch(isLoading = false, markAppeared = true, holdFinished = false))
        expect(!LaunchHold.showsLaunch(isLoading = false, markAppeared = true, holdFinished = true))
        expect(LaunchHold.showsLaunch(isLoading = true, markAppeared = true, holdFinished = true))
    }

    @Test fun reduceMotionHasNoHoldAndNoFade() {
        LaunchHold.holdDuration(reduceMotion = true).inWholeMilliseconds shouldBe 0
        LaunchHold.fadeDuration(reduceMotion = true) shouldBe null
        LaunchHold.holdDuration(reduceMotion = false).inWholeMilliseconds shouldBe 300
        LaunchHold.fadeDuration(reduceMotion = false)?.inWholeMilliseconds shouldBe 200
    }
}
