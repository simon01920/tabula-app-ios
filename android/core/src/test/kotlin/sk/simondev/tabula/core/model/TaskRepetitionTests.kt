package sk.simondev.tabula.core.model

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.sync.SyncFixture.at
import java.util.UUID

class TaskRepetitionTests {
    private val daily = RepeatFrequency.daily
    private val weekly = RepeatFrequency.weekly
    private val monthly = RepeatFrequency.monthly
    private val monWed = setOf(Weekday.monday, Weekday.wednesday)

    private fun next(
        frequency: RepeatFrequency, after: String, every: Int = 1, on: Set<Weekday> = emptySet(), until: String? = null,
    ): LocalDate? = RepeatRule(frequency, every, on, until?.let(::date)).nextDate(after = date(after))

    @Test fun daily() {
        next(daily, "2026-10-08") shouldBe date("2026-10-09")
        next(daily, "2026-12-30", every = 3) shouldBe date("2027-01-02")
        next(daily, "2028-02-28") shouldBe date("2028-02-29")
        next(daily, "2026-10-08", on = setOf(Weekday.monday)) shouldBe date("2026-10-09") // weekdays are ignored for daily
    }

    @Test fun weekly() {
        // 2026-10-05 is a Monday.
        next(weekly, "2026-10-08") shouldBe date("2026-10-15") // empty weekdays = the due date's weekday
        next(weekly, "2026-10-05", on = monWed) shouldBe date("2026-10-07")
        next(weekly, "2026-10-07", on = monWed) shouldBe date("2026-10-12")
        next(weekly, "2026-10-07", every = 2, on = monWed) shouldBe date("2026-10-19") // every 2nd ISO week
        next(weekly, "2026-10-05", every = 2, on = monWed) shouldBe date("2026-10-07") // same week first
        next(weekly, "2026-10-06", on = monWed) shouldBe date("2026-10-07") // due day not in the set
        // Weeks are ISO (Monday–Sunday) whatever the user's week start: Sunday closes its week.
        next(weekly, "2026-10-11", every = 2, on = setOf(Weekday.monday)) shouldBe date("2026-10-19")
        next(weekly, "2026-10-11", every = 2, on = setOf(Weekday.sunday)) shouldBe date("2026-10-25")
        // Across the 53-week ISO year 2026 and a year boundary.
        next(weekly, "2026-12-31") shouldBe date("2027-01-07")
    }

    @Test fun monthlySkipsMonthsWithoutTheDay() {
        next(monthly, "2026-10-08") shouldBe date("2026-11-08")
        next(monthly, "2027-01-31") shouldBe date("2027-03-31") // February has no 31st: skipped, no clamping
        next(monthly, "2027-03-31") shouldBe date("2027-05-31") // no drift after a skip
        next(monthly, "2026-11-30", every = 3) shouldBe date("2027-05-30") // Feb 30 skipped
        next(monthly, "2028-02-29", every = 12) shouldBe date("2032-02-29") // next leap year
        next(monthly, "2096-02-29", every = 12) shouldBe date("2104-02-29") // 2100 is not a leap year
        next(monthly, "2026-12-15") shouldBe date("2027-01-15")
    }

    @Test fun endsAndHostileValues() {
        next(daily, "2026-10-08", until = "2026-10-09") shouldBe date("2026-10-09") // inclusive
        next(daily, "2026-10-08", until = "2026-10-08") shouldBe null
        next(RepeatFrequency("yearly"), "2026-10-08") shouldBe null
        next(daily, "2026-10-08", every = 0) shouldBe null
        next(weekly, "2026-10-08", every = -1) shouldBe null
        for (frequency in RepeatFrequency.knownValues) {
            next(frequency, "2026-10-08", every = Int.MAX_VALUE) shouldBe null
            next(frequency, "9999-12-31", every = Int.MAX_VALUE, on = setOf(Weekday.monday, Weekday.sunday)) shouldBe null
            next(frequency, "9999-12-31") shouldBe null
        }
    }

    /** The closed forms equal day-by-day / month-by-month oracles. */
    @Test fun matchesBruteForceOracles() {
        val rng = TestRNG(0x5EED)
        val start = date("2024-01-01")
        repeat(1_500) {
            val date = start.adding(days = rng.nextInt(366 * 6 + 1))
            val interval = rng.nextInt(1, 6)
            val weekdays = Weekday.entries.filter { rng.nextInt(3) == 0 }.toSet()
            val days = weekdays.ifEmpty { setOf(date.weekday) }
            fun monday(of: LocalDate) = of.adding(days = 1 - of.weekday.rawValue)
            val oracle = (1..7 * interval + 7).map(date::adding).first {
                monday(date).days(to = monday(it)) / 7 % interval == 0 && it.weekday in days
            }
            RepeatRule(weekly, interval, weekdays).nextDate(after = date) shouldBe oracle
            val monthOracle = (1..48).firstNotNullOfOrNull { step ->
                val index = date.year * 12 + date.month - 1 + step * interval
                LocalDate.of(index / 12, index % 12 + 1, date.day)
            }
            RepeatRule(monthly, interval).nextDate(after = date) shouldBe monthOracle
            RepeatRule(daily, interval).nextDate(after = date) shouldBe date.adding(days = interval)
        }
    }

    @Test fun nextOccurrenceCopiesTheSeriesAndResetsTheOccurrence() {
        val original = Fixture.fullDatabase().tasks.first { it.repeatRule != null }
        // Due Thu 2026-10-08 08:00, weekly on Mon + Wed → next Mon 2026-10-12 08:00.
        val first = original.subtasks[0]
        val deleted = first.copy(id = EntityID.parse("000000F1-0000-4000-8000-0000000000DE")!!, meta = first.meta.copy(isDeleted = true))
        val task = original.copy(subtasks = original.subtasks + deleted, completedAt = Fixture.now)
        val stamp = HLCTimestamp(1_791_000_000_000, 0u, 7u)
        val next = task.nextOccurrence(createdAt = stamp)!!
        next.id shouldBe TaskItem.nextOccurrenceID(after = task.id)
        // Everything not listed here is copied.
        next shouldBe task.copy(
            id = next.id, meta = EntityMeta.created(at = stamp), due = TaskDue.DateTime(date("2026-10-12"), time("08:00")), linkedLesson = null,
            completedAt = null, attachments = emptyList(), subtasks = next.subtasks,
        )
        next.subtasks.map { Triple(it.title, it.completedAt, it.meta) } shouldBe
            original.subtasks.map { Triple(it.title, null, EntityMeta.created(at = stamp)) } // tombstoned subtasks are not copied
        expect((next.subtasks.map { it.id } intersect task.subtasks.map { it.id }.toSet()).isEmpty())
        // Deterministic: the same input gives the same IDs on every device and run.
        val again = task.nextOccurrence(createdAt = HLCTimestamp(1, 0u, 9u))!!
        expect(again.id == next.id && again.subtasks.map { it.id } == next.subtasks.map { it.id })
        expect(next.id.uuidString[14] == '8' && next.id.uuidString[19] in "89AB", "version-8 name-based UUID")
        val third = next.nextOccurrence(createdAt = stamp)!!
        third.due shouldBe TaskDue.DateTime(date("2026-10-14"), time("08:00"))
        expect(third.id == TaskItem.nextOccurrenceID(after = next.id) && third.id != next.id)

        task.copy(repeatRule = null).nextOccurrence(stamp) shouldBe null
        task.copy(due = TaskDue.Unknown(jsonObject("kind" to "week"))).nextOccurrence(stamp) shouldBe null
        task.copy(due = null).nextOccurrence(stamp) shouldBe null
        task.copy(due = TaskDue.Date(date("2027-01-31"))).nextOccurrence(stamp) shouldBe null // past until
    }

    /** Derived IDs are shared with iOS: the first 16 bytes of SHA-256 with the version-8 and variant bits. */
    @Test fun derivedIDsFollowTheSharedRecipe() {
        DerivedUUID.make("tabula.absence.v1|x") shouldBe expectedDerived("tabula.absence.v1|x")
    }

    private fun expectedDerived(name: String): UUID {
        val hex = TabulaSHA256.hexDigest(name.toByteArray()).take(32).toCharArray()
        hex[12] = '8'
        hex[16] = "89ab"[hex[16].digitToInt(16) and 3]
        val h = String(hex)
        return parseUUID(listOf(h.substring(0, 8), h.substring(8, 12), h.substring(12, 16), h.substring(16, 20), h.substring(20)).joinToString("-"))!!
    }

    /** Two devices complete the same occurrence while offline; after syncing there is exactly one next task. */
    @Test fun concurrentCompletionOnTwoDevicesConverges() {
        val setup = HybridLogicalClock(1u)
        val draft = TaskItem(
            SyncFixture.taskID(1), Fixture.meta(), "Vocabulary", due = TaskDue.Date(date("2026-10-08")), repeatRule = RepeatRule(weekly),
            subtasks = listOf(SyncFixture.subtask(1, "Learn"), SyncFixture.subtask(2, "Test yourself", 1)),
        )
        val task = MutationStamper.stamp(null, draft, setup, at(0))
        fun completeOnDevice(node: ULong, millis: Long): TabulaDatabase {
            val clock = HybridLogicalClock(node, setup.last)
            val done = task.copy(completedAt = at(millis), subtasks = task.subtasks.map { it.copy(completedAt = at(millis)) })
            val stamped = MutationStamper.stamp(task, done, clock, at(millis))
            val next = done.nextOccurrence(createdAt = clock.tick(at(millis)))!!
            return TabulaDatabase(settings = AppSettings.untouchedDefaults, tasks = listOf(stamped, next))
        }
        val deviceA = completeOnDevice(0xAu, 1_000)
        val deviceB = completeOnDevice(0xBu, 5_000)
        val ab = SyncMerge.merge(deviceA, deviceB)
        String(ab.encoded()) shouldBe String(SyncMerge.merge(deviceB, deviceA).encoded())
        ab.tasks.size shouldBe 2
        val next = ab.tasks.first { it.id == TaskItem.nextOccurrenceID(after = task.id) }
        expect(next.due == TaskDue.Date(date("2026-10-15")) && next.completedAt == null && next.subtasks.size == 2)
        expect(next.subtasks.all { it.completedAt == null } && ab.tasks.first { it.id == task.id }.isCompleted && ab.isValid)
        SyncMerge.merge(ab, deviceA) shouldBe ab
    }
}
