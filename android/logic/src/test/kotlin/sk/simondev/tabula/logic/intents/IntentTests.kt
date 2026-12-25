package sk.simondev.tabula.logic.intents

import sk.simondev.tabula.logic.reminders.ReminderFixture
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.ReminderSource
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.components.TodayState
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.IcuTextFormats
import sk.simondev.tabula.logic.reminders.ReminderResponseInterpreter
import sk.simondev.tabula.logic.widgets.NowNextDisplay
import sk.simondev.tabula.logic.widgets.W

private val now = ReminderFixture.now
private val homework = IntentAction.CompleteTask(ReminderFixture.homework.id)
private val weekly = IntentAction.CompleteTask(ReminderFixture.weekly.id)
private val exam = IntentAction.CompleteExam(ReminderFixture.exam.id)

class IntentActionTests {
    private fun mutation(action: IntentAction, database: TabulaDatabase) =
        (IntentActionPlanner.decide(action, database, now) as IntentActionDecision.Apply).mutation
    private fun skipped(action: IntentAction, database: TabulaDatabase?) =
        (IntentActionPlanner.decide(action, database, now) as IntentActionDecision.Skip).outcome

    @Test fun parametersParseOnlyUUIDs() {
        IntentAction.ofTask(ReminderFixture.homework.id.uuidString) shouldBe homework
        IntentAction.ofExam(ReminderFixture.exam.id.uuidString) shouldBe exam
        for (bad in listOf(null, "", "not-a-uuid")) expect(IntentAction.ofTask(bad) == null && IntentAction.ofExam(bad) == null)
    }

    /** The widget checkbox / alarm "Done" applies exactly what the notification "Mark done" action applies. */
    @Test fun markDoneIsTheNotificationActionsMutation() {
        for (action in listOf(homework, weekly, exam)) {
            val viaIntent = Store(ReminderFixture.database()).apply(mutation(action, ReminderFixture.database()))
            viaIntent shouldBe Store(ReminderFixture.database()).apply(ReminderResponseInterpreter.mutation(action.source, now)!!)
        }
    }

    @Test fun aRepeatingTaskGetsItsSuccessorExactlyOnce() {
        val database = ReminderFixture.database()
        val once = Store(database).apply(mutation(weekly, database))
        val successor = once.tasks.single { it.id == TaskItem.nextOccurrenceID(ReminderFixture.weekly.id) }
        expect(successor.due == TaskDue.Date(ReminderFixture.today.adding(days = 9)) && !successor.isCompleted)
        once.tasks.first { it.id == ReminderFixture.weekly.id }.completedAt shouldBe now
        once.tasks.size shouldBe database.tasks.size + 1
        skipped(weekly, once) shouldBe IntentActionOutcome.alreadyDone // a second tap: nothing to apply
    }

    @Test fun completedDeletedUnknownAndMissingStoreAreNoOps() {
        val database = ReminderFixture.database(
            tasks = listOf(ReminderFixture.homework.copy(completedAt = now), ReminderFixture.weekly.copy(meta = ReminderFixture.meta.copy(isDeleted = true))),
            exams = listOf(ReminderFixture.exam.copy(completedAt = now)),
        )
        skipped(homework, database) shouldBe IntentActionOutcome.alreadyDone
        skipped(exam, database) shouldBe IntentActionOutcome.alreadyDone
        for (action in listOf(weekly, IntentAction.CompleteTask(newID()), IntentAction.CompleteExam(newID()))) {
            skipped(action, database) shouldBe IntentActionOutcome.notFound
        }
        skipped(homework, null) shouldBe IntentActionOutcome.unavailable
    }

    @Test fun anExamIsCompleted() {
        val database = ReminderFixture.database()
        val result = Store(database).apply(mutation(exam, database))
        expect(result.exams.single().completedAt == now && result.tasks == database.tasks)
    }

    @Test fun alarmButtonIsDoneForTasksAndExamsOnly() {
        fun make(source: ReminderSource?, snooze: Boolean) = AlarmSecondaryAction.make(source?.rawValue ?: "garbage", snooze)
        for (snooze in listOf(true, false)) {
            make(homework.source, snooze) shouldBe AlarmSecondaryAction.MarkDone(homework)
            make(exam.source, snooze) shouldBe AlarmSecondaryAction.MarkDone(exam)
            for (source in listOf(ReminderSource.Lesson(OccurrenceID.lesson(newID(), ReminderFixture.today)), ReminderSource.PackTonight(ReminderFixture.today), null)) {
                make(source, snooze) shouldBe if (snooze) AlarmSecondaryAction.Snooze else AlarmSecondaryAction.None
            }
        }
        AlarmSecondaryAction.make("", snoozeAvailable = true) shouldBe AlarmSecondaryAction.Snooze // the test alarm
    }
}

class WhatsNextAnswerTests {
    private val keys = CatalogLookup { key, _ -> key }

    /** The answer follows the Today header at several moments of the secondary scenario's Tuesday. */
    @Test fun followsTheTodayHeader() {
        val database = W.secondary
        val resolver = resolver(database)
        for (clock in listOf("06:00", "08:10", "10:20", "12:00", "15:30", "21:00")) {
            val at = instant(ReminderFixture.today, clock)
            val display = WhatsNextAnswer.display(W.build(database, at), at, sampleContext.timeZone, keys, IcuTextFormats)
            val header = TodayState.make(at, resolver, database).header
            val shown = when (val kind = display.kind) {
                is NowNextDisplay.Kind.Current -> kind.lesson.id.also { expect(header is TodayState.Header.Current, clock) }
                is NowNextDisplay.Kind.Upcoming -> kind.lesson.id.also { expect(header is TodayState.Header.Upcoming, clock) }
                else -> display.next?.id
            }
            shown shouldBe ((header as? TodayState.Header.Current)?.lesson ?: header.next)?.id?.rawValue
            expect(display.accessibilityLabel.isNotEmpty())
        }
    }

    @Test fun withoutATimetableItSaysOpenTabula() {
        val display = WhatsNextAnswer.display(W.build(null), now, sampleContext.timeZone, keys, IcuTextFormats)
        expect(display.kind is NowNextDisplay.Kind.NotAvailable && "widget.open.title" in display.accessibilityLabel)
    }
}
