package sk.simondev.tabula.logic.settings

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
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.logic.export.ExportPageFit
import org.junit.jupiter.api.Assertions.assertEquals

class SettingsChoicesTests {
    @Test fun weekStartRoundTrips() {
        val system = WeekStartChoice.System
        fun day(weekday: Weekday) = WeekStartChoice.Weekday(weekday)
        WeekStartChoice.of(null) shouldBe system
        WeekStartChoice.of(Weekday.sunday).override shouldBe Weekday.sunday
        WeekStartChoice.options(null) shouldBe listOf(system, day(Weekday.monday), day(Weekday.sunday), day(Weekday.saturday))
        WeekStartChoice.options(Weekday.tuesday).last() shouldBe day(Weekday.tuesday)
        WeekStartChoice.options(Weekday.sunday).size shouldBe 4
    }

    @Test fun hourCycleMapsAndDegrades() {
        HourCycleChoice.of(HourCycle.auto) shouldBe HourCycleChoice.system
        HourCycleChoice.of(HourCycle("h11")) shouldBe HourCycleChoice.system
        HourCycleChoice.entries.map { HourCycleChoice.of(it.hourCycle) } shouldBe HourCycleChoice.entries.toList()
        AppSettings.untouchedDefaults.hourCycle shouldBe HourCycle.auto
        listOf(HourCycle.auto, HourCycle.h12, HourCycle.h24, HourCycle("h23x")).map(SettingsSummaries::hourCycleKey) shouldBe
            listOf("system", "h12", "h24", "system").map { "settings.calendar.hourcycle.$it" }
    }

    @Test fun timeZones() {
        val device = ZoneId.of("Europe/Bratislava")
        val tokyo = TimeZoneMode.Fixed("Asia/Tokyo")
        TimeZoneChoices.mode(TimeZoneModeKind.followDevice, tokyo, device) shouldBe TimeZoneMode.FollowDevice
        TimeZoneChoices.mode(TimeZoneModeKind.fixed, TimeZoneMode.FollowDevice, device) shouldBe TimeZoneMode.Fixed("Europe/Bratislava")
        TimeZoneChoices.mode(TimeZoneModeKind.fixed, tokyo, device) shouldBe tokyo
        TimeZoneModeKind.of(TimeZoneMode.Fixed("X")) shouldBe TimeZoneModeKind.fixed
        val known = listOf("Europe/Berlin", "America/New_York", "Asia/Tokyo")
        fun search(query: String, current: String? = null) = TimeZoneChoices.identifiers(query, current, known)
        search("") shouldBe listOf("America/New_York", "Asia/Tokyo", "Europe/Berlin")
        search("new york") shouldBe listOf("America/New_York")
        search("", "Asia/Tokyo").first() shouldBe "Asia/Tokyo"
        search("", "Mars/Olympus").first() shouldBe "Mars/Olympus"
        search("zzz", "Asia/Tokyo") shouldBe emptyList()
        TimeZoneChoices.displayName("America/New_York") shouldBe "America / New York"
        expect("Europe/Bratislava" in TimeZoneChoices.knownIdentifiers)
    }

    @Test fun palettePacksGateOnEntitlement() {
        PalettePackChoice.all { false }.map { it.isSelectable } shouldBe listOf(true, false, false, false)
        expect(PalettePackChoice.all { true }.all { it.isSelectable })
        PalettePackChoice.displayedPack(PalettePackID("future")).id shouldBe PalettePackID.classic
        PalettePackChoice.displayedPack(PalettePackID.ocean).id shouldBe PalettePackID.ocean
        expect(PalettePack.all.all { LessonTileStyle.of(PalettePackChoice.previewColor(it).value).textContrast >= 4.5 })
    }

    @Test fun profilesAndTerminology() {
        ProfileChoices.selection(UserProfile("future")) shouldBe UserProfile.other
        ProfileChoices.terminologyKey(UserProfile.university) shouldBe "terminology.classLecture"
        ProfileChoices.terminologyKey(UserProfile.secondary) shouldBe "terminology.lesson"
        ProfileChoices.offered shouldBe UserProfile.knownValues
    }

    @Test fun summariesCountTheActiveTimetable() {
        val scenario = SampleScenarios.secondary()
        SettingsSummaries.subjectCount(scenario.timetable.id, scenario.database) shouldBe 12
        expect(SettingsSummaries.periodCount(scenario.timetable, scenario.database)!! > 0)
        val rule = ReminderRuleDefaults.rule(ReminderTarget.homework, UserProfile.secondary, newID())
        listOf(emptyList(), listOf(rule), listOf(rule.copy(isEnabled = false))).map(SettingsSummaries::enabledReminderKinds) shouldBe listOf(0, 1, 0)
    }
}

class TimeSensitiveAvailabilityTests {
    private val timeSensitive = DeliveryTier.timeSensitive
    private val logic = TimeSensitiveAvailability

    @Test fun tierIsOfferedOnlyWhenSupported() {
        NotificationSettingState.entries.filter(logic::isAvailable) shouldBe listOf(NotificationSettingState.enabled, NotificationSettingState.disabled)
        expect(!logic.isAvailable(null))
        logic.offeredTiers(false) shouldBe listOf(DeliveryTier.standard, DeliveryTier.alarm)
        logic.offeredTiers(true) shouldBe listOf(DeliveryTier.standard, timeSensitive, DeliveryTier.alarm)
        logic.displayedTier(timeSensitive, false) shouldBe DeliveryTier.standard
        logic.displayedTier(timeSensitive, true) shouldBe timeSensitive
        logic.displayedTier(DeliveryTier.alarm, false) shouldBe DeliveryTier.alarm
        expect(logic.needsDowngradeFootnote(timeSensitive, false) && !logic.needsDowngradeFootnote(timeSensitive, true))
        expect(!logic.needsDowngradeFootnote(DeliveryTier.standard, false))
    }
}

class ReminderHealthTriageTests {
    private fun evaluate(
        auth: NotificationAuthorization = NotificationAuthorization.authorized, timeSensitive: NotificationSettingState = NotificationSettingState.notSupported,
        alarms: AlarmAuthorization = AlarmAuthorization.authorized, lowPower: Boolean = false, refresh: BackgroundRefreshState = BackgroundRefreshState.available,
    ) = ReminderHealthCheck.evaluate(
        ReminderHealthInput(
            NotificationSettingsSnapshot(auth, timeSensitive), alarms, DeviceReminderState(lowPower, refresh), 16, lastPlan = null,
            usage = ReminderHealthCheck.Usage(any = true, timeSensitive = true, loudAlarms = true),
        ),
    )
    private fun kinds(items: List<ReminderHealthItem>) = items.map { it.kind }
    private fun status(items: List<ReminderHealthItem>) = ReminderHealthTriage.summaryStatus(items)

    @Test fun unsupportedTimeSensitiveIsHiddenAndNeverAWarning() {
        val items = evaluate()
        expect(items.any { it.kind == ReminderHealthItem.Kind.timeSensitive && it.status == ReminderHealthStatus.warning }) // the raw row exists …
        expect(ReminderHealthItem.Kind.timeSensitive !in kinds(ReminderHealthTriage.checks(items) + ReminderHealthTriage.technical(items))) // … but is not shown
        expect(status(items) == ReminderHealthStatus.ok && !ReminderHealthTriage.needsAttention(items))
    }

    @Test fun permissionsAndDeviceSettingsRaiseTheSummary() {
        val off = evaluate(timeSensitive = NotificationSettingState.disabled)
        expect(ReminderHealthItem.Kind.timeSensitive in kinds(ReminderHealthTriage.checks(off)))
        val warning = ReminderHealthStatus.warning
        listOf(
            off, evaluate(auth = NotificationAuthorization.denied), evaluate(auth = NotificationAuthorization.notDetermined),
            evaluate(refresh = BackgroundRefreshState.denied), evaluate(lowPower = true), evaluate(alarms = AlarmAuthorization.denied),
            evaluate(refresh = BackgroundRefreshState.restricted), // the user cannot change it: information
        ).map(::status) shouldBe listOf(warning, ReminderHealthStatus.problem, warning, warning, warning, ReminderHealthStatus.problem, ReminderHealthStatus.ok)
    }

    @Test fun appSideLimitsAreTechnicalAndFocusOpensSettings() {
        val items = evaluate(alarms = AlarmAuthorization.unavailable)
        val technical = kinds(ReminderHealthTriage.technical(items))
        expect(technical.containsAll(listOf(ReminderHealthItem.Kind.pending, ReminderHealthItem.Kind.alarms, ReminderHealthItem.Kind.silentMode)), technical)
        expect(kinds(ReminderHealthTriage.checks(items)).none { it == ReminderHealthItem.Kind.pending || it == ReminderHealthItem.Kind.silentMode })
        status(items) shouldBe ReminderHealthStatus.ok
        val pending = items.first { it.kind == ReminderHealthItem.Kind.pending }
        pending.detail shouldBe LocalizedText("health.pending.detail", listOf(LocalizedArgument.Integer(16), LocalizedArgument.Integer(64)))
        ReminderHealthTriage.fallbackAction(pending) shouldBe null
        ReminderHealthTriage.fallbackAction(items.first { it.kind == ReminderHealthItem.Kind.focus }) shouldBe ReminderHealthAction.openAppSettings
        EnglishCatalog.missing(ReminderHealthCheck.allKeys) shouldBe emptyList()
    }
}

class PaletteRemapTests {
    private val database = SampleScenarios.secondary().database
    private val id = database.timetables[0].id
    private fun remap(pack: PalettePack, from: TabulaDatabase = database) = PaletteRemap.remapped(from, pack, Locale.US)

    @Test fun subjectsTakeTheColourAtTheSameIndexAndUndoRestoresOnlyTheColour() {
        val before = database.subjects.associateBy { it.id }
        val changed = remap(PalettePack.ocean)
        expect(changed.size >= 2)
        for (subject in changed) {
            val target = PalettePack.ocean.colors[PaletteRemap.packIndex(before.getValue(subject.id))!! % PalettePack.ocean.colors.size]
            subject.color shouldBe target.value
            subject.colorName shouldBe TextValue.Key(target.nameKey)
        }
        val store = Store(database)
        val applied = store.apply(PaletteRemap.mutation(changed)!!)
        expect(applied.validate().none { it.severity == ValidationIssue.Severity.error })
        // After the remap the user renames one subject and deletes another.
        val (renamedID, deletedID) = changed.map { it.id }
        store.apply(DatabaseMutation.upsert(applied.subjects.first { it.id == renamedID }.copy(name = "Renamed after apply")))
        store.apply(DatabaseMutation.delete(deletedID))
        val undone = store.apply(PaletteRemap.mutation(PaletteRemap.restored(changed.map { before.getValue(it.id) }, store.database), "undo palette")!!)
        for (subject in undone.subjects.filter { !it.isDeleted }) subject.color shouldBe before.getValue(subject.id).color
        undone.subjects.first { it.id == renamedID }.name shouldBe "Renamed after apply"
        expect(undone.subjects.first { it.id == deletedID }.isDeleted) // not resurrected
    }

    @Test fun ownPalettesCustomColoursAndNoOps() {
        val own = database.copy(timetables = database.timetables.with(0) { copy(palettePackID = PalettePackID.pastel) })
        expect(remap(PalettePack.ocean, own).none { it.timetableID == id })
        PaletteRemap.mutation(emptyList()) shouldBe null
        val classic = remap(PalettePack.classic).associateBy { it.id }
        remap(PalettePack.classic, database.copy(subjects = database.subjects.map { classic[it.id] ?: it })) shouldBe emptyList()
        // A custom colour uses the subject's position and keeps the user's colour name.
        val ordered = TimetableManagement.subjects(id, database, Locale.US)
        val custom = database.copy(
            subjects = database.subjects.withFirst({ it.id == ordered.last().id }) { copy(color = ColorValue.of("#123457")!!, colorName = TextValue.Literal("My blue")) },
        )
        val moved = remap(PalettePack.pastel, custom).first { it.id == ordered.last().id }
        moved.color shouldBe PalettePack.pastel.colors[(ordered.size - 1) % PalettePack.pastel.colors.size].value
        moved.colorName shouldBe TextValue.Literal("My blue")
    }
}

class QuietHoursDraftTests {
    private val stored = QuietHours(time("22:00"), time("07:00"))

    @Test fun editsAreShownAndWrittenOnce() {
        val draft = QuietHoursDraft()
        expect(draft.shown(stored) == stored && !draft.isPending)
        val second = stored.copy(start = time("21:30"))
        draft.edit(stored.copy(start = time("21:00")))
        draft.edit(second)
        expect(draft.isPending && draft.shown(stored) == second)
        draft.take(stored) shouldBe QuietHoursDraft.Commit.Write(second)
        expect(!draft.isPending)
        draft.take(second) shouldBe QuietHoursDraft.Commit.None
        draft.edit(second)
        draft.edit(stored)
        draft.take(stored) shouldBe QuietHoursDraft.Commit.None // back to the stored value
    }
}

class ReminderRuleEditingTests {
    private val editing = ReminderOffsetEditing
    private val evening = ReminderOffset.DaysBefore(1, ReminderOffsetEditing.defaultEvening)
    private fun rule(target: ReminderTarget, profile: UserProfile = UserProfile.other) = ReminderRuleDefaults.rule(target, profile, newID())

    @Test fun offsetTextUsesOneFormatPerShape() {
        fun number(value: Int) = LocalizedArgument.Integer(value)
        fun text(offset: ReminderOffset) = editing.text(offset)
        text(ReminderOffset.MinutesBefore(0)).key shouldBe "reminders.offset.atDue"
        text(ReminderOffset.MinutesBefore(15)) shouldBe LocalizedText("reminders.offset.minutesBefore", listOf(number(15)))
        text(ReminderOffset.MinutesBefore(120)) shouldBe LocalizedText("reminders.offset.hoursBefore", listOf(number(2)))
        text(ReminderOffset.MinutesBefore(90)).key shouldBe "reminders.offset.minutesBefore"
        text(ReminderOffset.DaysBefore(0, time("07:00"))) shouldBe LocalizedText("reminders.offset.sameDay", listOf(LocalizedArgument.Time(time("07:00"))))
        text(evening) shouldBe LocalizedText("reminders.offset.daysBefore", listOf(number(1), LocalizedArgument.Time(time("18:00"))))
        text(ReminderOffset.Unknown(JSONValue.Null)).key shouldBe "reminders.offset.unsupported"
    }

    @Test fun presetsAndConversions() {
        val available = editing.availablePresets(listOf(evening))
        expect(evening !in available && available.size == editing.presets.size - 1 && editing.adding(evening, listOf(evening)) == listOf(evening))
        editing.converting(ReminderOffset.MinutesBefore(5), ReminderOffsetKind.daysBefore) shouldBe evening
        editing.converting(ReminderOffset.DaysBefore(2, time("09:00")), ReminderOffsetKind.minutesBefore) shouldBe ReminderOffset.MinutesBefore(30)
        editing.converting(ReminderOffset.MinutesBefore(5), ReminderOffsetKind.minutesBefore) shouldBe ReminderOffset.MinutesBefore(5)
        val raw = ReminderOffset.Unknown(JSONValue.Text("x"))
        editing.converting(raw, ReminderOffsetKind.daysBefore) shouldBe raw
        editing.kind(raw) shouldBe null
    }

    @Test fun followUpChoicesKeepPayloadWhenKindIsUnchanged() {
        val hour = FollowUp.AfterMinutes(60)
        val custom = FollowUpOverride.Custom(FollowUp.AfterMinutes(30))
        val raw = FollowUp.Unknown(JSONValue.Text("future"))
        val kind = FollowUpMenuKind.entries.associateBy { it.name }
        fun rule(choice: String, current: FollowUp?) = FollowUpEditing.followUp(kind.getValue(choice), current)
        fun override(choice: String, current: FollowUpOverride) = FollowUpEditing.override(kind.getValue(choice), current)
        rule("afterMinutes", null) shouldBe FollowUp.AfterMinutes(120)
        rule("afterMinutes", hour) shouldBe hour
        rule("nextMorning", hour) shouldBe FollowUp.NextMorning(time("07:00"))
        rule("none", hour) shouldBe null
        rule("unsupported", raw) shouldBe raw
        override("afterMinutes", FollowUpOverride.Inherit) shouldBe FollowUpOverride.Custom(FollowUp.AfterMinutes(120))
        override("afterMinutes", custom) shouldBe custom
        override("inherit", custom) shouldBe FollowUpOverride.Inherit
        override("none", FollowUpOverride.Inherit) shouldBe FollowUpOverride.None
        listOf(FollowUpOverride.Inherit, FollowUpOverride.None, custom).map { FollowUpEditing.kind(it).name } shouldBe listOf("inherit", "none", "afterMinutes")
        FollowUpEditing.options(false, kind.getValue("none")).map { it.name } shouldBe listOf("none", "afterMinutes", "nextMorning")
        FollowUpEditing.options(true, kind.getValue("unsupported")).last().name shouldBe "unsupported"
        FollowUpEditing.options(true, kind.getValue("inherit")).first().name shouldBe "inherit"
        FollowUpEditing.minuteOptions(45) shouldBe listOf(30, 45, 60, 120, 180, 240, 360)
        FollowUpEditing.minuteOptions(60) shouldBe FollowUpEditing.minuteOptions
    }

    @Test fun defaultsComeFromTheProfilePresetElseFallback() {
        val homework = rule(ReminderTarget.homework, UserProfile.secondary)
        homework.offsets shouldBe listOf(ReminderOffset.DaysBefore(1, time("17:00")))
        homework.followUp shouldBe FollowUp.NextMorning(time("07:00"))
        expect(homework.isEnabled && homework.origin == RuleOrigin.preset)
        rule(ReminderTarget.todo).offsets shouldBe listOf(evening)
        rule(ReminderTarget.packTonight, UserProfile.university).offsets.size shouldBe 1
        ReminderRuleEditing.touched(homework).origin shouldBe RuleOrigin.user
        val empty = homework.copy(offsets = emptyList())
        expect(ReminderRuleEditing.isIncomplete(empty) && !ReminderRuleEditing.isIncomplete(empty.copy(isEnabled = false)))
    }

    @Test fun summaryAndVisibleKinds() {
        val exam = rule(ReminderTarget.exam)
        val two = exam.copy(offsets = exam.offsets + ReminderOffset.MinutesBefore(15))
        ReminderRuleSummary.lines(exam).first().key shouldBe "reminders.offset.daysBefore"
        ReminderRuleSummary.lines(two).first() shouldBe LocalizedText("reminders.summary.multiple", listOf(LocalizedArgument.Integer(2)))
        ReminderRuleSummary.lines(two.copy(tier = DeliveryTier.alarm)).last().key shouldBe "settings.reminders.alarm.title"
        ReminderRuleSummary.lines(two.copy(isEnabled = false)) shouldBe emptyList()
        // "Pack tonight" is hidden without bring lists unless an enabled rule exists.
        val pack = rule(ReminderTarget.packTonight).copy(isEnabled = true)
        fun visible(bring: Boolean, vararg rules: ReminderRule) = ReminderTarget.packTonight in ReminderKindList.visibleTargets(bring, rules.toList())
        listOf(visible(false), visible(true), visible(false, pack), visible(false, pack.copy(isEnabled = false))) shouldBe listOf(false, true, true, false)
        EnglishCatalog.missing(ReminderUIKeys.allKeys) shouldBe emptyList()
        ReminderTierInfo.titleKey(DeliveryTier("future")) shouldBe "settings.reminders.standard.title"
        ReminderHealthPresentation.testAlarmKey(AlarmScheduleOutcome.LimitReached) shouldBe "health.test.alarm.limit"
    }
}

class ExportFitTests {
    private val width = 842.0
    private val height = 595.0 // A4 landscape in points

    @Test fun imageScaleStaysWithinThePixelBudget() {
        for (pages in 1..6) {
            val scale = ExportPageFit.imageScale(width, height * pages)
            expect(width * scale * height * pages * scale <= ExportPageFit.imagePixelBudget && scale in 1.99..3.0, "$pages pages: $scale")
        }
        listOf(1, 2, 3, 6).map { ExportPageFit.imageScale(width, height * it) } shouldBe listOf(3.0, 3.0, 2.82, 1.99)
        ExportPageFit.imageScale(595.0, 842.0 * 6) shouldBe 1.99
        ExportPageFit.imageScale(100.0, 20_000.0) shouldBe 0.81 // 16 384 / 20 000: the side limit wins
        ExportPageFit.imageScale(0.0, 595.0) shouldBe 3.0
        ExportPageFit.imageScale(842.0, 595.0, preferred = 2.0) shouldBe 2.0
    }

    @Test fun hourHeightShrinksToThePage() {
        fun fit(available: Double, hours: Int, preferred: Double = 72.0) = ExportPageFit.hourHeight(available, hours * 60, preferred)
        listOf(fit(460.0, 6), fit(460.0, 8), fit(460.0, 16), fit(460.0, 24), fit(-10.0, 1), fit(460.0, 0), fit(460.0, 24, 15.0)) shouldBe
            listOf(72.0, 57.5, 28.75, ExportPageFit.minimumHourHeight, 20.0, 72.0, 15.0)
        assertEquals(74.0, fit(740.0, 10, 93.6), 1e-9)
    }

    @Test fun weekTimeBlocksFallBackWhenTooNarrow() {
        fun choose(columns: Int, lanes: Int, width: Double, gutter: Double = 46.0) = TimeBlockFit.choose(columns, lanes, width, gutter)
        listOf(
            choose(7, 1, 359.0), choose(7, 2, 359.0), choose(7, 1, 359.0, 62.0), choose(5, 2, 359.0), choose(5, 3, 359.0), choose(7, 2, 424.0),
            choose(0, 1, 10.0), choose(5, 0, 359.0),
        ).map { it == TimeBlockFit.blocks } shouldBe listOf(true, false, false, true, false, true, true, true)
        TimeBlockFit.minimumColumnWidth shouldBe GridMode.minimumColumnWidth
    }
}
