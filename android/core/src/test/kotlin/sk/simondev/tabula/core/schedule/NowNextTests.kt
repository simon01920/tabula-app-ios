package sk.simondev.tabula.core.schedule

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

class NowNextTests {
    /** Tuesday: P1 Math 08:00–08:45, P2 Physics 08:55–09:40, P5 English 12:20–13:05. Wednesday: P1 Math. */
    private fun world(): Quint<ScheduleWorld, EntityID<Lesson>, EntityID<Lesson>, EntityID<Lesson>, EntityID<Lesson>> {
        val world = ScheduleWorld()
        val math = world.lesson(world.math, Weekday.tuesday, period = 1)
        val physics = world.lesson(world.physics, Weekday.tuesday, period = 2)
        val english = world.lesson(world.english, Weekday.tuesday, period = 5)
        val wednesday = world.lesson(world.math, Weekday.wednesday, period = 1)
        return Quint(world, math, physics, english, wednesday)
    }

    @Test fun boundariesAreHalfOpen() {
        val (w, math, physics, english, wednesday) = world()
        val resolver = w.resolver
        val atStart = resolver.nowAndNext(at = w.instant("2026-10-06", "08:00"))
        atStart.state shouldBe NowNext.State.InLesson
        atStart.current?.source shouldBe ResolvedLesson.Source.Lesson(math)
        atStart.remaining shouldBe (45 * 60) * 1.0
        atStart.next?.source shouldBe ResolvedLesson.Source.Lesson(physics)
        atStart.untilNext shouldBe (55 * 60) * 1.0
        atStart.at shouldBe w.instant("2026-10-06", "08:00")

        val before = resolver.nowAndNext(at = w.instant("2026-10-06", "07:59", seconds = 59))
        before.state shouldBe NowNext.State.BeforeFirstLesson
        before.current shouldBe null
        before.remaining shouldBe null
        before.next?.source shouldBe ResolvedLesson.Source.Lesson(math)
        before.untilNext shouldBe 1 * 1.0

        val atEnd = resolver.nowAndNext(at = w.instant("2026-10-06", "08:45"))
        atEnd.state shouldBe NowNext.State.BetweenLessons
        atEnd.current shouldBe null
        atEnd.next?.source shouldBe ResolvedLesson.Source.Lesson(physics)
        atEnd.untilNext shouldBe 600 * 1.0

        val lastSecond = resolver.nowAndNext(at = w.instant("2026-10-06", "08:44", seconds = 59))
        lastSecond.current?.source shouldBe ResolvedLesson.Source.Lesson(math)
        lastSecond.remaining shouldBe 1 * 1.0

        val inBreak = resolver.nowAndNext(at = w.instant("2026-10-06", "08:50"))
        inBreak.state shouldBe NowNext.State.BetweenLessons
        inBreak.untilNext shouldBe 300 * 1.0

        val freePeriods = resolver.nowAndNext(at = w.instant("2026-10-06", "10:00"))
        freePeriods.state shouldBe NowNext.State.BetweenLessons
        freePeriods.next?.source shouldBe ResolvedLesson.Source.Lesson(english)
        freePeriods.untilNext shouldBe (140 * 60) * 1.0

        val afterLast = resolver.nowAndNext(at = w.instant("2026-10-06", "13:05"))
        afterLast.state shouldBe NowNext.State.AfterLastLesson
        afterLast.next?.source shouldBe ResolvedLesson.Source.Lesson(wednesday)
        afterLast.next?.date shouldBe Fixture.date("2026-10-07")
        afterLast.untilNext shouldBe (18 * 60 + 55) * 60 * 1.0
    }

    @Test fun weekendsHolidaysAndCancellations() {
        val (w, math, physics) = world()
        val autumn = w.holiday("2026-10-26", "2026-10-30")
        val weekend = w.resolver.nowAndNext(at = w.instant("2026-10-10", "12:00"))
        weekend.state shouldBe NowNext.State.NoLessonsToday
        weekend.next?.source shouldBe ResolvedLesson.Source.Lesson(math)
        weekend.next?.date shouldBe Fixture.date("2026-10-13")

        val holiday = w.resolver.nowAndNext(at = w.instant("2026-10-27", "10:00"))
        holiday.state shouldBe NowNext.State.InBreak(autumn)
        holiday.current shouldBe null
        holiday.next?.date shouldBe Fixture.date("2026-11-03")
        holiday.untilNext shouldBe (6 * 24 + 22) * 3600 * 1.0

        // Across the DST change of 25 October: the countdown is real elapsed time.
        val friday = w.resolver.nowAndNext(at = w.instant("2026-10-23", "13:30"))
        friday.state shouldBe NowNext.State.NoLessonsToday
        friday.next?.date shouldBe Fixture.date("2026-11-03")
        friday.untilNext shouldBe DateInterval(w.instant("2026-10-23", "13:30"), w.instant("2026-11-03", "08:00")).duration
        expect(friday.untilNext == ((10 * 24 + 18) * 3600 + 30 * 60 + 3600) * 1.0, "one extra hour from the fall-back")

        w.override("2026-10-06", OverrideChange.CancelLesson(math))
        val cancelled = w.resolver.nowAndNext(at = w.instant("2026-10-06", "08:10"))
        cancelled.current shouldBe null
        cancelled.state shouldBe NowNext.State.BeforeFirstLesson
        cancelled.next?.source shouldBe ResolvedLesson.Source.Lesson(physics)

        w.override("2026-10-13", OverrideChange.CancelDay(note = null))
        val cancelledDay = w.resolver.nowAndNext(at = w.instant("2026-10-13", "09:00"))
        cancelledDay.state shouldBe NowNext.State.NoLessonsToday
        cancelledDay.next?.date shouldBe Fixture.date("2026-10-14")

        // An added lesson during the holidays is a real lesson.
        val camp = w.override("2026-10-28", OverrideChange.AddLesson(OneOffLesson(subjectID = w.english,
                                                                    slot = LessonSlot.Time(start = Fixture.time("09:00"), end = Fixture.time("12:00")))))
        val duringCamp = w.resolver.nowAndNext(at = w.instant("2026-10-28", "10:00"))
        duringCamp.state shouldBe NowNext.State.InLesson
        duringCamp.current?.id shouldBe OccurrenceID.oneOff(camp)
        w.resolver.nowAndNext(at = w.instant("2026-10-28", "13:00")).state shouldBe NowNext.State.AfterLastLesson
    }

    @Test fun horizonAndMidnight() {
        val (w, math, _, _, wednesday) = world()
        val resolver = w.resolver
        resolver.nowAndNext(at = w.instant("2026-10-06", "13:30"), horizonDays = 0).next shouldBe null
        resolver.nowAndNext(at = w.instant("2026-10-06", "13:30"), horizonDays = 1).next?.source shouldBe ResolvedLesson.Source.Lesson(wednesday)
        resolver.nowAndNext(at = w.instant("2026-10-08", "13:30"), horizonDays = 4).next shouldBe null // Thu → Mon
        val midnight = resolver.nowAndNext(at = w.instant("2026-10-06", "00:00"))
        midnight.state shouldBe NowNext.State.BeforeFirstLesson
        midnight.next?.source shouldBe ResolvedLesson.Source.Lesson(math)
        midnight.untilNext shouldBe (8 * 3600) * 1.0
        val lastMondaySecond = resolver.nowAndNext(at = w.instant("2026-10-05", "23:59", seconds = 59))
        lastMondaySecond.state shouldBe NowNext.State.NoLessonsToday
        lastMondaySecond.untilNext shouldBe (8 * 3600 + 1) * 1.0
    }

    @Test fun overlappingLessonsPreferTheLatestStart() {
        val (w, math, physics) = world()
        val overlap = w.override("2026-10-06", OverrideChange.AddLesson(OneOffLesson(subjectID = w.english,
                                                                       slot = LessonSlot.Time(start = Fixture.time("08:30"), end = Fixture.time("09:00")))))
        val now = w.resolver.nowAndNext(at = w.instant("2026-10-06", "08:35"))
        now.current?.id shouldBe OccurrenceID.oneOff(overlap)
        now.remaining shouldBe (25 * 60) * 1.0
        now.next?.source shouldBe ResolvedLesson.Source.Lesson(physics)
        val earlier = w.resolver.nowAndNext(at = w.instant("2026-10-06", "08:20"))
        earlier.current?.source shouldBe ResolvedLesson.Source.Lesson(math)
        earlier.next?.id shouldBe OccurrenceID.oneOff(overlap)
        w.day("2026-10-06").conflicts.map { it.kind } shouldBe listOf(Conflict.Kind.overlap)
    }
}
