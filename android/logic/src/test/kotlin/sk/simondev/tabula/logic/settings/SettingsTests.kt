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
