package sk.simondev.tabula.logic.reminders

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.Fixture.date
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.failsWith
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.LocalizedArgument
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.logic.state.completeExam
import sk.simondev.tabula.logic.state.completeTask
import java.time.Duration
import sk.simondev.tabula.logic.reminders.ReminderFixture as F

class ReminderApplyTests {
    private val center = InMemoryNotificationCenterClient()
    private val alarms = InMemoryAlarmClient()
    private val engine = F.engine(center, alarms)

    private suspend fun pendingIDs() = center.pendingRequests().map { it.id }
    private fun snooze(suffix: String, source: String) =
        PendingNotificationInfo("snooze.rem.00000000000000$suffix", userInfo = mapOf(ReminderUserInfo.source to source))

    @Test fun applyingTheSamePlanTwiceIsANoOp() = runTest {
        val first = engine.run(F.input())
        expect(first.report.notificationsAdded > 0)
        first.report.alarmsScheduled shouldBe 1
        val addsAfterFirst = center.addCount
        val second = engine.run(F.input())
        expect(second.report.isNoOp)
        second.report.notificationsUnchanged shouldBe first.plan.notifications.size
        second.report.alarmsUnchanged shouldBe 1
        center.addCount shouldBe addsAfterFirst
        alarms.scheduleCount shouldBe 1
        second.plan shouldBe first.plan
    }

    /**
     * "Quiet During Lessons": a reminder delivered at the start of the lesson block does not come again during it, also after several re-plans
     * and a relaunch.
     */
    @Test fun aReminderDeliveredAtTheStartOfABlockComesOnce() = runTest {
        val wednesday = date("2026-10-14")
        val task = TaskItem(
            F.id(9), F.meta, "Hand in", TaskKind.homework, due = TaskDue.DateTime(wednesday, time("09:00")),
            reminderOverride = ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(20))),
        )
        val base = F.database(alarmsOn = false, tasks = listOf(task), exams = emptyList())
        val database = base.copy(
            settings = base.settings.copy(quietDuringLessons = true),
            lessons = listOf(Lesson(
                F.id(20), F.meta, base.timetables[0].id, base.subjects[0].id, LessonOccurrenceRule.every(Weekday.wednesday),
                LessonSlot.Time(time("08:00"), time("10:00")),
            )),
        )
        fun at(clock: String) = F.context.date(wednesday, time(clock))
        val store = InMemoryReminderStateStore()
        suspend fun run(clock: String, store: ReminderStateStore) = F.engine(store = store).run(F.input(database, now = at(clock))).plan.notifications
            .filter { it.source == ReminderSource.Task(task.id) }.map { it.fireDate }
        run("07:00", store) shouldBe listOf(at("08:00"))
        TabulaJSON.decode(AppliedReminderState, TabulaJSON.encode(store.load()!!)) shouldBe store.load()
        run("08:10", store) shouldBe emptyList()
        run("08:20", store) shouldBe emptyList()
        store.load()!!.let { TabulaJSON.decode(AppliedReminderState, TabulaJSON.encode(it)) shouldBe it }
        // Never planned before the block started: at its own time.
        run("08:10", InMemoryReminderStateStore()) shouldBe listOf(at("08:40"))
    }

    /** Two reminders of one item moved to the same block start: one is shown, neither comes again after a re-plan. */
    @Test fun remindersMergedAtTheBlockStartDoNotComeBack() = runTest {
        val wednesday = date("2026-10-14")
        for (override in listOf(
            ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(20), ReminderOffset.MinutesBefore(40))),
            ReminderOverride(offsets = listOf(ReminderOffset.MinutesBefore(60)), followUp = FollowUpOverride.Custom(FollowUp.AfterMinutes(30))),
        )) {
            val task = TaskItem(
                F.id(9), F.meta, "Hand in", TaskKind.homework, due = TaskDue.DateTime(wednesday, time("09:50")), reminderOverride = override,
            )
            val base = F.database(alarmsOn = false, tasks = listOf(task), exams = emptyList())
            val database = base.copy(
                settings = base.settings.copy(quietDuringLessons = true),
                lessons = listOf(Lesson(
                    F.id(20), F.meta, base.timetables[0].id, base.subjects[0].id, LessonOccurrenceRule.every(Weekday.wednesday),
                    LessonSlot.Time(time("08:00"), time("10:00")),
                )),
            )
            val store = InMemoryReminderStateStore()
            suspend fun run(clock: String) = F.engine(store = store).run(F.input(database, now = F.context.date(wednesday, time(clock)))).plan
                .notifications.filter { it.source == ReminderSource.Task(task.id) }.map { it.fireDate }
            run("07:00") shouldBe listOf(F.context.date(wednesday, time("08:00")))
            run("08:10") shouldBe emptyList()
            run("08:15") shouldBe emptyList()
        }
    }

    @Test fun pendingSetMatchesThePlanExactly() = runTest {
        val result = engine.run(F.input())
        pendingIDs() shouldBe result.plan.notifications.map { it.id.rawValue }.sorted()
        expect(pendingIDs().all(ReminderID::isPlannerID))
    }

    @Test fun nonPlannerIDsAreNeverTouched() = runTest {
        val foreign = listOf(
            PendingNotificationInfo("other.feature.1"), PendingNotificationInfo("tabula.test.notification"), snooze("aa", F.homeworkSource.rawValue),
            PendingNotificationInfo("rem.short"), // malformed planner-looking id
        )
        foreign.forEach(center::seedForeign)
        engine.run(F.input())
        engine.run(F.input(F.database(tasks = listOf(F.homework))))
        foreign.map { it.id } - pendingIDs().toSet() shouldBe emptyList()
    }

    @Test fun snoozesOfCompletedOrDeletedItemsAreRemoved() = runTest {
        val packSnooze = snooze("bb", "packTonight/2026-10-14")
        center.seedForeign(snooze("aa", F.homeworkSource.rawValue))
        center.seedForeign(packSnooze)
        val result = engine.run(F.input(F.database(tasks = listOf(F.homework.copy(completedAt = F.now), F.weekly))))
        expect("snooze.rem.00000000000000aa" !in pendingIDs())
        expect(packSnooze.id in pendingIDs())
        result.report.staleSnoozesRemoved shouldBe 1
    }

    @Test fun timeZoneChangeRemapsUnderTheSameIDs() = runTest {
        val home = engine.run(F.input())
        val before = center.requests.toMap()
        val away = engine.run(F.input(context = F.london))
        val after = center.requests.toMap()
        after.keys shouldBe before.keys // no new ids, no duplicates
        center.pendingRequests().size shouldBe home.plan.notifications.size
        away.report.notificationsAdded shouldBe away.report.notificationsRemoved
        // A wall-clock reminder (day before at 19:00) now fires at 19:00 London = one hour later in absolute time.
        val essay = home.plan.notifications.first { it.source == F.homeworkSource }.id.rawValue
        Duration.between(before[essay]!!.fireDate, after[essay]!!.fireDate) shouldBe Duration.ofHours(1)
        F.london.local(after[essay]!!.fireDate).time shouldBe time("19:00")
    }

    @Test fun lostStateReplacesPendingPlannerRequestsWithoutDuplicates() = runTest {
        val applied = engine.run(F.input())
        // New engine, empty store (lost state), same system state.
        val second = F.engine(center)
        val result = second.run(F.input())
        result.report.notificationsRemoved shouldBe applied.plan.notifications.size
        result.report.notificationsAdded shouldBe applied.plan.notifications.size
        pendingIDs() shouldBe applied.plan.notifications.map { it.id.rawValue }.sorted()
        // …and from then on it is stable again.
        expect(second.run(F.input()).report.isNoOp)
    }

    @Test fun deliveredAndFailedRequestsAreRetried() = runTest {
        val failing = F.plan().notifications[0].id.rawValue
        center.failingIDs = setOf(failing)
        val first = engine.run(F.input())
        first.report.notificationFailures.size shouldBe 1
        expect(first.plan.notifications.none { it.id.rawValue == failing })
        center.failingIDs = emptySet()
        engine.run(F.input()).report.notificationsAdded shouldBe 1
        expect(failing in center.requests)
    }

    @Test fun completingAnItemRemovesItsRemindersAndAlarm() = runTest {
        val alarmID = engine.run(F.input()).plan.alarms[0].alarmID
        val after = engine.run(F.input(F.database(exams = listOf(F.exam.copy(completedAt = F.now)))))
        after.plan.alarms shouldBe emptyList()
        expect(after.plan.notifications.none { it.source == ReminderSource.Exam(F.exam.id) })
        expect(alarmID !in alarms.alarms)
        alarms.cancelled shouldBe listOf(alarmID)
        engine.state.alarmLedger shouldBe emptySet()
    }
}

class ReminderAlarmTests {
    @Test fun probeAndTestAlarmsAreNeverCancelled() = runTest {
        val alarms = InMemoryAlarmClient()
        alarms.foreign += F.uuid(99)
        val engine = F.engine(alarms = alarms)
        engine.run(F.input())
        engine.run(F.input(F.database(alarmsOn = false)))
        alarms.foreign shouldBe setOf(F.uuid(99))
        expect(alarms.alarms.isEmpty())
    }

    @Test fun lostLedgerStillCancelsOwnDerivedAlarmIDsBeforeRescheduling() = runTest {
        val alarms = InMemoryAlarmClient()
        val center = InMemoryNotificationCenterClient()
        F.engine(center, alarms).run(F.input())
        val result = F.engine(center, alarms).run(F.input())
        result.report.alarmsCancelled shouldBe 1
        result.report.alarmsScheduled shouldBe 1
        alarms.alarms.size shouldBe 1
    }

    @Test fun maximumLimitReachedFallsBackToNotificationsAndIsLearned() = runTest {
        val alarms = InMemoryAlarmClient(limit = 1)
        alarms.foreign += F.uuid(98) // the limit is already used up
        val center = InMemoryNotificationCenterClient()
        val engine = F.engine(center, alarms)
        val result = engine.run(F.input())
        expect(result.report.alarmLimitReached)
        expect(result.plan.alarms.isEmpty())
        expect(result.notices.any { it.key == ReminderL10n.noticeAlarmLimit })
        val overflow = result.plan.alarmOverflow.single()
        expect(result.plan.notifications.first { it.id == overflow }.effectiveTier != DeliveryTier.alarm)
        expect(overflow.rawValue in center.requests)
        engine.state.learnedAlarmLimit?.count shouldBe 0
        expect(engine.state.alarmLedger.isEmpty())
        // The learned limit is used next time (no second refusal), then expires after 24 h.
        val again = engine.run(F.input())
        expect(!again.report.alarmLimitReached && again.report.isNoOp)
        val limit = LearnedAlarmLimit(2, F.now)
        limit.softLimit(10, F.now.plusSeconds(3600)) shouldBe 2
        limit.softLimit(10, F.now.plusSeconds(25 * 3600)) shouldBe 10
        limit.softLimit(1, F.now) shouldBe 1
    }

    @Test fun alarmsNeedAuthorizationAndEntitlementAndNeverPrompt() = runTest {
        for ((authorization, entitled) in listOf(
            AlarmAuthorization.notDetermined to true, AlarmAuthorization.denied to true, AlarmAuthorization.authorized to false,
        )) {
            val alarms = InMemoryAlarmClient(authorization)
            val result = F.engine(alarms = alarms).run(F.input(entitled = entitled))
            expect(result.plan.alarms.isEmpty())
            alarms.scheduleCount shouldBe 0
            alarms.authorization() shouldBe authorization // no implicit prompt
            expect(result.plan.notifications.any { TierChangeReason.alarmsUnavailable in it.tierChanges })
        }
    }

    @Test fun alarmSpecCarriesIDsAndSnooze() {
        val planned = F.plan().alarms[0]
        val spec = ReminderRequestBuilder(F.renderer).alarm(planned)
        spec.copy(subtitle = null) shouldBe AlarmSpec(
            planned.alarmID, planned.id.rawValue, planned.fireDate, "Exam: Maths test", null, "Snoozed: Exam: Maths test",
            ReminderSource.Exam(F.exam.id).rawValue, 540,
        )
        // The live client stores it.
        TabulaJSON.decode(AlarmSpec, TabulaJSON.encode(spec)) shouldBe spec
    }
}

class ReminderRequestTests {
    private val builder = ReminderRequestBuilder(F.renderer)
    private val snoozeID = "snooze.rem.0123456789abcdef"

    private fun delivered(source: ReminderSource?) = DeliveredNotification(
        "rem.0123456789abcdef", "Essay", null, "Tomorrow", NotificationInterruption.timeSensitive, "task/x", ReminderCategory.task.rawValue,
        mapOf(ReminderUserInfo.reminderID to "rem.0123456789abcdef", ReminderUserInfo.kind to ReminderUserInfo.kindPlanned) +
            listOfNotNull(source?.let { ReminderUserInfo.source to it.rawValue }),
    )

    @Test fun requestsCarryRenderedTextTierThreadCategoryAndSource() {
        val plan = F.plan()
        for (planned in plan.notifications) {
            val spec = builder.request(planned)
            spec.id shouldBe planned.id.rawValue
            spec.interruption.name shouldBe (if (planned.effectiveTier == DeliveryTier.timeSensitive) "timeSensitive" else "active")
            spec.threadID shouldBe planned.threadID
            spec.categoryID shouldBe planned.categoryID.rawValue
            spec.userInfo[ReminderUserInfo.source] shouldBe planned.source.rawValue
            spec.userInfo[ReminderUserInfo.kind] shouldBe ReminderUserInfo.kindPlanned
            spec.fireDate shouldBe planned.fireDate
            // The live client stores it.
            TabulaJSON.decode(NotificationRequestSpec, TabulaJSON.encode(spec)) shouldBe spec
        }
        builder.request(plan.notifications.first { it.source == F.homeworkSource }).title shouldBe "Essay"
        // The 30-minute exam reminder stays Time Sensitive (lead ≤ 60 min).
        expect(plan.notifications.any { it.effectiveTier == DeliveryTier.timeSensitive })
    }

    @Test fun categoriesMatchTheCoreActions() {
        val categories = builder.categories()
        categories.map { it.id } shouldBe ReminderCategory.entries.map { it.rawValue }
        val task = categories.first { it.id == ReminderCategory.task.rawValue }
        task.actions.map { it.id } shouldBe ReminderCategory.task.actions.map { it.rawValue }
        task.actions[0].title shouldBe "Mark done"
    }

    @Test fun snoozeIDsUseTheirOwnPrefixAndReplaceEachOther() = runTest {
        ReminderRequestID.snooze("rem.0123456789abcdef") shouldBe snoozeID
        ReminderRequestID.snooze(snoozeID) shouldBe snoozeID
        expect(!ReminderID.isPlannerID(snoozeID))
        val delivered = delivered(F.homeworkSource)
        val center = InMemoryNotificationCenterClient()
        val engine = F.engine(center)
        engine.snooze(delivered, ReminderAction.snoozeOneHour, F.context, F.renderer, F.now) shouldBe NotificationAddOutcome.Added
        val snoozed = center.requests[snoozeID]!!
        snoozed.fireDate shouldBe F.now.plusSeconds(3600)
        snoozed.categoryID shouldBe ReminderCategory.task.rawValue
        snoozed.interruption shouldBe NotificationInterruption.timeSensitive
        snoozed.userInfo[ReminderUserInfo.kind] shouldBe ReminderUserInfo.kindSnooze
        // Snoozing the snooze again ("tomorrow") replaces it: still one request, at 07:00 tomorrow local time.
        engine.snooze(DeliveredNotification(snoozed), ReminderAction.snoozeTomorrow, F.context, F.renderer, F.now)
        center.requests.keys shouldBe setOf(snoozeID)
        center.requests[snoozeID]!!.fireDate shouldBe F.context.date(F.today.adding(days = 1), time("07:00"))
        engine.snooze(delivered, ReminderAction.markDone, F.context, F.renderer, F.now) shouldBe null
        // The planner never removes it (not a planner id) while the task is open.
        engine.run(F.input())
        expect(snoozeID in center.requests)
    }

    @Test fun responsesMapToCommands() {
        val task = delivered(F.homeworkSource)
        val lesson = ReminderSource.Lesson(OccurrenceID("x"))
        val openTask = ReminderResponseCommand.Open(ItemLink.Task(F.homework.id))
        fun command(action: NotificationResponseAction, delivered: DeliveredNotification) = ReminderResponseInterpreter.command(action, delivered)
        fun custom(action: ReminderAction) = NotificationResponseAction.Custom(action.rawValue)
        command(custom(ReminderAction.markDone), task) shouldBe ReminderResponseCommand.MarkDone(F.homeworkSource)
        command(custom(ReminderAction.markDone), delivered(lesson)) shouldBe ReminderResponseCommand.None
        command(NotificationResponseAction.Open, task) shouldBe openTask
        command(NotificationResponseAction.Open, delivered(null)) shouldBe ReminderResponseCommand.Open(null)
        command(NotificationResponseAction.Custom("unknown"), task) shouldBe openTask
        command(NotificationResponseAction.Dismiss, task) shouldBe ReminderResponseCommand.None
        command(custom(ReminderAction.snoozeTomorrow), task) shouldBe ReminderResponseCommand.Snooze(task, ReminderAction.snoozeTomorrow)
        ReminderResponseInterpreter.mutation(lesson, F.now) shouldBe null
    }
}

class CompletionMutationTests {
    private val database = F.database()

    private fun clock(database: TabulaDatabase) = HybridLogicalClock(0xA11u).also { it.receive(database.latestTimestamp, F.now) }
    private fun complete(id: EntityID<TaskItem>, database: TabulaDatabase) =
        DatabaseMutation.completeTask(id, F.now).apply(database, clock(database), F.now).database
    private val successor = F.weekly.nextOccurrence(createdAt = HLCTimestamp.zero)!!

    @Test fun completingAOneOffTaskSetsCompletedAt() {
        val result = complete(F.homework.id, database)
        result.tasks.first { it.id == F.homework.id }.completedAt shouldBe F.now
        result.tasks.size shouldBe database.tasks.size
    }

    @Test fun completingARepeatingTaskInsertsItsSuccessorOnce() {
        val once = complete(F.weekly.id, database)
        val next = once.tasks.first { it.id == TaskItem.nextOccurrenceID(after = F.weekly.id) }
        next.due shouldBe TaskDue.Date(F.today.adding(days = 9))
        expect(!next.isCompleted && next.title == "Vocabulary" && next.meta.createdAt > HLCTimestamp.zero)
        // Completing again (second notification) changes nothing.
        complete(F.weekly.id, once) shouldBe once
    }

    @Test fun aTombstonedSuccessorIsNotResurrected() {
        val tombstone = successor.copy(meta = successor.meta.copy(isDeleted = true))
        val result = complete(F.weekly.id, database.copy(tasks = database.tasks + tombstone))
        expect(result.tasks.single { it.id == tombstone.id }.isDeleted)
    }

    @Test fun aLiveSuccessorIsNotDuplicated() {
        complete(F.weekly.id, database.copy(tasks = database.tasks + successor)).tasks.size shouldBe database.tasks.size + 1
    }

    @Test fun unknownOrDeletedItemsFail() {
        val deleted = database.copy(tasks = database.tasks.map { it.copy(meta = it.meta.copy(isDeleted = true)) })
        failsWith(MutationError.NotFound(EntityType.task, F.homework.id.uuid)) { complete(F.homework.id, deleted) }
        failsWith(MutationError.NotFound(EntityType.exam, F.uuid(77))) {
            DatabaseMutation.completeExam(F.id(77), F.now).apply(database, clock(database), F.now)
        }
    }

    @Test fun completingAnExam() {
        val mutation = ReminderResponseInterpreter.mutation(ReminderSource.Exam(F.exam.id), F.now)!!
        mutation.apply(database, clock(database), F.now).database.exams[0].completedAt shouldBe F.now
    }
}

class ReminderSupportTests {
    @Test fun inputCoversTodayHorizonAndTheNextSchoolDayForPackTonight() {
        val database = F.database()
        val input = ReminderInputBuilder.input(database, F.context, F.now, ReminderPlanningOptions(horizonDays = 1, canScheduleAlarms = false))
        expect(input.horizonDays == 1 && !input.canScheduleAlarms)
        val dates = input.lessons.map { it.date }.toSet()
        expect(F.today in dates) // earlier today's lessons stay (linking)
        expect(input.lessons.all { it.status != ResolvedLesson.Status.cancelled })
        input.lessons.distinctBy { it.id }.size shouldBe input.lessons.size
        expect(F.today.adding(days = 1) in dates || F.today.adding(days = 2) in dates)
        input.packTonight shouldBe PackTonightDay.days(from = input.lessons)
        input.rules shouldBe database.reminderRules
        input.tasks shouldBe database.tasks
    }

    @Test fun backgroundRefreshRequestFollowsNextReplanDate() {
        val hour = 3600L
        for ((replanAfter, expected) in listOf(null to hour, 5 * hour to 4 * hour, 600L to 900L, -600L to 900L, 120 * hour to 12 * hour)) {
            BackgroundRefreshPolicy.earliestBeginDate(replanAfter?.let(F.now::plusSeconds), F.now) shouldBe F.now.plusSeconds(expected)
        }
        val replan = F.plan().nextReplanDate
        val date = BackgroundRefreshPolicy.earliestBeginDate(replan, F.now)
        expect(date >= F.now.plusSeconds(900) && date <= replan)
    }

    @Test fun stateRoundTripsThroughUserDefaults() {
        val state = AppliedReminderState(
            F.plan(), setOf(F.uuid(2), F.uuid(1)), learnedAlarmLimit = LearnedAlarmLimit(3, F.now),
            renderSignature = ReminderRenderSignature("en", "en_GB", "auto", "UTC", "snooze"),
            lastReport = ReminderApplyReport(notificationsAdded = 4), lastRunAt = F.now, activeAlarms = F.plan().alarms,
        )
        val stored = TabulaJSON.encodeToString(state)
        AppliedReminderState.decode(stored) shouldBe state
        // Unreadable or missing → "nothing applied".
        for (bad in listOf(null, "", "x", "{\"version\":99}", stored.replace("\"version\":2", "\"version\":1"))) {
            expect(AppliedReminderState.decode(bad) == null, bad.toString().take(40))
        }
    }
}

class ReminderHealthCheckTests {
    private val everything = ReminderHealthCheck.Usage(any = true, timeSensitive = true, loudAlarms = true)

    private fun evaluate(
        authorization: NotificationAuthorization = NotificationAuthorization.authorized,
        timeSensitive: NotificationSettingState = NotificationSettingState.enabled, alarms: AlarmAuthorization = AlarmAuthorization.authorized,
        lowPower: Boolean = false, refresh: BackgroundRefreshState = BackgroundRefreshState.available, plan: ReminderPlan? = null,
        usage: ReminderHealthCheck.Usage = everything, exact: Boolean = true,
    ) = ReminderHealthCheck.evaluate(ReminderHealthInput(
        NotificationSettingsSnapshot(authorization, timeSensitive), alarms, DeviceReminderState(lowPower, refresh, exact), pendingCount = 12, lastPlan = plan,
        usage = usage,
    ))

    private fun List<ReminderHealthItem>.item(kind: ReminderHealthItem.Kind) = firstOrNull { it.kind == kind }

    @Test fun allGoodIsOkWithInfoRows() {
        val items = evaluate()
        items.map { it.kind } shouldBe
            ReminderHealthItem.Kind.entries - setOf(ReminderHealthItem.Kind.saturation, ReminderHealthItem.Kind.alarmOverflow)
        ReminderHealthCheck.overall(items) shouldBe ReminderHealthStatus.info
        items.item(ReminderHealthItem.Kind.pending)!!.detail shouldBe
            LocalizedText("health.pending.detail", listOf(LocalizedArgument.Integer(12), LocalizedArgument.Integer(64)))
    }

    @Test fun permissionProblemsOfferTheRightAction() {
        val denied = evaluate(NotificationAuthorization.denied, alarms = AlarmAuthorization.denied)
        denied.item(ReminderHealthItem.Kind.notifications)!!.status shouldBe ReminderHealthStatus.problem
        denied.item(ReminderHealthItem.Kind.notifications)!!.action shouldBe ReminderHealthAction.openNotificationSettings
        denied.item(ReminderHealthItem.Kind.alarms)!!.action shouldBe ReminderHealthAction.openAppSettings
        ReminderHealthCheck.overall(denied) shouldBe ReminderHealthStatus.problem
        val fresh = evaluate(NotificationAuthorization.notDetermined, alarms = AlarmAuthorization.notDetermined)
        fresh.item(ReminderHealthItem.Kind.notifications)!!.action shouldBe ReminderHealthAction.requestNotifications
        fresh.item(ReminderHealthItem.Kind.notifications)!!.status shouldBe ReminderHealthStatus.warning
        fresh.item(ReminderHealthItem.Kind.alarms)!!.action shouldBe ReminderHealthAction.requestAlarms
    }

    /** Android 12 with exact alarms switched off: also said to somebody without loud alarms. */
    @Test fun lateRemindersAreAWarningOnlyWithoutExactAlarms() {
        val late = evaluate(usage = ReminderHealthCheck.Usage(any = true), exact = false).item(ReminderHealthItem.Kind.notifications)!!
        late shouldBe ReminderHealthItem(
            ReminderHealthItem.Kind.notifications, ReminderHealthStatus.warning, LocalizedText("health.notifications.late"),
            ReminderHealthAction.openAppSettings,
        )
        evaluate().item(ReminderHealthItem.Kind.notifications)!!.detail.key shouldBe "health.notifications.authorized"
        evaluate(NotificationAuthorization.denied, exact = false).item(ReminderHealthItem.Kind.notifications)!!.detail.key shouldBe
            "health.notifications.denied"
    }

    @Test fun tierRowsOnlyWhenUsed() {
        val kinds = evaluate(usage = ReminderHealthCheck.Usage(any = true)).map { it.kind }
        expect(kinds.none { it == ReminderHealthItem.Kind.timeSensitive || it == ReminderHealthItem.Kind.alarms || it == ReminderHealthItem.Kind.hiddenApp })
        val off = evaluate(timeSensitive = NotificationSettingState.notSupported).item(ReminderHealthItem.Kind.timeSensitive)!!
        off.status shouldBe ReminderHealthStatus.warning
        off.detail.key shouldBe "health.timeSensitive.notSupported"
    }

    @Test fun deviceStateRows() {
        val items = evaluate(lowPower = true, refresh = BackgroundRefreshState.denied)
        items.item(ReminderHealthItem.Kind.lowPower)!!.status shouldBe ReminderHealthStatus.warning
        items.item(ReminderHealthItem.Kind.backgroundRefresh)!!.status shouldBe ReminderHealthStatus.warning
        items.item(ReminderHealthItem.Kind.backgroundRefresh)!!.action shouldBe ReminderHealthAction.openAppSettings
        val restricted = evaluate(refresh = BackgroundRefreshState.restricted).item(ReminderHealthItem.Kind.backgroundRefresh)!!
        restricted.status shouldBe ReminderHealthStatus.info
        restricted.action shouldBe null
    }

    @Test fun planNoticesBecomeRows() = runTest {
        val engine = F.engine(alarms = InMemoryAlarmClient(limit = 0))
        val overflow = evaluate(plan = engine.run(F.input()).plan).item(ReminderHealthItem.Kind.alarmOverflow)!!
        overflow.detail.key shouldBe ReminderL10n.noticeAlarmLimit
        overflow.status shouldBe ReminderHealthStatus.warning
        val saturated = engine.run(F.input().copy(budget = NotificationBudget(maxPending = 2, reserved = 0))).plan
        evaluate(plan = saturated).item(ReminderHealthItem.Kind.saturation)!!.detail.key shouldBe ReminderL10n.noticeSaturated
    }

    @Test fun usageIsDerivedFromRulesAndOverrides() {
        ReminderHealthCheck.usage(F.database()) shouldBe everything
        expect(!ReminderHealthCheck.usage(F.database(alarmsOn = false)).loudAlarms)
        ReminderHealthCheck.usage(null) shouldBe ReminderHealthCheck.Usage()
    }

    @Test fun everyKeyIsInTheCatalog() {
        EnglishCatalog.missing(ReminderHealthCheck.allKeys + ReminderRequestBuilder.Keys.all) shouldBe emptyList()
    }
}
