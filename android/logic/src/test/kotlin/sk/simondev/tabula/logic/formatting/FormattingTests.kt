package sk.simondev.tabula.logic.formatting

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
import sk.simondev.tabula.logic.widgets.ExamDisplay
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

private fun formatter(tag: String, cycle: HourCycle = HourCycle.auto) =
    TimetableFormatter(Locale.forLanguageTag(tag), cycle, ZoneId.of("Europe/Bratislava"), IcuTextFormats)

/** The narrow / thin spaces ICU puts around AM/PM and in ranges as plain spaces. */
private fun plain(text: String): String = text.replace(Regex("[\u202F\u2009\u00A0]"), " ")

class TimetableFormatterTests {
    private val afternoon = time("13:05")

    @Test fun hourCycleFollowsLocaleUnlessOverridden() {
        plain(formatter("en-US").time(afternoon)) shouldBe "1:05 PM"
        formatter("en-US", HourCycle.h24).time(afternoon) shouldBe "13:05"
        formatter("sk-SK").time(afternoon) shouldBe "13:05"
        plain(formatter("sk-SK", HourCycle.h12).time(afternoon)) shouldBe "1:05 PM"
        formatter("de-DE", HourCycle("future")).time(afternoon) shouldBe "13:05" // unknown → auto
    }

    @Test fun instantsUseTheContextZone() {
        formatter("sk-SK").time(Instant.ofEpochSecond(1_791_879_600)) shouldBe "10:20"
        // DST end night: 00:30 UTC = 02:30 CEST, 01:30 UTC = 02:30 CET.
        formatter("sk-SK").time(Instant.ofEpochSecond(1_792_888_200)) shouldBe "2:30"
        formatter("sk-SK").time(Instant.ofEpochSecond(1_792_891_800)) shouldBe "2:30"
    }

    @Test fun dateRangeNamesBothDaysAndYears() {
        val range = LocalDateRange(LocalDate.parse("2026-12-23")!!, LocalDate.parse("2027-01-07")!!)
        plain(formatter("en-US").dateRange(range)) shouldBe "Dec 23, 2026 – Jan 7, 2027"
        plain(formatter("sk-SK").dateRange(range)) shouldBe "23. 12. 2026 – 7. 1. 2027"
    }

    @Test fun wallClockTimesIgnoreDST() {
        plain(formatter("sk-SK").timeRange(time("08:55"), time("09:40"))) shouldBe "8:55 – 9:40"
        plain(formatter("en-US").timeRange(time("08:55"), time("09:40"))) shouldBe "8:55 – 9:40 AM"
        expect(formatter("de-DE").timeRange(time("08:55"), time("09:40")).endsWith("Uhr"))
    }

    @Test fun dates() {
        val day = date("2026-10-13")
        formatter("en-US").date(day, TimetableFormatter.DateStyle.abbreviated) shouldBe "Oct 13, 2026"
        formatter("en-US").date(day, TimetableFormatter.DateStyle.numeric) shouldBe "10/13/2026"
        plain(formatter("sk-SK").date(day, TimetableFormatter.DateStyle.numeric)) shouldBe "13. 10. 2026"
        formatter("en-US").date(day, TimetableFormatter.DateStyle.full) shouldBe "Tuesday, October 13, 2026"
        formatter("en-US").weekdayName(Weekday.tuesday) shouldBe "Tuesday"
        formatter("sk-SK").weekdayName(Weekday.tuesday) shouldBe "utorok"
        formatter("en-US").weekdayName(Weekday.sunday, TimetableFormatter.WeekdayWidth.abbreviated) shouldBe "Sun"
    }

    @Test fun lists() {
        formatter("en-US").list(listOf("kit", "shoes", "water")) shouldBe "kit, shoes, and water"
        plain(formatter("sk-SK").list(listOf("úbor", "prezuvky"))) shouldBe "úbor a prezuvky"
    }
}

class LocalizedTextRendererTests {
    private val renderer = renderer(Locale.US)

    @Test fun catalogIsReadable() = expect(EnglishCatalog.values.size > 200)

    @Test fun coreTextWithArguments() {
        renderer.string(LocalizedText("reminder.exam.title", listOf(LocalizedArgument.Text("Písomka")))) shouldBe "Exam: Písomka"
        val text = LocalizedText(
            "reminder.exam.inDaysAt",
            listOf(LocalizedArgument.Integer(3), LocalizedArgument.Date(date("2026-10-22")), LocalizedArgument.Time(time("10:00"))),
        )
        renderer.string(text) shouldBe "In 3 days, on Oct 22, 2026 at 10:00"
    }

    @Test fun nestedTextAndMissingKey() {
        val nested = LocalizedText("reminder.exam.title", listOf(LocalizedArgument.Localized(LocalizedText("terminology.lesson"))))
        renderer.string(nested) shouldBe "Exam: Lesson"
        renderer.string(LocalizedText("no.such.key")) shouldBe "no.such.key"
        expect(renderer.isMissing("no.such.key"))
    }

    @Test fun substitutionEdgeCases() {
        fun text(value: String) = CatalogArgument.Text(value)
        CatalogFormat.substitute("%2\$@ / %1\$@", listOf(text("a"), text("b"))) shouldBe "b / a"
        CatalogFormat.substitute("%lld%% of %@", listOf(CatalogArgument.Integer(50), text("x"))) shouldBe "50% of x"
        CatalogFormat.substitute("%@ and %@", listOf(text("only"))) shouldBe "only and ?"
        CatalogFormat.substitute("100%", emptyList()) shouldBe "100%"
    }
}

class CountdownFormatTests {
    @Test fun formats() {
        CountdownFormat.string(25 * 60.0) shouldBe "25:00"
        CountdownFormat.string(307.0) shouldBe "5:07"
        CountdownFormat.string(3723.0) shouldBe "1:02:03"
        CountdownFormat.string(-5.0) shouldBe "0:00"
    }
}

class DynamicL10nKeyTests {
    @Test fun everyDynamicKeyIsInTheCatalog() {
        EnglishCatalog.missing(DynamicL10nKeys.allKeys) shouldBe emptyList()
        expect(DynamicL10nKeys.allKeys.size > 40)
    }

    @Test fun issueAndFamilyKeysExist() {
        EnglishCatalog.missing(
            DayChangeDraft.Kind.entries.map { it.l10nKey } + TimetableViewKind.knownValues.map(TimetableViewChoice::nameKey) +
                TimetableDraft.RotationKind.entries.map(DynamicL10nKeys::rotationKind),
        ) shouldBe emptyList()
    }

    @Test fun profileKeysMatchWhatSettingsShows() =
        EnglishCatalog.missing(ProfileChoices.offered.map(DynamicL10nKeys::profile)) shouldBe emptyList()

    /** Android only: every dotted key literal in the logic sources is in the catalog or the overrides, not only the listed ones. */
    @Test fun everyKeyLiteralInTheSourcesExists() {
        val families = (EnglishCatalog.values.keys + EnglishCatalog.overrides).map { it.substringBefore('.') }.toSet()
        val literal = Regex("\"([a-zA-Z0-9]+(?:\\.[a-zA-Z0-9]+)+)\"")
        val found = RepositoryFile.file("android/logic/src/main/kotlin").walk().filter { it.extension == "kt" && it.name != "AppSymbol.kt" }
            .flatMap { file -> literal.findAll(file.readText()).map { it.groupValues[1] } }.filter { it.substringBefore('.') in families }.toSet()
        // Dotted names that are not texts, each by its origin: symbols and route ids.
        val symbols = (AppSymbol.entries.map { it.rawValue } + ExamDisplay.Escalation.entries.map { it.symbolName }).toSet()
        val routes = EditorContext.RouteID::class.java.declaredFields.filter { it.type == String::class.java }.map { it.get(null) as String }.toSet()
        expect("editor.lesson" in routes)
        expect(found.size > 100, "only ${found.size} literals")
        val alarmResults = setOf("alarm.failed", "alarm.limit", "alarm.notAuthorized", "alarm.sent") // reminder diagnostics
        EnglishCatalog.missing((found - symbols - routes - alarmResults).sorted()) shouldBe DynamicL10nKeys.termBases.sorted()
    }
}
