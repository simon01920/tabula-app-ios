package sk.simondev.tabula.logic.reminders

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.ReminderID
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.EnglishCatalog
import java.time.Duration
import sk.simondev.tabula.logic.reminders.ReminderFixture as F

/** In-progress loud alarms survive re-plans, due notifications are not swallowed, text is replaced when its language changes. */
class ReminderQAFixTests {
    private val center = InMemoryNotificationCenterClient()
    private val alarms = InMemoryAlarmClient()
    private val engine = F.engine(center, alarms)
    private val alarm = F.plan().alarms[0]

    @Test fun snoozedAlarmSurvivesReplansUntilTheDaemonDropsIt() = runTest {
        engine.run(F.input())
        alarms.setState(alarm.alarmID, ScheduledAlarmInfo.State.countdown) // rang, user tapped Snooze
        val afterSnooze = engine.run(F.input(now = alarm.fireDate.plusSeconds(120)))
        expect(alarm.alarmID in alarms.alarms && alarms.cancelled.isEmpty())
        afterSnooze.report.alarmsInProgressKept shouldBe 1
        engine.state.activeAlarms.map { it.alarmID } shouldBe listOf(alarm.alarmID)
        expect(alarm.alarmID in engine.state.alarmLedger)
        // Still snoozed a few minutes later: still kept (remembered through `activeAlarms`).
        engine.run(F.input(now = alarm.fireDate.plusSeconds(400)))
        expect(alarm.alarmID in alarms.alarms && alarms.cancelled.isEmpty())
        // Stopped: pruned from ledger and active list, nothing cancelled.
        alarms.fire(alarm.alarmID)
        engine.run(F.input(now = alarm.fireDate.plusSeconds(700)))
        expect(engine.state.activeAlarms.isEmpty() && alarm.alarmID !in engine.state.alarmLedger && alarms.cancelled.isEmpty())
    }

    @Test fun replanAtTheFireInstantKeepsTheAlarmAndTheDueNotification() = runTest {
        // A notification at its fire instant, still pending (being delivered): not removed, and still protected later.
        val due = engine.run(F.input()).plan.notifications[0]
        expect(due.fireDate < alarm.fireDate)
        engine.run(F.input(now = due.fireDate))
        expect(due.id.rawValue in center.requests)
        // Exactly at the alarm's fire instant it is still listed as scheduled (not ringing yet): kept.
        engine.run(F.input(now = alarm.fireDate))
        expect(alarm.alarmID in alarms.alarms && alarms.cancelled.isEmpty())
        expect(due.id.rawValue in center.requests)
    }

    @Test fun inProgressAlarmOfACompletedExamIsCancelled() = runTest {
        engine.run(F.input())
        alarms.setState(alarm.alarmID, ScheduledAlarmInfo.State.alerting)
        val done = F.exam.copy(completedAt = alarm.fireDate)
        engine.run(F.input(F.database(exams = listOf(done)), now = alarm.fireDate.plusSeconds(30)))
        alarms.cancelled shouldBe listOf(alarm.alarmID)
        expect(engine.state.activeAlarms.isEmpty() && engine.state.alarmLedger.isEmpty())
    }

    @Test fun dueNotificationOfACompletedTaskIsRemoved() = runTest {
        val essay = engine.run(F.input()).plan.notifications.first { it.source == F.homeworkSource }
        val done = F.homework.copy(completedAt = essay.fireDate)
        engine.run(F.input(F.database(tasks = listOf(done, F.weekly)), now = essay.fireDate))
        expect(essay.id.rawValue !in center.requests)
    }

    @Test fun replanDateNeverCoincidesWithAFireInstant() {
        val plan = F.plan()
        val fires = plan.alarms.map { it.fireDate } + plan.notifications.map { it.fireDate }
        for (fire in fires) {
            val date = BackgroundRefreshPolicy.replanDate(plan.copy(nextReplanDate = fire))
            expect(date >= fire.plusSeconds(60))
            expect(fires.all { Duration.between(it, date).abs() >= Duration.ofMinutes(1) })
        }
        val quiet = F.now.plusSeconds(7) // nowhere near a fire instant: unchanged
        BackgroundRefreshPolicy.replanDate(plan.copy(nextReplanDate = quiet)) shouldBe quiet
    }

    @Test fun renderSignatureChangeReplacesEveryPlannerNotificationOnce() = runTest {
        val signature = ReminderRenderSignature("en", "en_GB", "auto", "Europe/Bratislava")
        fun input(signature: ReminderRenderSignature) = F.input().copy(renderSignature = signature)
        val count = engine.run(input(signature)).plan.notifications.size
        expect(engine.run(input(signature)).report.isNoOp)
        val slovak = signature.copy(language = "sk")
        val changed = engine.run(input(slovak)).report
        expect(changed.renderSignatureChanged)
        changed.notificationsRemoved shouldBe count
        changed.notificationsAdded shouldBe count
        center.pendingRequests().size shouldBe count
        expect(engine.run(input(slovak)).report.isNoOp)
        expect(engine.run(input(slovak.copy(hourCycle = "h12"))).report.renderSignatureChanged)
    }

    @Test fun reserveFollowsPendingSnoozesWithoutChurn() = runTest {
        for (index in 0..<6) center.seedForeign(PendingNotificationInfo(
            "snooze.rem.00000000000000a$index", userInfo = mapOf(ReminderUserInfo.source to F.homeworkSource.rawValue),
        ))
        val many = List(70) { index ->
            val at = time("08:${(index % 60).toString().padStart(2, '0')}")
            TaskItem(F.id(1000 + index), F.meta, "Task $index", TaskKind.homework, due = TaskDue.DateTime(F.today.adding(days = 2 + index % 12), at))
        }
        val database = F.database(tasks = listOf(F.homework) + many)
        val first = engine.run(F.input(database))
        first.plan.notifications.size shouldBe 64 - 6
        expect(first.plan.isSaturated)
        center.pendingRequests().size shouldBe 64
        expect(engine.run(F.input(database)).report.isNoOp)
        center.pendingRequests().size shouldBe 64
    }

    @Test fun markDoneClearsTheItemsDeliveredNotifications() = runTest {
        val (essay, others) = engine.run(F.input()).plan.notifications.partition { it.source == F.homeworkSource }
        for (planned in essay + others[0]) center.deliver(planned.id.rawValue)
        engine.removeDelivered(F.homeworkSource)
        center.deliveredNotifications().map { it.id } shouldBe listOf(others[0].id.rawValue)
    }
}

/** Counts saves and records the ledger of each saved state. */
private class CountingStateStore : ReminderStateStore {
    val saved = ArrayList<AppliedReminderState>()
    override fun load() = saved.lastOrNull()
    override fun save(state: AppliedReminderState) { saved += state }
}

/** [ReminderEngine.run] never interleaves two runs. */
class ReminderEngineReentrancyTests {
    private val gate = CompletableDeferred<Unit>()
    private val store = CountingStateStore()
    private var starts = 0
    private var maxInFlight = 0
    /** Its `authorization()`, the first call of every run, waits at the gate. */
    private val alarms = object : AlarmClient by InMemoryAlarmClient() {
        override suspend fun authorization(): AlarmAuthorization {
            starts += 1
            maxInFlight = maxOf(maxInFlight, starts - store.saved.size)
            gate.await()
            return AlarmAuthorization.authorized
        }
    }
    private fun input(seconds: Long) = F.input(F.database(alarmsOn = false), now = F.now.plusSeconds(seconds))

    @Test fun callsDuringARunAreCoalescedIntoOneMoreRunWithTheNewestInput() = runTest {
        val engine = ReminderEngine(InMemoryNotificationCenterClient(), alarms, store, StandardTestDispatcher(testScheduler))
        val calls = listOf(0L, 60L, 120L).map { seconds -> async { engine.run(input(seconds)) }.also { runCurrent() } }
        // Neither waiting call started a run of its own.
        expect(engine.isRunning && starts == 1)
        gate.complete(Unit)
        val results = calls.map { it.await() }
        // The first run plus ONE coalesced run with the newest input; never two at once.
        starts shouldBe 2
        store.saved.size shouldBe 2
        maxInFlight shouldBe 1
        engine.state.lastRunAt shouldBe F.now.plusSeconds(120)
        store.saved.last() shouldBe engine.state
        // Every caller gets the result of the last run.
        results shouldBe List(3) { results[0] }
        expect(!engine.isRunning)
        // Afterwards a call runs at once again.
        engine.run(input(180))
        starts shouldBe 3
        maxInFlight shouldBe 1
    }

    /** Not in the Swift tests: a cancelled caller must not leave the engine "running" or a plan half applied. */
    @Test fun aCancelledCallerStillFinishesItsRun() = runTest {
        val engine = ReminderEngine(InMemoryNotificationCenterClient(), alarms, store, StandardTestDispatcher(testScheduler))
        val caller = launch { engine.run(input(0)) }
        runCurrent()
        launch { caller.cancelAndJoin() }
        runCurrent()
        gate.complete(Unit)
        caller.join()
        expect(!engine.isRunning && store.saved.size == 1)
        engine.run(input(60)).report.isNoOp shouldBe true
    }
}

class ReminderEngineFanOutTests {
    private val store = CountingStateStore()

    @Test fun offMainPlanEqualsThePlanner() = runTest {
        F.engine().run(F.input()).plan shouldBe F.plan()
    }

    @Test fun aRunWithANewAlarmSavesTheLedgerAheadThenOnce() = runTest {
        val alarms = InMemoryAlarmClient()
        val engine = F.engine(alarms = alarms, store = store)
        val signature = ReminderRenderSignature("en", "en_US", "auto", "Europe/Bratislava", "snooze")
        val input = F.input().copy(renderSignature = signature)
        val result = engine.run(input)
        expect(result.plan.alarms.isNotEmpty())
        // Write-ahead (ledger with the new alarm, before scheduling) + the one final save.
        store.saved.size shouldBe 2
        expect(store.saved[0].alarmLedger.containsAll(result.plan.alarms.map { it.alarmID }))
        // The final save holds everything the run changed.
        val saved = store.saved.last()
        saved shouldBe engine.state
        saved.renderSignature shouldBe signature
        saved.lastRunAt shouldBe F.now
        saved.plan shouldBe result.plan
        // Same input again: nothing new to schedule, so exactly one save.
        engine.run(input)
        store.saved.size shouldBe 3
        expect(alarms.cancelled.isEmpty())
    }

    @Test fun aRunWithoutAlarmsSavesOnce() = runTest {
        val engine = F.engine(store = store)
        val result = engine.run(F.input(F.database(alarmsOn = false)))
        expect(result.plan.alarms.isEmpty() && result.plan.notifications.isNotEmpty())
        store.saved shouldBe listOf(engine.state)
    }
}

class MarkDoneFailedNoticeTests {
    @Test fun noticeNamesTheItemAndOpensIt() {
        val source = ReminderSource.Task(F.id(7)).rawValue
        val delivered = DeliveredNotification(
            "rem.0123456789abcdef", "Essay", null, "Tomorrow", NotificationInterruption.active, "task", "tabula.task",
            mapOf(ReminderUserInfo.source to source, ReminderUserInfo.kind to ReminderUserInfo.kindPlanned),
        )
        val spec = ReminderRequestBuilder(EnglishCatalog.renderer()).markDoneFailedNotice(delivered, F.now)
        spec shouldBe NotificationRequestSpec(
            "tabula.notice.markDoneFailed.$source", "Couldn't Mark as Done", "Essay", "Open Tabula to try again.", NotificationInterruption.active,
            "task", categoryID = "", mapOf(ReminderUserInfo.source to source, ReminderUserInfo.kind to ReminderUserInfo.kindNotice),
            F.now.plusSeconds(1),
        )
        expect(!ReminderID.isPlannerID(spec.id) && !ReminderRequestID.isSnooze(spec.id)) // never touched by the diff
        // A tap opens the item, like the original notification.
        ReminderResponseInterpreter.command(NotificationResponseAction.Open, DeliveredNotification(spec)) shouldBe
            ReminderResponseCommand.Open(ItemLink.Task(F.id(7)))
    }
}

class QuietHoursDraftTests {
    private val stored = QuietHours(time("22:00"), time("07:00"))

    @Test fun editsAreShownAndWrittenOnce() {
        val fresh = QuietHoursDraft()
        expect(fresh.shown(stored) == stored && !fresh.isPending)
        val second = stored.copy(start = time("21:30"))
        val draft = fresh.editing(stored.copy(start = time("21:00"))).editing(second)
        expect(draft.isPending)
        draft.shown(stored) shouldBe second
        draft.commit(stored) shouldBe QuietHoursDraft.Commit.Write(second)
        draft.commit(second) shouldBe QuietHoursDraft.Commit.None // idempotent: a second commit writes nothing
        fresh.commit(stored) shouldBe QuietHoursDraft.Commit.None
        fresh.editing(null).commit(stored) shouldBe QuietHoursDraft.Commit.Write(null)
    }

    @Test fun anEditBackToTheStoredValueWritesNothing() {
        QuietHoursDraft().editing(stored.copy(start = time("20:00"))).editing(stored).commit(stored) shouldBe QuietHoursDraft.Commit.None
    }
}

/** The in-context offer of the notification pre-explainer. */
class ReminderPermissionOfferTests {
    private val notDetermined = NotificationAuthorization.notDetermined
    private val userSave = ReminderPermissionOffer.Trigger.userSave

    @Test fun offersOnlyAfterAUserSaveWhileNotDeterminedWithAPlannedReminder() {
        for (trigger in ReminderPermissionOffer.Trigger.entries) for (authorization in NotificationAuthorization.entries) {
            val expected = trigger == userSave && authorization == notDetermined
            expect(ReminderPermissionOffer.shouldOffer(authorization, trigger, false, 5) == expected, "$trigger $authorization")
        }
        // "Not Now" before: never again from this trigger.
        expect(!ReminderPermissionOffer.shouldOffer(notDetermined, userSave, alreadyDeclined = true, plannedRequestCount = 5))
        // Nothing would be scheduled (no rule, no due date, everything in the past): no offer.
        expect(!ReminderPermissionOffer.shouldOffer(notDetermined, userSave, alreadyDeclined = false, plannedRequestCount = 0))
    }

    @Test fun closingWithoutAnAnswerCountsAsNotNow() {
        NotificationAuthorization.entries.filter(ReminderPermissionOffer::closingRecordsDecline) shouldBe listOf(notDetermined)
    }

    @Test fun anyExplainerClosedWithoutAnAnswerSuppressesTheRootOffer() {
        // Fresh install → new task → "Use default" off → the override section's explainer → Not Now → Save: the save's re-plan must not
        // offer the same explainer again.
        for (authorization in NotificationAuthorization.entries) {
            val store = InMemoryReminderPermissionOfferStore()
            ReminderPermissionOffer.recordClose(authorization, store) shouldBe (authorization == notDetermined)
            store.isDeclined shouldBe (authorization == notDetermined)
        }
    }

    @Test fun plannedRequestCountIgnoresFailedAdds() = runTest {
        // What the planner wants (alarms not authorised either, so loud alarms become notifications).
        fun alarms() = InMemoryAlarmClient(AlarmAuthorization.notDetermined)
        val planned = F.engine(alarms = alarms()).run(F.input())
        expect(planned.plannedRequestCount > 0)
        planned.plannedRequestCount shouldBe planned.plan.notifications.size + planned.plan.alarms.size
        // Not determined and every add failing: the applied plan is short, the planned count is not.
        val center = InMemoryNotificationCenterClient(notDetermined)
        center.failingIDs = planned.plan.notifications.map { it.id.rawValue }.toSet()
        val engine = F.engine(center, alarms())
        val result = engine.run(F.input())
        expect(result.plan.notifications.isEmpty())
        result.plannedRequestCount shouldBe planned.plannedRequestCount
        // No open task or exam: nothing planned, nothing offered.
        engine.run(F.input(F.database(tasks = emptyList(), exams = emptyList()))).plannedRequestCount shouldBe 0
    }

    @Test fun healthTextNoLongerPromisesAPromptForRules() {
        expect("set up a reminder" !in EnglishCatalog.values.getValue("health.notifications.notDetermined"))
    }
}
