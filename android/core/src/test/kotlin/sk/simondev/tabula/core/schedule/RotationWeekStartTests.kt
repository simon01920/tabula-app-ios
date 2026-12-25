package sk.simondev.tabula.core.schedule

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

/** `Timetable.rotationWeekStart` : rotation arithmetic uses the persisted week start,
    never the current one of the device or user. */
class RotationWeekStartTests {
    val isoParity = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0)))

    private fun world(rotation: RotationScheme, rotationWeekStart: Weekday): ScheduleWorld {
        var world = ScheduleWorld(rotation = rotation, enabledDays = Weekday.entries.toSet())
        world.timetable = world.timetable.copy(rotationWeekStart = rotationWeekStart)
        return world
    }

    private fun context(firstWeekday: Weekday): CalendarContext =
        CalendarContext(timeZone = Fixture.zone("Europe/Bratislava"), firstWeekday = firstWeekday)

    /** The QA example: Sunday 2026-10-11 (ISO W41, odd) with ISO-parity weeks gets the same cycle week whether the */
    /** device week starts on Monday or Sunday. */
    @Test fun qaExampleSundayIsIndependentOfTheDeviceWeekStart() {
        val sunday = Fixture.date("2026-10-11")
        sunday.weekday shouldBe Weekday.sunday
        sunday.isoWeek.week shouldBe 41
        val monday = world(isoParity, rotationWeekStart = Weekday.monday)
        val weeks = Weekday.entries.map { monday.resolver(context = context(it)).day(sunday).cycleWeek }
        expect(weeks == List(7) { 1 }, "W41 is odd → week 1 for every device week start")

        // A Sun–Thu school persists a Sunday rotation week start: that Sunday opens the W42 school week.
        val sundaySchool = world(isoParity, rotationWeekStart = Weekday.sunday)
        val sundayWeeks = Weekday.entries.map { sundaySchool.resolver(context = context(it)).day(sunday).cycleWeek }
        sundayWeeks shouldBe List(7) { 2 }
    }

    @Test fun everyRotationKindIgnoresTheDeviceWeekStart() {
        for (rotationWeekStart in listOf(Weekday.monday, Weekday.sunday, Weekday.saturday)) everyRotationKindIgnoresTheDeviceWeekStart(rotationWeekStart)
    }

    private fun everyRotationKindIgnoresTheDeviceWeekStart(rotationWeekStart: Weekday) {
        val schemes: List<RotationScheme> = listOf(
            isoParity,
            RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.continuous, offset = 1))),
            RotationScheme.WeekCycle(WeekCycle(length = 3, anchor = WeekCycleAnchor.ReferenceWeek(date = Fixture.date("2026-09-01"), cycleWeek = 2))))
        for (scheme in schemes) {
            val world = world(scheme, rotationWeekStart = rotationWeekStart)
            val expected = RotationResolver(timetable = world.timetable)
            val rotations = Weekday.entries.map { world.resolver(context = context(it)).rotation }
            for (date in LocalDateRange(start = Fixture.date("2026-08-20"), end = Fixture.date("2027-02-10")).days) {
                val byDevice = (rotations.map { it.cycleWeek(on = date) }).toSet()
                expect(byDevice == setOf(expected.cycleWeek(on = date)), "${scheme} ${date}")
            }
        }
    }

    /** The worked example of DOMAIN_MODEL §4.3 (normative): if this fails, the document or the code changed. */
    @Test fun normativeExampleOfDomainModel() {
        fun week(year: Int, number: Int): ISOWeek {
            // The Thursday of an ISO week always lies in its ISO year: start from 4 Jan (always W01).
            val jan4 = LocalDate.of(year, month = 1, day = 4)!!
            return jan4.adding(days = 7 * (number - 1)).isoWeek
        }
        fun strict(w: ISOWeek): Int =
        WeekParity.cycleWeek(w, policy = ISOWeekParityPolicy.strict, offset = 0, length = 2)
        fun continuous(w: ISOWeek): Int =
        WeekParity.cycleWeek(w, policy = ISOWeekParityPolicy.continuous, offset = 0, length = 2)
        listOf(week(2026, 52), week(2026, 53), week(2027, 1), week(2027, 2)).map(::strict) shouldBe listOf(2, 1, 1, 2)
        week(2026, 36).monday shouldBe Fixture.date("2026-08-31")
        listOf(week(2026, 36), week(2026, 53), week(2027, 1), week(2027, 34), week(2027, 35)).map(::continuous) shouldBe listOf(2, 1, 2, 1, 1)
        expect(WeekParity.cycleWeek(week(2026, 41), policy = ISOWeekParityPolicy.strict, offset = 1, length = 2) == 2, "offset 1 swaps A/B")
        expect(WeekParity.cycleWeek(week(2027, 1), policy = ISOWeekParityPolicy.strict, offset = 0, length = 3) == 1, "restarts at W01")
        for (profile in UserProfile.knownValues + listOf(UserProfile("teacher"))) {
            for (region in listOf("SK", "CZ", "US", null)) {
                WeekParity.defaultPolicy(profile, regionCode = region) shouldBe ISOWeekParityPolicy.strict
            }
        }
    }

    @Test fun missingKeyDecodesAsMonday() {
        val tree = TabulaJSON.parse(Fixture.fullDatabase().encoded()) as JSONValue.Object
        val timetables = (tree.members.getValue("timetables") as JSONValue.Array).items.map { it as JSONValue.Object }
        for (timetable in timetables) timetable.members["rotationWeekStart"] shouldBe JSONValue.Integer(1)
        val stripped = JSONValue.Array(timetables.map { JSONValue.Object(it.members - "rotationWeekStart") })
        val db = TabulaDatabase.fromJSON(JSONValue.Object(tree.members + ("timetables" to stripped)))
        expect(db.timetables.all { it.rotationWeekStart == Weekday.monday })
        expect(db.unknownFields.isEmpty)

        var sunday = Fixture.fullDatabase()
        sunday = sunday.copy(timetables = sunday.timetables.with(0) { copy(rotationWeekStart = Weekday.sunday) })
        Fixture.roundTrip(TabulaDatabase, sunday).timetables[0].rotationWeekStart shouldBe Weekday.sunday
    }

    @Test fun onboardingFixesTheWeekStartAtCreation() {
        fun timetable(override: Weekday?, locale: Weekday?): Timetable {
            var ids = SequentialIDGenerator(namespace = 3)
            var clock = TestClock()
            var answers = OnboardingAnswers(profile = UserProfile.secondary, timetableName = "S", bellScheduleName = "N",
                                            weekStartOverride = override)
            if (locale != null) { answers = answers.copy(localeFirstWeekday = locale) }
            return OnboardingBuilder.makeInitialDatabase(answers = answers, ids = ids, clock = clock, now = Fixture.now).timetables[0]
        }
        timetable(override = null, locale = null).rotationWeekStart shouldBe Weekday.monday
        timetable(override = null, locale = Weekday.sunday).rotationWeekStart shouldBe Weekday.sunday
        timetable(override = Weekday.saturday, locale = Weekday.sunday).rotationWeekStart shouldBe Weekday.saturday
    }

    @Test fun shareCarriesTheWeekStartAndDefaultsToMonday() {
        // Omitted when Monday (the golden v1 payloads stay byte-identical) …
        val minimal = ShareFixture.minimalPayload()
        expect(!(ShareFixture.unvalidatedJSON(minimal)).contains("\"ws\""))
        val (importedMonday, mondayID) = ShareFixture.importIntoEmptyDatabase(minimal)
        importedMonday.timetables.firstOrNull { it.id == mondayID }?.rotationWeekStart shouldBe Weekday.monday

        // … written as an ISO weekday otherwise, and materialised on import.
        var db = Fixture.fullDatabase()
        db = db.copy(timetables = db.timetables.with(0) { copy(rotationWeekStart = Weekday.sunday) })
        val payload = ShareFixture.payload(db, db.timetables[0].id)
        payload.timetable.rotationWeekStart shouldBe Weekday.sunday
        val json = ShareFixture.unvalidatedJSON(payload)
        expect(json.contains("\"ws\":7"))
        val decoded = ShareCodec.decode(ShareCodec.encode(payload).text)
        decoded.timetable.rotationWeekStart shouldBe Weekday.sunday
        val (imported, id) = ShareFixture.importIntoEmptyDatabase(decoded)
        imported.timetables.firstOrNull { it.id == id }?.rotationWeekStart shouldBe Weekday.sunday

        // An invalid weekday is malformed, not a crash.
        val bad = json.replace("\"ws\":7", "\"ws\":9")
        expect(ShareFixture.errorDecoding(ShareFixture.envelope(json = bad)) != null)
    }

    @Test fun weekGridFollowsTheDisplayWeekAndLabelsItsMiddleDay() {
        val world = world(RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0), labels = listOf("A", "B"))),
                          rotationWeekStart = Weekday.monday)
        // Device week starts on Sunday: the grid shows Sun 11 … Sat 17 Oct; Sunday is still W41 (A), the rest W42 (B).
        val resolver = world.resolver(context = context(Weekday.sunday))
        val grid = GridLayout.week(containing = Fixture.date("2026-10-13"), resolver = resolver)
        grid.weekStart shouldBe Fixture.date("2026-10-11")
        grid.cycleWeek shouldBe 2
        grid.cycleLabel shouldBe "B"
        grid.columns.firstOrNull()?.date shouldBe Fixture.date("2026-10-11")
        grid.columns.firstOrNull()?.cycleWeek shouldBe 1
        expect(grid.columns.drop(1).all { it.cycleWeek == 2 })
        GridLayout.displayWeekStart(today = Fixture.date("2026-10-13"), resolver = resolver) shouldBe Fixture.date("2026-10-11")
    }
}
