package sk.simondev.tabula.logic.theme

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

private typealias Ref = DesignTokens.Reference
private typealias Min = DesignTokens.Minimum

class DesignTokenContrastTests {
    /** The token on every surface of its appearance reaches [minimum], in all four variants. */
    private fun expectOnSurfaces(token: ColorToken, minimum: Double) {
        for (variant in token.variants) for (surface in Ref.surfaces(variant.isDark)) {
            expect(variant.color.contrastRatio(surface) >= minimum, "${variant.color} on $surface")
        }
    }
    /** [label] on the fill [on] reaches [minimum] in every variant. */
    private fun expectOnFill(label: ColorToken, on: ColorToken, minimum: Double) {
        for (variant in on.variants) {
            expect(label.resolved(variant.isDark, variant.increasedContrast).contrastRatio(variant.color) >= minimum, "label on ${variant.color}")
        }
    }

    @Test fun textColoursAreReadableOnEveryCard() {
        for (token in listOf(DesignTokens.ink, DesignTokens.correction, DesignTokens.pencil)) expectOnSurfaces(token, Min.text)
        expect(DesignTokens.ink.light.contrastRatio(ColorValue.white) >= 8.4 && DesignTokens.ink.dark.contrastRatio(Ref.darkCard) >= 7.0)
        expect(DesignTokens.correction.light.contrastRatio(ColorValue.white) >= 5.6 && DesignTokens.correction.dark.contrastRatio(Ref.darkCard) >= 6.0)
        // The system secondary label that pencil replaces for data is below 4.5.
        expect(Ref.lightSecondaryLabel.contrastRatio(ColorValue.white) < Min.text)
        // "Changed" is drawn only in list cells (white light card).
        for (variant in DesignTokens.changed.variants) for (surface in if (variant.isDark) Ref.darkSurfaces else listOf(Ref.lightCard)) {
            expect(variant.color.contrastRatio(surface) >= Min.text)
        }
    }

    @Test fun increaseContrastInkIsStrongerThanDefault() {
        val ink = DesignTokens.ink
        expect(ink.lightIncreasedContrast.contrastRatio(ColorValue.white) > ink.light.contrastRatio(ColorValue.white))
        expect(ink.darkIncreasedContrast.contrastRatio(Ref.darkCard) > ink.dark.contrastRatio(Ref.darkCard))
        ink.lightIncreasedContrast shouldBe ColorValue.of("#1A2F85")
    }

    @Test fun labelsOnFills() {
        expectOnFill(DesignTokens.onInk, DesignTokens.ink, Min.text)
        expectOnFill(DesignTokens.onCorrection, DesignTokens.correction, Min.text)
        expectOnFill(DesignTokens.onHighlighter, DesignTokens.highlighter, 16.0)
        // Why onInk exists: white on the dark-mode ink would fail.
        expect(ColorValue.white.contrastRatio(DesignTokens.ink.dark) < Min.largeText)
        expect(ColorValue.black.contrastRatio(DesignTokens.highlighter.light) >= Min.nonText)
        // "Pro" on its tinted capsule.
        for (variant in DesignTokens.ink.variants) for (surface in Ref.surfaces(variant.isDark)) {
            val capsule = variant.color.copy(alpha = DesignTokens.proBadgeFillAlpha).composited(surface)
            expect(variant.color.contrastRatio(capsule) >= Min.text, "Pro on $capsule")
        }
    }

    @Test fun neutralRingsAndOutlinesReachNonTextMinimum() {
        for (surface in Ref.lightSurfaces) expect(Ref.lightSecondaryLabel.contrastRatio(surface) >= Min.nonText, surface)
        for (surface in Ref.darkSurfaces) expect(Ref.darkSecondaryLabel.contrastRatio(surface) >= Min.nonText, surface)
        expect(Ref.lightTertiaryLabel.contrastRatio(ColorValue.white) < Min.nonText) // why the tertiary label is not used
    }

    @Test fun tokenResolution() {
        val token = ColorToken(ColorValue.white, ColorValue.black)
        token.resolved(isDark = false, increasedContrast = true) shouldBe ColorValue.white // defaults to the base variant
        token.resolved(isDark = true, increasedContrast = true) shouldBe ColorValue.black
        token.variants.size shouldBe 4
    }
}

class LessonTileStyleTests {
    private fun style(hex: String) = LessonTileStyle.of(ColorValue.of(hex)!!)

    @Test fun everyPaletteColourHasLegibleText() {
        for (colour in PalettePack.all.flatMap { it.colors }) {
            val style = LessonTileStyle.of(colour.value)
            expect(style.textContrast >= 4.5 && style.foreground in listOf(ColorValue.black, ColorValue.white), colour.nameKey)
            for (isDark in listOf(false, true)) expect(style.past(isDark).textContrast >= 4.5, "${colour.nameKey} past dark=$isDark")
        }
    }

    @Test fun outlinesOnlyWhenTheTileMeltsIntoThePage() {
        listOf("#FDFFB6", "#0B2545", "#E53935").map { style(it).run { needsOutline(false) to needsOutline(true) } } shouldBe
            listOf(true to false, false to true, false to false)
    }

    @Test fun translucentColoursAreCompositedFirst() {
        val style = LessonTileStyle.of(ColorValue(0, 0, 0, 0))
        expect(style.background == ColorValue.white && style.foreground == ColorValue.black)
    }
}

class AppSymbolTests {
    @Test fun oneWellFormedSymbolPerConcept() {
        val names = AppSymbol.entries.map { it.rawValue }
        names.toSet().size shouldBe names.size
        expect(names.all(Regex("[a-z0-9]+(\\.[a-z0-9]+)*")::matches))
        expect("arrow.triangle.2.circlepath" !in names) // ↻ is the repeat / sync glyph, never "changed"
    }

    @Test fun reviewMappings() {
        mapOf(
            AppSymbol.room to "mappin.and.ellipse", AppSymbol.repeats to "repeat", AppSymbol.timeChanged to "clock.badge.exclamationmark",
            AppSymbol.roomChanged to "arrow.right.square", AppSymbol.substitute to "person.2.badge.gearshape",
            AppSymbol.cancelled to "xmark.circle.fill", AppSymbol.extraLesson to "plus.circle.fill",
        ).forEach { (symbol, name) -> symbol.rawValue shouldBe name }
        LessonBadges.taskSymbol shouldBe AppSymbol.task.rawValue
        DayChangeDraft.Kind.cancelLesson.symbol shouldBe AppSymbol.cancelled
        DayChangeDraft.Kind.shortDay.symbol shouldBe AppSymbol.timeChanged
        expect(AppSymbol.Tab.tasks == AppSymbol.task && AppSymbol.Tab.exams == AppSymbol.exam)
    }

    @Test fun changeAndStatusSymbols() {
        val expected = mapOf(
            ModificationReason.timeChanged to AppSymbol.timeChanged, ModificationReason.roomChanged to AppSymbol.roomChanged,
            ModificationReason.buildingChanged to AppSymbol.roomChanged, ModificationReason.teacherChanged to AppSymbol.substitute,
            ModificationReason.subjectChanged to AppSymbol.subjectChanged, ModificationReason.notesChanged to AppSymbol.changed,
        )
        expected.forEach { (reason, symbol) -> AppSymbol.change(listOf(reason)) shouldBe symbol }
        AppSymbol.change(listOf(ModificationReason.timeChanged, ModificationReason.roomChanged)) shouldBe AppSymbol.changed
        AppSymbol.change(emptyList()) shouldBe AppSymbol.changed
        AppSymbol.status(ResolvedLesson.Status.scheduled, emptyList()) shouldBe null
        AppSymbol.status(ResolvedLesson.Status.cancelled, emptyList()) shouldBe AppSymbol.cancelled
        AppSymbol.status(ResolvedLesson.Status.added, emptyList()) shouldBe AppSymbol.extraLesson
        AppSymbol.status(ResolvedLesson.Status.modified, listOf(ModificationReason.teacherChanged)) shouldBe AppSymbol.substitute
    }
}

class TimeFormatLocaleTests {
    private fun formatter(tag: String, cycle: HourCycle = HourCycle.auto) =
        TimetableFormatter(Locale.forLanguageTag(tag), cycle, SampleScenarios.timeZone, IcuTextFormats)

    @Test fun systemIsTheDefaultAndKeepsTheDeviceClock() {
        for (setting in listOf(HourCycle.auto, HourCycle("future"))) {
            TimeFormatLocale.effectiveChoice(setting) shouldBe HourCycleChoice.system
            TimeFormatLocale.locale(Locale.US, setting) shouldBe Locale.US
        }
        TimeFormatLocale.effectiveChoice(HourCycle.h24) shouldBe HourCycleChoice.h24
    }

    @Test fun overrideChangesOnlyTheHourCycle() {
        for (tag in listOf("sr-Latn-RS", "zh-Hans-CN", "pt-BR", "en-GB", "sk-SK", "en-US-u-fw-mon")) for (setting in listOf(HourCycle.h12, HourCycle.h24)) {
            val system = Locale.forLanguageTag(tag)
            val result = TimeFormatLocale.locale(system, setting)
            result.getUnicodeLocaleType("hc") shouldBe setting.rawValue.let { if (it == "h24") "h23" else it }
            listOf(result.language, result.script, result.country, result.getUnicodeLocaleType("fw")) shouldBe
                listOf(system.language, system.script, system.country, system.getUnicodeLocaleType("fw"))
            formatter(tag, setting).locale shouldBe result
        }
        formatter("en-US", HourCycle.h24).time(time("17:00")) shouldBe "17:00"
    }

    @Test fun scriptSurvivesInFormattedText() {
        val text = formatter("sr-Latn-RS", HourCycle.h24).contextualDate(date("2026-10-13"), date("2026-10-13"))
        expect(text.none { it in 'Ѐ'..'ӿ' }, text)
    }

    @Test fun contextualDatesOmitTheCurrentYearOnly() {
        fun text(tag: String, day: String, today: String, style: TimetableFormatter.ContextualDateStyle = TimetableFormatter.ContextualDateStyle.full) =
            formatter(tag).contextualDate(date(day), date(today), style)
        text("en-US", "2026-10-13", "2026-10-13") shouldBe "Tuesday, October 13"
        text("en-US", "2027-01-04", "2026-12-31") shouldBe "Monday, January 4, 2027"
        expect("2026" in text("en-US", "2026-12-31", "2027-01-01") && "2027" !in text("en-US", "2027-01-01", "2027-01-01"))
        expect("2026" in text("en-US", "2026-03-01", "2027-03-01", TimetableFormatter.ContextualDateStyle.dayMonth))
        text("sk-SK", "2026-10-13", "2026-10-01").let { expect("utorok" in it && "2026" !in it, it) }
        text("en-US", "2026-10-13", "2026-01-01", TimetableFormatter.ContextualDateStyle.abbreviated)
            .let { expect("Tue" in it && "Oct" in it && "Tuesday" !in it, it) }
        text("de-DE", "2026-10-13", "2026-05-05", TimetableFormatter.ContextualDateStyle.dayMonth)
            .let { expect("13" in it && "Dienstag" !in it && "2026" !in it, it) }
    }
}
