package sk.simondev.tabula.logic.reminders

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.reminders.ui.*

class ReminderRuleEditingTests {
    private fun minutes(value: Int) = ReminderOffset.MinutesBefore(value)
    private fun days(value: Int, at: String) = ReminderOffset.DaysBefore(value, time(at))
    private fun after(minutes: Int) = FollowUp.AfterMinutes(minutes)
    private fun rule(target: ReminderTarget, profile: UserProfile = UserProfile.other) = ReminderRuleDefaults.rule(target, profile, newID())

    @Test fun offsetTextUsesOneFormatPerShape() {
        fun text(key: String, vararg args: LocalizedArgument) = LocalizedText("reminders.offset.$key", args.toList())
        fun number(value: Int) = LocalizedArgument.Integer(value)
        val cases = listOf(
            minutes(0) to text("atDue"), minutes(15) to text("minutesBefore", number(15)), minutes(120) to text("hoursBefore", number(2)),
            minutes(90) to text("minutesBefore", number(90)), days(0, "07:00") to text("sameDay", LocalizedArgument.Time(time("07:00"))),
            days(1, "18:00") to text("daysBefore", number(1), LocalizedArgument.Time(time("18:00"))),
            ReminderOffset.Unknown(JSONValue.Null) to text("unsupported"),
        )
        for ((offset, expected) in cases) ReminderOffsetEditing.text(offset) shouldBe expected
    }

    @Test fun presetsAreNotOfferedTwice() {
        val existing = listOf(days(1, "18:00"))
        val available = ReminderOffsetEditing.availablePresets(excluding = existing)
        expect(existing[0] !in available)
        available.size shouldBe ReminderOffsetEditing.presets.size - 1
        ReminderOffsetEditing.adding(existing[0], to = existing) shouldBe existing
    }

    @Test fun convertingKindsKeepsUnknownAndSeedsDefaults() {
        ReminderOffsetEditing.converting(minutes(5), ReminderOffsetKind.daysBefore) shouldBe days(1, "18:00")
        ReminderOffsetEditing.converting(days(2, "09:00"), ReminderOffsetKind.minutesBefore) shouldBe minutes(30)
        ReminderOffsetEditing.converting(minutes(5), ReminderOffsetKind.minutesBefore) shouldBe minutes(5)
        val raw = ReminderOffset.Unknown(JSONValue.Text("x"))
        ReminderOffsetEditing.converting(raw, ReminderOffsetKind.daysBefore) shouldBe raw
        ReminderOffsetEditing.kind(raw) shouldBe null
    }

    @Test fun ruleFollowUpChoicesKeepPayloadWhenKindIsUnchanged() {
        FollowUpEditing.followUp(FollowUpMenuKind.afterMinutes, null) shouldBe after(120)
        FollowUpEditing.followUp(FollowUpMenuKind.afterMinutes, after(60)) shouldBe after(60)
        FollowUpEditing.followUp(FollowUpMenuKind.nextMorning, after(60)) shouldBe FollowUp.NextMorning(time("07:00"))
        FollowUpEditing.followUp(FollowUpMenuKind.none, after(60)) shouldBe null
        val raw = FollowUp.Unknown(JSONValue.Text("future"))
        FollowUpEditing.followUp(FollowUpMenuKind.unsupported, raw) shouldBe raw
        FollowUpEditing.options(false, FollowUpMenuKind.none) shouldBe
            listOf(FollowUpMenuKind.none, FollowUpMenuKind.afterMinutes, FollowUpMenuKind.nextMorning)
        FollowUpEditing.options(true, FollowUpMenuKind.unsupported).last() shouldBe FollowUpMenuKind.unsupported
        FollowUpEditing.options(true, FollowUpMenuKind.inherit).first() shouldBe FollowUpMenuKind.inherit
    }

    @Test fun overrideFollowUpMapsBothWays() {
        val custom = FollowUpOverride.Custom(after(30))
        FollowUpEditing.kind(FollowUpOverride.Inherit) shouldBe FollowUpMenuKind.inherit
        FollowUpEditing.kind(FollowUpOverride.None) shouldBe FollowUpMenuKind.none
        FollowUpEditing.kind(custom) shouldBe FollowUpMenuKind.afterMinutes
        FollowUpEditing.override(FollowUpMenuKind.afterMinutes, FollowUpOverride.Inherit) shouldBe FollowUpOverride.Custom(after(120))
        FollowUpEditing.override(FollowUpMenuKind.afterMinutes, custom) shouldBe custom
        FollowUpEditing.override(FollowUpMenuKind.inherit, custom) shouldBe FollowUpOverride.Inherit
        FollowUpEditing.override(FollowUpMenuKind.none, FollowUpOverride.Inherit) shouldBe FollowUpOverride.None
        FollowUpEditing.minuteOptions(including = 45) shouldBe listOf(30, 45, 60, 120, 180, 240, 360)
        FollowUpEditing.minuteOptions(including = 60) shouldBe FollowUpEditing.minuteOptions
    }

    @Test fun defaultsComeFromTheProfilePresetElseFallback() {
        val homework = rule(ReminderTarget.homework, UserProfile.secondary)
        homework.offsets shouldBe listOf(days(1, "17:00"))
        homework.followUp shouldBe FollowUp.NextMorning(time("07:00"))
        expect(homework.isEnabled && homework.origin == RuleOrigin.preset)
        rule(ReminderTarget.todo).offsets shouldBe listOf(days(1, "18:00"))
        rule(ReminderTarget.packTonight, UserProfile.university).offsets.size shouldBe 1
    }

    @Test fun editingMarksTheRuleUserMade() {
        val rule = rule(ReminderTarget.exam)
        rule.origin shouldBe RuleOrigin.preset
        ReminderRuleEditing.touched(rule).origin shouldBe RuleOrigin.user
        val empty = rule.copy(offsets = emptyList())
        expect(ReminderRuleEditing.isIncomplete(empty) && !ReminderRuleEditing.isIncomplete(empty.copy(isEnabled = false)))
    }

    @Test fun summaryNeverConcatenates() {
        val rule = rule(ReminderTarget.exam)
        val twice = rule.copy(offsets = listOf(rule.offsets[0], minutes(15)), tier = DeliveryTier.alarm)
        ReminderRuleSummary.lines(rule.copy(offsets = rule.offsets.take(1))).map { it.key } shouldBe listOf("reminders.offset.daysBefore")
        ReminderRuleSummary.lines(twice) shouldBe listOf(
            LocalizedText("reminders.summary.multiple", listOf(LocalizedArgument.Integer(2))), LocalizedText("settings.reminders.alarm.title"),
        )
        ReminderRuleSummary.lines(twice.copy(isEnabled = false)) shouldBe emptyList()
    }

    @Test fun packTonightHiddenWithoutBringList() {
        val pack = ReminderTarget.packTonight
        val rule = rule(pack)
        expect(pack !in ReminderKindList.visibleTargets(false, emptyList()))
        expect(pack in ReminderKindList.visibleTargets(true, emptyList()))
        expect(pack in ReminderKindList.visibleTargets(false, listOf(rule)))
        expect(pack !in ReminderKindList.visibleTargets(false, listOf(rule.copy(isEnabled = false))))
    }

    @Test fun tierKeysAndStatusKeysExistInTheCatalog() {
        val titles = ReminderRuleDefaults.targets.flatMap { target -> ProfilePreset.Terminology.entries.map { ReminderKindList.titleKey(target, it) } }
        EnglishCatalog.missing(ReminderUIKeys.allKeys + titles) shouldBe emptyList()
        ReminderTierInfo.titleKey(DeliveryTier("future")) shouldBe "settings.reminders.standard.title"
        ReminderHealthPresentation.testAlarmKey(AlarmScheduleOutcome.LimitReached) shouldBe "health.test.alarm.limit"
    }
}
