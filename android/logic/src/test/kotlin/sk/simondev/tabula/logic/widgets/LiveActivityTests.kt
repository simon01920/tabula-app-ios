package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.logic.reminders.ReminderFixture
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.characterCount
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.reminders.BackgroundRefreshPolicy
import sk.simondev.tabula.logic.reminders.ItemLink
import sk.simondev.tabula.logic.samples.*
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.math.abs

private val context = sampleContext
private val tue = W.today
private val wed = tue.adding(days = 1)
private val thu = tue.adding(days = 2)
private fun at(day: LocalDate, clock: String) = instant(day, clock)
private val style = LiveActivityStyle("en-GB", "en", HourCycle.h24, context.timeZone.id)
private val renderer = renderer()
private val planner = LiveActivityPlanner(renderer)
private val presenter = LiveActivityPresenter(renderer, context)
private fun t(day: LocalDate, clock: String) = renderer.formatter.time(at(day, clock))

private val math = LiveActivitySubject("Mathematics", "MAT", ColorValue(30, 90, 200))
private val bio = LiveActivitySubject("Biology", color = ColorValue(240, 220, 60), symbol = SubjectSymbol.Emoji("🧬"))

/** 8:00–8:45 Mathematics (214), 8:55–9:40 Biology, 9:50–10:35 Mathematics. */
private fun lessonDay(day: LocalDate, first: String = "08:00") = LiveActivityLessonDay(day, listOf(
    LiveActivityLesson(math, "214", at(day, first), at(day, "08:45")), LiveActivityLesson(bio, null, at(day, "08:55"), at(day, "09:40")),
    LiveActivityLesson(math, "214", at(day, "09:50"), at(day, "10:35")),
))

private val examID = UUID.fromString("e8a30000-0000-4000-8000-000000000001")
private val secondExamID = UUID.fromString("e8a30000-0000-4000-8000-000000000002")
private fun exam(day: LocalDate, start: String, end: String? = "11:30", id: UUID = examID) =
    LiveActivityExam(id, day, "Chemistry test", math, "Lab", at(day, start), end?.let { at(day, it) })
private fun sources(vararg exams: LiveActivityExam, days: List<LiveActivityLessonDay> = listOf(lessonDay(tue), lessonDay(wed))) =
    LiveActivitySources(style, context, days, exams.toList())

private val defaults = LiveActivityPreferences()
private val auto = LiveActivityPreferences(autoStart = true)
private fun ledger(day: LocalDate) = LiveActivityLedger(lessonDays = listOf(day))
private fun examLedger(day: LocalDate, id: UUID = examID) = LiveActivityLedger(exams = listOf(LiveActivityLedger.ExamKey(id, day)))
private fun plan(
    sources: LiveActivitySources, now: Instant, canStart: Boolean = true, systemEnabled: Boolean = true, entitled: Boolean = true,
    preferences: LiveActivityPreferences = defaults, ledger: LiveActivityLedger = LiveActivityLedger(), lessons: List<LessonActivityExisting> = emptyList(),
    exams: List<ExamActivityExisting> = emptyList(),
) = planner.plan(LiveActivityPlanInput(sources, now, canStart, systemEnabled, entitled, preferences, ledger, lessons, exams))

private fun running(day: LocalDate, now: Instant, id: String = "L1", status: LiveActivityStatus = LiveActivityStatus.active): LessonActivityExisting =
    LiveActivityExisting(id, LessonActivityAttributes(day), status, LiveActivityPlanner.runningLessonContent(lessonDay(day), style, now))
private fun pending(day: LocalDate): LessonActivityExisting =
    LiveActivityExisting("P", LessonActivityAttributes(day), LiveActivityStatus.pending, LiveActivityPlanner.scheduledLessonContent(lessonDay(day), style))
private fun runningExam(exam: LiveActivityExam, now: Instant): ExamActivityExisting =
    LiveActivityExisting("E", ExamActivityAttributes(exam.id), LiveActivityStatus.active, LiveActivityPlanner.runningExamContent(exam, style, now))
private fun pendingExam(exam: LiveActivityExam): ExamActivityExisting =
    LiveActivityExisting("E", ExamActivityAttributes(exam.id), LiveActivityStatus.pending, LiveActivityPlanner.examContent(exam, style, exam.start))

private fun ended(id: String) = LiveActivityStep.End<Nothing>(id, null, LiveActivityDismissal.Immediate)
private fun <A, S : JSONEncodable> start(step: LiveActivityStep<A, S>?) = step as LiveActivityStep.Start<A, S>
private fun <A, S : JSONEncodable> schedule(step: LiveActivityStep<A, S>?) = step as LiveActivityStep.Schedule<A, S>
private fun <A, S : JSONEncodable> update(step: LiveActivityStep<A, S>?) = step as LiveActivityStep.Update<S>

class LessonActivityPlannerTests {
    @Test fun startsFifteenMinutesBeforeTheFirstLessonNotEarlier() {
        val early = plan(sources(), at(tue, "07:44"))
        expect(early.isEmpty && early.nextEvaluation == at(tue, "07:45"))
        val plan = plan(sources(), at(tue, "07:45"))
        val start = start(plan.lessonSteps.single())
        expect(start.attributes.day == tue && start.content.state.let { it.index == 0 && it.lessons.size == 3 && !it.isFinal })
        expect(start.content.staleDate == at(tue, "08:00") && start.content.relevanceScore == LiveActivityPolicy.lessonRelevance)
        expect(plan.ledger.hasLesson(tue))
    }

    @Test fun startsDuringALessonWithItsIndexAndTheNextBoundaryAsStaleDate() {
        val plan = plan(sources(), at(tue, "09:00"))
        val content = start(plan.lessonSteps.single()).content
        expect(content.state.index == 1 && content.staleDate == at(tue, "09:40") && plan.nextEvaluation == at(tue, "09:40"))
    }

    @Test fun nothingStartsWithoutPermissionGateOrAfterTheUserDismissedIt() {
        val now = at(tue, "09:00")
        val plans = listOf(
            plan(sources(), now, canStart = false), plan(sources(), now, systemEnabled = false), plan(sources(), now, entitled = false),
            plan(sources(), now, preferences = LiveActivityPreferences(lessonEnabled = false)), plan(sources(), now, ledger = ledger(tue)),
        )
        for (plan in plans) plan.lessonSteps shouldBe emptyList()
    }

    @Test fun adoptsARunningActivityAndUpdatesOnlyWhenTheContentChanged() {
        val started = listOf(running(tue, at(tue, "08:10")))
        plan(sources(), at(tue, "08:30"), ledger = ledger(tue), lessons = started).lessonSteps shouldBe emptyList()
        val step = update(plan(sources(), at(tue, "08:50"), canStart = false, ledger = ledger(tue), lessons = started).lessonSteps.single())
        expect(step.id == "L1" && step.content.state.index == 1 && step.content.staleDate == at(tue, "08:55"))
    }

    @Test fun duplicatesAreEndedAndKeepTheKey() {
        val now = at(tue, "08:10")
        val plan = plan(sources(), now, ledger = ledger(tue), lessons = listOf(running(tue, now, "B"), running(tue, now, "A")))
        plan.lessonSteps shouldBe listOf(ended("B"))
        expect(plan.ledger.hasLesson(tue) && plan.keepsActivity)
    }

    @Test fun endsAfterTheLastLessonWithTheFinalStateForFifteenMinutes() {
        val started = listOf(running(tue, at(tue, "10:00")))
        fun end(dismissal: LiveActivityDismissal) = listOf(LiveActivityStep.End("L1", LiveActivityPlanner.finalLessonContent(style), dismissal))
        plan(sources(), at(tue, "10:40"), lessons = started).lessonSteps shouldBe end(LiveActivityDismissal.After(at(tue, "10:50")))
        plan(sources(), at(tue, "18:00"), lessons = started).lessonSteps shouldBe end(LiveActivityDismissal.Immediate)
        plan(sources(), at(wed, "06:00"), lessons = started).lessonSteps shouldBe end(LiveActivityDismissal.Immediate) // day change
    }

    @Test fun endsOnHolidayAndWhenSwitchedOffAndForgetsTheDay() {
        val now = at(tue, "09:00")
        val started = listOf(running(tue, now))
        val plans = listOf(
            plan(sources(days = listOf(lessonDay(wed))), now, ledger = ledger(tue), lessons = started),
            plan(sources(), now, preferences = LiveActivityPreferences(lessonEnabled = false), ledger = ledger(tue), lessons = started),
            plan(sources(), now, systemEnabled = false, ledger = ledger(tue), lessons = started),
        )
        for (plan in plans) {
            plan.lessonSteps shouldBe listOf(ended("L1"))
            expect(plan.ledgerChanges == listOf(LiveActivityLedgerChange.ForgetLesson(tue)) && !plan.keepsActivity)
        }
        // Restored after a holiday: the planner's own end does not block a restart.
        start(plan(sources(), at(tue, "09:05"), ledger = plans[0].ledger).lessonSteps.single())
        // Swiped away (or ended by the system): recorded, so not started again that day.
        for (status in listOf(LiveActivityStatus.ended, LiveActivityStatus.dismissed)) {
            expect(plan(sources(), at(tue, "10:00"), ledger = ledger(tue), lessons = listOf(running(tue, now, status = status))).isEmpty, status)
        }
    }

    @Test fun schedulesTodayWhenOpenedEarlyAndTomorrowAfterSchool() {
        val morning = schedule(plan(sources(), at(tue, "06:00"), preferences = auto).lessonSteps.single())
        expect(morning.attributes.day == tue && morning.at == at(tue, "07:45"))
        // A scheduled live update that starts needs no update: its content equals the running content before lesson 1.
        morning.content shouldBe LiveActivityPlanner.runningLessonContent(lessonDay(tue), style, at(tue, "07:50"))
        morning.alert shouldBe LiveActivityAlert("First lesson", "Mathematics at ${t(tue, "08:00")}")
        expect(plan(sources(), at(tue, "06:00")).isEmpty) // without "Start automatically"
        val evening = schedule(plan(sources(), at(tue, "19:00"), preferences = auto).lessonSteps.single())
        expect(evening.attributes.day == wed && evening.at == at(wed, "07:45"))
        // During today's lessons tomorrow is not scheduled yet.
        val now = at(tue, "09:00")
        expect(plan(sources(), now, preferences = auto, ledger = ledger(tue), lessons = listOf(running(tue, now))).isEmpty)
        // At most three days ahead.
        expect(plan(sources(days = listOf(lessonDay(date("2026-10-19")))), at(tue, "19:00"), preferences = auto).isEmpty)
    }

    @Test fun aChangedPendingActivityIsRescheduledOnlyWhenOneCanStart() {
        val moved = sources(days = listOf(lessonDay(tue), lessonDay(wed, "07:30")))
        fun evening(sources: LiveActivitySources, canStart: Boolean = true) =
            plan(sources, at(tue, "19:00"), canStart, preferences = auto, ledger = ledger(wed), lessons = listOf(pending(wed)))
        expect(evening(sources()).isEmpty)
        val changed = evening(moved).lessonSteps
        expect(changed.size == 2 && changed[0] == ended("P") && schedule(changed[1]).at == at(wed, "07:15"))
        // In the background nothing could replace it, so it is kept; today's too.
        evening(moved, canStart = false).let { expect(it.isEmpty && it.ledger.hasLesson(wed) && it.keepsActivity) }
        val today = plan(
            sources(days = listOf(lessonDay(tue, "07:40"))), at(tue, "06:00"), canStart = false, preferences = auto, ledger = ledger(tue),
            lessons = listOf(pending(tue)),
        )
        expect(today.isEmpty && today.ledger.hasLesson(tue))
    }

    @Test fun switchingStartAutomaticallyOffCancelsEveryPendingActivity() {
        val examWed = exam(wed, "10:00")
        val both = plan(
            sources(examWed), at(tue, "19:00"), ledger = ledger(wed).copy(exams = examLedger(wed).exams), lessons = listOf(pending(wed)),
            exams = listOf(pendingExam(examWed)),
        )
        expect(both.lessonSteps == listOf(ended("P")) && both.examSteps == listOf(ended("E")) && !both.keepsActivity)
        both.ledger shouldBe LiveActivityLedger()
        plan(sources(), at(tue, "19:00"), canStart = false, ledger = ledger(wed), lessons = listOf(pending(wed))).lessonSteps shouldBe listOf(ended("P"))
        // Today's window is open: the cancelled one is started directly.
        val today = plan(sources(), at(tue, "07:50"), ledger = ledger(tue), lessons = listOf(pending(tue)))
        expect(today.lessonSteps.size == 2 && today.lessonSteps[0] == ended("P") && start(today.lessonSteps[1]).attributes.day == tue)
        expect(today.ledger.hasLesson(tue))
    }

    @Test fun dstChangeKeepsWallClockWindowsAndBoundaries() {
        val sunday = date("2026-10-25")
        val source = sources(days = listOf(lessonDay(sunday)))
        expect(plan(source, at(sunday, "07:44")).isEmpty)
        val content = start(plan(source, at(sunday, "07:45")).lessonSteps.single()).content
        content.staleDate shouldBe at(sunday, "08:00")
        presenter.lesson(content.state, at(sunday, "08:10")).timer shouldBe at(sunday, "08:00")..at(sunday, "08:45")
    }

    @Test fun keepsActivityIsKnownBeforeTheSteps() {
        val now = at(tue, "09:00")
        expect(plan(sources(), now).keepsActivity && !plan(sources(), at(tue, "06:00")).keepsActivity)
        expect(plan(sources(), now, canStart = false, lessons = listOf(running(tue, now))).keepsActivity)
    }
}

class ExamActivityPlannerTests {
    @Test fun windowOpensSixHoursBeforeButNotBeforeTheExamDayAndIsCapped() {
        fun opens(exam: LiveActivityExam) = LiveActivityPlanner.windowStart(exam, context)
        opens(exam(wed, "10:00")) shouldBe at(wed, "04:00")
        opens(exam(wed, "03:00", "04:00")) shouldBe at(wed, "00:00")
        opens(exam(wed, "10:00", "17:00")) shouldBe at(wed, "09:00") // at most eight hours
        exam(wed, "10:00").close shouldBe at(wed, "11:30")
        exam(wed, "10:00", null).close shouldBe at(wed, "11:00")
    }

    @Test fun scheduledStartIsNotBeforeSixUnlessTheExamIsEarly() {
        for ((start, expected) in listOf("10:00" to "06:00", "14:00" to "08:00", "06:10" to "05:55", "00:30" to "00:15")) {
            LiveActivityPlanner.scheduledStart(exam(wed, start, null), context) shouldBe at(wed, expected)
        }
    }

    @Test fun startsInTheWindowWithHigherRelevanceAndCountsDown() {
        val source = sources(exam(tue, "10:00"))
        plan(source, at(tue, "03:59")).examSteps shouldBe emptyList()
        val plan = plan(source, at(tue, "08:00"))
        val start = start(plan.examSteps.single())
        expect(start.attributes.examID == examID && start.content.staleDate == at(tue, "10:00") && plan.ledger.hasExam(examID, tue))
        expect(start.content.relevanceScore > start(plan.lessonSteps.single()).content.relevanceScore) // both run, the exam on top
        val shown = presenter.exam(start.content.state, examID, at(tue, "08:00"))
        expect(shown.phase == LiveActivityDisplay.Phase.upcoming && shown.caption == "Exam today" && shown.timerCaption == "Starts in")
        shown.timer shouldBe at(tue, "08:00")..at(tue, "10:00")
        // Exam countdowns never show seconds.
        expect(shown.countdown!!.mode == WidgetCountdown.Mode.minutes && shown.countdown!!.phrase == "in 2 h" && shown.countdown!!.unitLabel == "until start")
        expect(!shown.showsNowMarker && shown.link == ItemLink.Exam(EntityID(examID)))
    }

    @Test fun runningExamUpdatesOnEditAndEndsAfterwards() {
        val original = exam(tue, "10:00")
        val started = listOf(runningExam(original, at(tue, "08:00")))
        fun step(source: LiveActivitySources, clock: String) = plan(source, at(tue, clock), ledger = examLedger(tue), exams = started).examSteps.single()
        val content = update(step(sources(original), "10:05")).content
        content.staleDate shouldBe at(tue, "11:30")
        val shown = presenter.exam(content.state, examID, at(tue, "10:05"))
        expect(shown.phase == LiveActivityDisplay.Phase.running && shown.caption == "In progress" && shown.timer == at(tue, "10:00")..at(tue, "11:30"))
        expect(shown.countdown?.phrase == "1 h 25 min left" && !shown.showsNowMarker)
        presenter.exam(content.state, examID, at(tue, "11:28")).countdown!!
            .let { expect(it.mode == WidgetCountdown.Mode.minutes && it.phrase == "2 min left") } // never mm:ss
        update(step(sources(original.copy(room = "B2")), "08:00")).content.state.room shouldBe "B2"
        step(sources(original), "11:31") shouldBe
            LiveActivityStep.End("E", LiveActivityPlanner.examContent(original, style, null, isFinal = true), LiveActivityDismissal.After(at(tue, "11:45")))
        step(sources(), "09:00") shouldBe ended("E") // deleted or completed
    }

    @Test fun examIsScheduledTheEveningBeforeAtSixWithAnAlert() {
        val source = sources(exam(wed, "10:00"), days = emptyList())
        val step = schedule(plan(source, at(tue, "20:00"), preferences = auto).examSteps.single())
        expect(step.at == at(wed, "06:00") && step.alert == LiveActivityAlert("Exam today", "Chemistry test at ${t(wed, "10:00")}"))
        expect(plan(source, at(tue, "20:00")).isEmpty)
    }

    @Test fun aMovedExamStartsOnItsNewDay() {
        val moved = sources(exam(wed, "10:00"))
        // Swiped away on Tuesday, then moved to Wednesday: starts on Wednesday; swiped away on Wednesday itself: not again.
        val plan = plan(moved, at(wed, "08:00"), ledger = examLedger(tue))
        expect(start(plan.examSteps.single()).attributes.examID == examID && plan.ledger.hasExam(examID, wed))
        plan(moved, at(wed, "08:00"), ledger = examLedger(wed)).examSteps shouldBe emptyList()
        // Running on Tuesday while it is moved to Thursday: ended and forgotten.
        val away = plan(sources(exam(thu, "10:00")), at(tue, "08:30"), ledger = examLedger(tue), exams = listOf(runningExam(exam(tue, "10:00"), at(tue, "08:00"))))
        expect(away.examSteps == listOf(ended("E")) && away.ledger.exams.isEmpty())
    }

    @Test fun aChangedPendingExamIsReplacedOnlyWhenOneCanStart() {
        val edited = sources(exam(wed, "10:00").copy(room = "B2"), days = emptyList())
        fun plan(canStart: Boolean) =
            plan(edited, at(tue, "19:00"), canStart, preferences = auto, ledger = examLedger(wed), exams = listOf(pendingExam(exam(wed, "10:00"))))
        plan(false).let { expect(it.isEmpty && it.ledger.hasExam(examID, wed)) }
        plan(true).let { expect(it.examSteps.size == 2 && it.examSteps[0] == ended("E") && it.ledger.hasExam(examID, wed)) }
    }

    @Test fun theSecondExamOfADayStartsWhenTheFirstWasSwipedAwayOrEnded() {
        val first = exam(tue, "08:00", "09:30")
        val source = sources(first, exam(tue, "13:00", "14:30", secondExamID), days = emptyList())
        fun steps(clock: String, vararg exams: ExamActivityExisting) = plan(source, at(tue, clock), ledger = examLedger(tue), exams = exams.toList())
        expect(steps("06:30").isEmpty) // the second one's window is not open yet
        start(steps("07:30").examSteps.single()).attributes.examID shouldBe secondExamID
        val firstRunning = runningExam(first, at(tue, "07:00"))
        expect(steps("07:30", firstRunning).examSteps.none { it is LiveActivityStep.Start<*, *> }) // one at a time
        val after = steps("09:31", firstRunning)
        expect(after.examSteps.size == 2 && start(after.examSteps[1]).attributes.examID == secondExamID)
        expect(after.ledger.hasExam(secondExamID, tue) && !after.ledger.hasExam(examID, tue))
    }

    @Test fun anEarlierExamAddedLaterReplacesThePendingOne() {
        val later = exam(thu, "10:00", id = secondExamID)
        fun plan(vararg exams: LiveActivityExam) = plan(
            sources(*exams, days = emptyList()), at(tue, "20:00"), preferences = auto, ledger = examLedger(thu, secondExamID), exams = listOf(pendingExam(later)),
        )
        val replaced = plan(exam(wed, "10:00"), later)
        replaced.examSteps.first() shouldBe ended("E")
        schedule(replaced.examSteps.last()).let { expect(it.attributes.examID == examID && it.at == at(wed, "06:00")) }
        expect(replaced.ledger.hasExam(examID, wed) && !replaced.ledger.hasExam(secondExamID, thu))
        expect(plan(later).isEmpty)
    }
}

class LiveActivityPresentationTests {
    private fun lesson(updated: String, drawn: String = updated) =
        presenter.lesson(LiveActivityPlanner.runningLessonContent(lessonDay(tue), style, at(tue, updated)).state, at(tue, drawn))

    @Test fun currentLessonCountsDownAndNamesTheNextOne() {
        val shown = lesson("08:10")
        expect(shown.phase == LiveActivityDisplay.Phase.running && shown.caption == "Now" && shown.title == "Mathematics" && shown.showsNowMarker)
        expect(shown.timer == at(tue, "08:00")..at(tue, "08:45") && shown.progress == shown.timer && shown.timerCaption == "Time left")
        expect(shown.next == "Next: Biology, ${t(tue, "08:55")}" && shown.detail!!.startsWith("214 · ") && t(tue, "08:45") in shown.detail!!)
        for (part in listOf("Now", "Mathematics", "room 214", "ends at ${t(tue, "08:45")}", "Next", "Biology")) {
            expect(part in shown.accessibilityLabel, "$part missing from ${shown.accessibilityLabel}")
        }
        shown.timerAccessibilityLabel shouldBe "Mathematics, ends at ${t(tue, "08:45")}"
        expect(abs(shown.progressValue(at(tue, "08:15")) - 1.0 / 3) < 0.0001)
        val countdown = shown.countdown!!
        expect(countdown.mode == WidgetCountdown.Mode.timer && countdown.unitLabel == "left" && countdown.phrase == "35 min left")
    }

    @Test fun rendersTheRightLessonWithoutAnUpdateAndNeverGoesBack() {
        lesson("08:10", "09:00").let { expect(it.title == "Biology" && it.timer == at(tue, "08:55")..at(tue, "09:40")) }
        val gap = lesson("08:10", "09:45")
        expect(gap.phase == LiveActivityDisplay.Phase.upcoming && gap.caption == "Next" && gap.timer == at(tue, "09:45")..at(tue, "09:50"))
        expect(gap.timerAccessibilityLabel == "Mathematics, starts at ${t(tue, "09:50")}" && !gap.showsNowMarker)
        gap.countdown!!.let { expect(it.mode == WidgetCountdown.Mode.timer && it.unitLabel == "until start" && it.phrase == "in 5 min") }
        lesson("07:50").let { expect(it.caption == "First lesson" && it.phase == LiveActivityDisplay.Phase.upcoming) }
        lesson("06:00", "06:30").countdown!!.let { expect(it.mode == WidgetCountdown.Mode.minutes && it.phrase == "in 1 h 30 min") }
        // A clock that went back never shows an earlier lesson than the update's index.
        lesson("10:00", "08:10").let { expect(it.phase == LiveActivityDisplay.Phase.upcoming && it.timer?.endInclusive == at(tue, "09:50")) }
    }

    @Test fun afterTheLastLessonAndFinalContentShowTheDayIsOver() {
        val over = lesson("10:00", "10:40")
        expect(over.phase == LiveActivityDisplay.Phase.finished && over.title == "Done for today" && over.timer == null && over.countdown == null)
        presenter.lesson(LiveActivityPlanner.finalLessonContent(style).state, at(tue, "09:00")) shouldBe over
    }

    @Test fun examWithoutEndAndFinished() {
        val state = LiveActivityPlanner.runningExamContent(exam(tue, "10:00", null), style, at(tue, "09:00")).state
        val running = presenter.exam(state, examID, at(tue, "10:30"))
        expect(running.phase == LiveActivityDisplay.Phase.running && running.timer == null && running.compactText == t(tue, "10:00"))
        val done = presenter.exam(state, examID, at(tue, "11:01"))
        expect(done.phase == LiveActivityDisplay.Phase.finished && done.caption == "Exam finished")
    }

    @Test fun gallerySamplesShowTheirPhases() {
        val scenes = LiveActivityGallerySamples.scenes(W.enGB, "en")
        scenes.map { it.id } shouldBe listOf("lesson", "break", "finished", "examCountdown", "examRunning")
        scenes.map { scene ->
            when (val content = scene.content) {
                is LiveActivityGalleryScene.Content.Lesson -> presenter.lesson(content.state, scene.date)
                is LiveActivityGalleryScene.Content.Exam -> presenter.exam(content.state, content.id, scene.date)
            }.phase.name
        } shouldBe listOf("running", "upcoming", "finished", "upcoming", "running")
        expect("10:20" in scenes[0].caption(W.enGB) && scenes[0].timeZone == context.timeZone)
    }
}

class LiveActivityDataTests {
    @Test fun longTextIsCutToTheLimits() {
        val long = "𝔐".repeat(200) // 4-byte characters
        val subject = LiveActivitySubject(W.math.copy(name = long, shortName = long, symbol = SubjectSymbol.SystemImage("a".repeat(31))))
        expect(subject.name.characterCount <= LiveActivityLimits.maxTitleLength && subject.name.toByteArray().size <= LiveActivityLimits.maxTitleBytes)
        expect(subject.name.endsWith("…") && subject.shortName?.characterCount == LiveActivityLimits.maxShortNameLength && subject.symbol == null)
        val slovak = "Slovenský jazyk a literatúra"
        LiveActivityLimits.cut(slovak, LiveActivityLimits.maxTitleLength, LiveActivityLimits.maxTitleBytes) shouldBe slovak
        LiveActivityLimits.cut("abcdefghi ".repeat(10), 48)!!.let { expect(it.characterCount == 48 && it.endsWith("…")) }
        expect(LiveActivityLimits.cut("  ", 5) == null && LiveActivityLimits.cut("12345", 5) == "12345")
    }

    /** The app stores its live updates and preferences as JSON. */
    @Test fun everythingTheAppStoresRoundTrips() {
        val lesson = running(tue, at(tue, "09:00"))
        TabulaJSON.decode(LiveActivityExisting.json(LessonActivityAttributes, LessonActivityAttributes.ContentState), TabulaJSON.encode(lesson)) shouldBe lesson
        val exam = runningExam(exam(tue, "10:00", null), at(tue, "09:00"))
        TabulaJSON.decode(LiveActivityExisting.json(ExamActivityAttributes, ExamActivityAttributes.ContentState), TabulaJSON.encode(exam)) shouldBe exam
        LiveActivityPreferences.decode("""{"lesson":false}""") shouldBe LiveActivityPreferences(lessonEnabled = false)
        LiveActivityPreferences.decode(TabulaJSON.encodeToString(auto)) shouldBe auto
        for (bad in listOf(null, "", "x", "[1]")) expect(LiveActivityPreferences.decode(bad) == defaults && LiveActivityLedger.decode(bad) == LiveActivityLedger())
        val ledger = LiveActivityLedger(listOf(tue), examLedger(wed).exams)
        LiveActivityLedger.decode(TabulaJSON.encodeToString(ledger)) shouldBe ledger
        // The first format's exam list is ignored.
        LiveActivityLedger.decode("""{"days":["2026-10-13"],"exams":["E8A30000-0000-4000-8000-000000000001"]}""") shouldBe LiveActivityLedger(listOf(tue))
    }

    @Test fun ledgerPrunesForgetsAndFollowsTheSwitches() {
        val days = List(20) { tue.adding(days = it) }
        val pruned = LiveActivityLedger().applying(days.map(LiveActivityLedgerChange::RecordLesson))
        pruned.lessonDays shouldBe days.takeLast(LiveActivityLedger.keptDays)
        val exams = LiveActivityLedger().applying(List(40) { LiveActivityLedgerChange.RecordExam(ReminderFixture.uuid(it), tue) })
        expect(exams.exams.size == LiveActivityLedger.keptExams && exams.hasExam(ReminderFixture.uuid(39), tue) && !exams.hasExam(ReminderFixture.uuid(39), wed))

        val monday = tue.adding(days = -1)
        val full = LiveActivityLedger(listOf(monday, tue, wed), examLedger(tue).exams)
        val off = LiveActivityPreferences(lessonEnabled = false, examEnabled = false)
        full.applyingPreferenceChange(defaults, off, tue) shouldBe full // switching off changes nothing here
        full.applyingPreferenceChange(off, off.copy(lessonEnabled = true), tue) shouldBe full.copy(lessonDays = listOf(monday))
        full.applyingPreferenceChange(off, off.copy(examEnabled = true), tue) shouldBe full.copy(exams = emptyList())
        full.systemReenabled(tue) shouldBe LiveActivityLedger(listOf(monday))
    }

    @Test fun runChangesApplyOnTopOfConcurrentWrites() {
        // The run planned with an old ledger; meanwhile Settings cleared today. Applying only the run's changes keeps that write.
        val plan = plan(sources(), at(tue, "19:00"), preferences = auto, ledger = ledger(tue))
        plan.ledgerChanges shouldBe listOf(LiveActivityLedgerChange.RecordLesson(wed))
        LiveActivityLedger().applying(plan.ledgerChanges) shouldBe ledger(wed)
    }

    private fun sourcesAt(now: Instant, context: CalendarContext = sampleContext, database: TabulaDatabase = W.secondary) =
        LiveActivitySources.of(W.build(database, now, context = context), database, now, context)

    @Test fun sourcesFollowTheTodayTabAndTheExamsTab() {
        val source = sourcesAt(W.now)
        val today = W.build(W.secondary).day(tue)!!.lessons.filter { it.takesPlace }
        expect(source.lessonDays.first().day == tue && source.lessonDays.first().lessons.map { it.start } == today.map { it.start(context) }.sorted())
        source.exams shouldBe emptyList() // chemistry is on the 22nd …
        val later = sourcesAt(at(date("2026-10-20"), "09:00")).exams.single() // … in range from the 20th; biology (27th) is not
        expect(later.day == date("2026-10-22") && later.room == "Lab CHE" && later.end == at(date("2026-10-22"), "10:45"))
        val none = LiveActivitySources.of(W.build(null), null, W.now, context)
        expect(none.lessonDays.isEmpty() && none.exams.isEmpty())
    }

    @Test fun sourcesUseWallClockTimesAcrossDSTAndAfterAZoneChange() {
        val friday = date("2026-10-23")
        val home = sourcesAt(at(friday, "09:00"))
        val snapshot = W.build(W.secondary, at(friday, "09:00"))
        expect(home.lessonDays.any { it.day > date("2026-10-25") })
        for (day in home.lessonDays) {
            day.lessons.map { context.local(it.start).time } shouldBe snapshot.day(day.day)!!.lessons.filter { it.takesPlace }.map { it.startTime }.sorted()
        }
        // After moving to New York ("follow device" timetable): the same wall-clock times, in the new zone.
        val newYork = CalendarContext(zone("America/New_York"), Weekday.monday)
        val there = sourcesAt(newYork.date(friday, time("07:00")), newYork)
        there.style.timeZoneID shouldBe "America/New_York"
        val first = there.lessonDays.first()
        val same = home.lessonDay(first.day)!!
        expect(newYork.local(first.firstStart).time == context.local(same.firstStart).time && first.firstStart != same.firstStart)
    }

    @Test fun backgroundRefreshMovesEarlierForALiveActivity() {
        val now = at(tue, "09:00")
        fun refresh(additional: Instant?) = BackgroundRefreshPolicy.earliestBeginDate(at(tue, "20:00"), now, additional)
        refresh(null) shouldBe BackgroundRefreshPolicy.earliestBeginDate(at(tue, "20:00"), now)
        refresh(at(tue, "09:40")) shouldBe at(tue, "09:40")
        refresh(at(tue, "09:05")) shouldBe now + Duration.ofMinutes(15) // never sooner
    }
}
