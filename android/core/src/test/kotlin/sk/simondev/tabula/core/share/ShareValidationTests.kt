package sk.simondev.tabula.core.share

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

class ShareValidationTests {
    /** The error `mutate(minimalPayload)` causes, checked both by `validate()` and through a full envelope. */
    private fun error(mutate: SharePayloadV1.() -> SharePayloadV1): ShareError? {
        val payload = ShareFixture.minimalPayload().mutate()
        val direct = ShareFixture.errorValidating(payload)
        val viaEnvelope = ShareFixture.errorDecoding(ShareFixture.envelope(ShareFixture.unvalidatedJSON(payload)))
        expect(direct == viaEnvelope, "validate() and decode disagree")
        return viaEnvelope
    }

    /** The error of the minimal payload's JSON after a textual replacement. */
    private fun error(target: String, replacement: String): ShareError? {
        val json = ShareFixture.unvalidatedJSON(ShareFixture.minimalPayload())
        expect(json.contains(target), "fixture JSON lacks ${target}")
        return ShareFixture.errorDecoding(ShareFixture.envelope(json = json.replace(target, replacement)))
    }

    @Test fun minimalPayloadIsValid() {
        error { this } shouldBe null
        expect(ShareFixture.minimalPayload().validate().isEmpty())
    }

    // MARK: References

    @Test fun danglingReferences() {
        error { copy(lessons = lessons.with(0) { copy(subject = 1) }) } shouldBe ShareError.DanglingReference(path = "l[0].s")
        error { copy(lessons = lessons.with(0) { copy(subject = -1) }) } shouldBe ShareError.DanglingReference(path = "l[0].s")
        error { copy(lessons = lessons.with(0) { copy(slot = ShareLessonSlot.Period(key = 7, span = 1)) }) } shouldBe ShareError.DanglingReference(path = "l[0].p")
        error { copy(lessons = lessons.with(0) { copy(validity = ShareValidity.Terms(setOf(0))) }) } shouldBe ShareError.DanglingReference(path = "l[0].vt")
        error { copy(timetable = timetable.copy(timeStructure = ShareTimeStructure.BellSchedule(defaultIndex = 1, perWeekday = emptyMap()))) } shouldBe ShareError.DanglingReference(path = "t.ts.d")
        error { copy(timetable = timetable.copy(timeStructure = ShareTimeStructure.BellSchedule(defaultIndex = 0, perWeekday = mapOf(Weekday.friday to 3)))) } shouldBe ShareError.DanglingReference(path = "t.ts.w.5")
        error { copy(bellSchedules = emptyList()) } shouldBe ShareError.DanglingReference(path = "t.ts.d")
        error {
            copy(includesTasks = true, tasks = listOf(ShareTask(title = "T", subject = 4)))
        } shouldBe ShareError.DanglingReference(path = "k[0].s")
        error {
            copy(includesTasks = true, tasks = listOf(ShareTask(title = "T", linkedLesson = ShareLessonLink(lesson = 1, date = Fixture.date("2026-10-05")))))
        } shouldBe ShareError.DanglingReference(path = "k[0].ll")
        error {
            copy(includesTasks = true, exams = listOf(ShareExam(title = "E", subject = 9, date = Fixture.date("2026-10-05"))))
        } shouldBe ShareError.DanglingReference(path = "x[0].s")
    }

    // MARK: Duplicates

    @Test fun duplicates() {
        error { copy(bellSchedules = bellSchedules.with(0) { copy(periods = periods.with(1) { copy(key = 0) }) }) } shouldBe ShareError.Duplicate(path = "b[0].p[1].k")
        error(""""d":[1,2]""", """"d":[1,2,1]""") shouldBe ShareError.Duplicate(path = "t.d")
        error(""""w":1}""", """"w":1,"cw":[1,1]}""") shouldBe ShareError.Duplicate(path = "l[0].cw")
        error(""""w":1}""", """"w":1,"vt":[0,0]}""") shouldBe ShareError.Duplicate(path = "l[0].vt")
        error(""""dv":"grid"""", """"dv":"grid","fv":["room","room"]""") shouldBe ShareError.Duplicate(path = "t.fv")
    }

    // MARK: Time and date ranges

    @Test fun timeAndDateRanges() {
        error { copy(bellSchedules = bellSchedules.with(0) { copy(periods = periods.with(0) { copy(end = Fixture.time("08:00")) }) }) } shouldBe ShareError.InvalidTimeRange(path = "b[0].p[0]")
        error { copy(bellSchedules = bellSchedules.with(0) { copy(periods = periods.with(0) { copy(end = Fixture.time("07:00")) }) }) } shouldBe ShareError.InvalidTimeRange(path = "b[0].p[0]")
        error { copy(lessons = lessons.with(0) { copy(slot = ShareLessonSlot.Time(start = Fixture.time("10:00"), end = Fixture.time("10:00"))) }) } shouldBe ShareError.InvalidTimeRange(path = "l[0]")
        error {
            copy(includesTasks = true, exams = listOf(ShareExam(title = "E", date = Fixture.date("2026-10-05"), start = Fixture.time("09:00"), end = Fixture.time("08:00"))))
        } shouldBe ShareError.InvalidTimeRange(path = "x[0]")
        val backwards = LocalDateRange(start = Fixture.date("2027-01-31"), end = Fixture.date("2026-09-01"))
        error { copy(terms = listOf(ShareTerm(name = "T", range = backwards))) } shouldBe ShareError.InvalidDateRange(path = "r[0]")
        error { copy(breaks = listOf(ShareBreak(name = "B", range = backwards))) } shouldBe ShareError.InvalidDateRange(path = "h[0]")
        error { copy(lessons = lessons.with(0) { copy(validity = ShareValidity.Range(backwards)) }) } shouldBe ShareError.InvalidDateRange(path = "l[0].vr")
        // Dates are limited to 1970…2199.
        val ancient = LocalDateRange(start = Fixture.date("1969-12-31"), end = Fixture.date("2026-01-01"))
        error { copy(terms = listOf(ShareTerm(name = "T", range = ancient))) } shouldBe ShareError.InvalidValue(path = "r[0].a")
        error {
            copy(includesTasks = true, exams = listOf(ShareExam(title = "E", date = Fixture.date("9999-12-31"))))
        } shouldBe ShareError.InvalidValue(path = "x[0].d")
        error(""""a":"08:00"""", """"a":"24:00"""") shouldBe ShareError.MalformedPayload(path = "b[0].p[0].a")
        error(""""a":"08:00"""", """"a":"8:00"""") shouldBe ShareError.MalformedPayload(path = "b[0].p[0].a")
    }

    // MARK: Values

    @Test fun outOfRangeValues() {
        fun weekCycle(length: Int, anchor: WeekCycleAnchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0)): RotationScheme =
        RotationScheme.WeekCycle(WeekCycle(length = length, anchor = anchor))
        error { copy(timetable = timetable.copy(rotation = weekCycle(7))) } shouldBe ShareError.InvalidValue(path = "t.ro.n")
        error { copy(timetable = timetable.copy(rotation = weekCycle(1))) } shouldBe ShareError.InvalidValue(path = "t.ro.n")
        error { copy(timetable = timetable.copy(rotation = weekCycle(2, WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.continuous, offset = 2)))) } shouldBe ShareError.InvalidValue(path = "t.ro.a.o")
        error { copy(timetable = timetable.copy(rotation = weekCycle(2, WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.continuous, offset = Int.MAX_VALUE)))) } shouldBe ShareError.InvalidValue(path = "t.ro.a.o")
        error { copy(timetable = timetable.copy(rotation = weekCycle(3, WeekCycleAnchor.ReferenceWeek(date = Fixture.date("2026-09-01"), cycleWeek = 0)))) } shouldBe ShareError.InvalidValue(path = "t.ro.a.w")
        error {
            copy(timetable = timetable.copy(rotation = RotationScheme.WeekCycle(WeekCycle(length = 2, anchor = WeekCycleAnchor.IsoWeekParity(policy = ISOWeekParityPolicy.strict, offset = 0),
                                                         labels = List(11) { "x" }))))
        } shouldBe ShareError.InvalidValue(path = "t.ro.lb")
        val dayCycle = DayCycle(length = 6, anchorDate = Fixture.date("2026-09-01"), anchorIndex = 0)
        error { copy(timetable = timetable.copy(rotation = RotationScheme.DayCycle(dayCycle))) } shouldBe ShareError.InvalidValue(path = "t.ro.i")
        var noDays = DayCycle(length = 6, anchorDate = Fixture.date("2026-09-01"))
        noDays = noDays.copy(schoolDays = emptySet())
        error { copy(timetable = timetable.copy(rotation = RotationScheme.DayCycle(noDays))) } shouldBe ShareError.InvalidValue(path = "t.ro.sd")
        // Day keys must match the rotation.
        error { copy(timetable = timetable.copy(rotation = RotationScheme.DayCycle(DayCycle(length = 6, anchorDate = Fixture.date("2026-09-01"))))) } shouldBe ShareError.InvalidValue(path = "l[0].w")
        error { copy(lessons = lessons.with(0) { copy(day = DayKey.CycleDay(1)) }) } shouldBe ShareError.InvalidValue(path = "l[0].c")
        error {
            copy(timetable = timetable.copy(rotation = RotationScheme.DayCycle(DayCycle(length = 6, anchorDate = Fixture.date("2026-09-01"))))).run { copy(lessons = lessons.with(0) { copy(day = DayKey.CycleDay(7)) }) }
        } shouldBe ShareError.InvalidValue(path = "l[0].c")
        error {
            copy(timetable = timetable.copy(rotation = weekCycle(2))).run { copy(lessons = lessons.with(0) { copy(cycleWeeks = setOf(3)) }) }
        } shouldBe ShareError.InvalidValue(path = "l[0].cw")
        error { copy(lessons = lessons.with(0) { copy(cycleWeeks = setOf(7)) }) } shouldBe ShareError.InvalidValue(path = "l[0].cw")
        error { copy(lessons = lessons.with(0) { copy(slot = ShareLessonSlot.Period(key = 0, span = 0)) }) } shouldBe ShareError.InvalidValue(path = "l[0].n")
        error { copy(lessons = lessons.with(0) { copy(slot = ShareLessonSlot.Period(key = 0, span = 41)) }) } shouldBe ShareError.InvalidValue(path = "l[0].n")
        error { copy(bellSchedules = bellSchedules.with(0) { copy(periods = periods.with(1) { copy(key = -1) }) }) } shouldBe ShareError.InvalidValue(path = "b[0].p[1].k")
        error { copy(timetable = timetable.copy(timeStructure = ShareTimeStructure.FreeForm(defaultDurationMinutes = 0))) } shouldBe ShareError.InvalidValue(path = "t.ts.m")
        error { copy(timetable = timetable.copy(timeStructure = ShareTimeStructure.FreeForm(defaultDurationMinutes = 1440))) } shouldBe ShareError.InvalidValue(path = "t.ts.m")
        error {
            copy(includesTasks = true, tasks = listOf(ShareTask(title = "T", repeatRule = RepeatRule(frequency = RepeatFrequency.daily, interval = 0))))
        } shouldBe ShareError.InvalidValue(path = "k[0].rp.i")
        error { copy(subjects = subjects.with(0) { copy(symbol = SubjectSymbol.SystemImage("Function Key")) }) } shouldBe ShareError.InvalidValue(path = "s[0].si")
        error { copy(subjects = subjects.with(0) { copy(symbol = SubjectSymbol.Emoji("")) }) } shouldBe ShareError.InvalidValue(path = "s[0].se")
        error { copy(subjects = subjects.with(0) { copy(colorName = TextValue.Key("palette classic")) }) } shouldBe ShareError.InvalidValue(path = "s[0].ck")
        error { copy(timetable = timetable.copy(emoji = "")) } shouldBe ShareError.InvalidValue(path = "t.e")
        error { copy(lessons = lessons.with(0) { copy(lessonType = LessonType("lab work")) }) } shouldBe ShareError.InvalidValue(path = "l[0].ty")
        error { copy(lessons = lessons.with(0) { copy(lessonType = LessonType("a".repeat(41))) }) } shouldBe ShareError.InvalidValue(path = "l[0].ty")
        // Tasks without "Include tasks" cannot be encoded (the encoder would drop them), so check `validate()` only.
        var notIncluded = ShareFixture.minimalPayload()
        notIncluded = notIncluded.copy(tasks = listOf(ShareTask(title = "not included")))
        ShareFixture.errorValidating(notIncluded) shouldBe ShareError.InvalidValue(path = "k")
        failsWith(ShareError.InvalidValue(path = "k")) { ShareCodec.encode(notIncluded) }
        error(""""ts":{"d":0,"k":"b"}""", """"ts":{"d":0,"k":"b","w":{"05":0}}""") shouldBe ShareError.InvalidValue(path = "t.ts.w")
        error(""""ts":{"d":0,"k":"b"}""", """"ts":{"d":0,"k":"b","w":{"8":0}}""") shouldBe ShareError.InvalidValue(path = "t.ts.w")
    }

    @Test fun closedUnionsAndExclusiveKeyGroupsAreStrict() {
        val cases: List<Triple<String, String, String>> = listOf(
            Triple(""""w":1}""", """"w":1,"c":1}""", "l[0].w"),          // weekday and cycle day
            Triple(""""s":0,"w":1}""", """"s":0}""", "l[0].w"),           // neither
            Triple(""""p":0,"s":0""", """"p":0,"a":"08:00","s":0""", "l[0].p"),   // period and start
            Triple(""""p":0,"s":0""", """"s":0""", "l[0].p"),             // no slot
            Triple(""""w":1}""", """"w":1,"vt":[],"vr":{"a":"2026-01-01","z":"2026-01-02"}}""", "l[0].vt"),
            Triple(""""n":"Math"""", """"n":"Math","ck":"palette.classic.color.red","cl":"Red"""", "s[0].ck"),
            Triple(""""n":"Math"""", """"n":"Math","se":"x","si":"x"""", "s[0].se"),
            Triple(""""ts":{"d":0,"k":"b"}""", """"ts":{"d":0,"k":"x"}""", "t.ts.k"),
            Triple(""""dv":"grid"""", """"dv":"grid","ro":{"k":"q"}""", "t.ro.k"),
            Triple(""""dv":"grid"""", """"dv":"grid","ro":{"k":"w","n":2,"a":{"k":"zz"}}""", "t.ro.a.k"))
        for ((target, replacement, path) in cases) {
            expect(error(target, replacement) == ShareError.MalformedPayload(path = path), "${replacement}")
        }
        // A time without a due date; a closed enum value this version does not know.
        var payload = ShareFixture.minimalPayload()
        payload = payload.copy(includesTasks = true)
        payload = payload.copy(tasks = listOf(ShareTask(title = "T")))
        val json = ShareFixture.unvalidatedJSON(payload)
        ShareFixture.errorDecoding(ShareFixture.envelope(json = json.replace(""""n":"T"""", """"n":"T","dt":"08:00""""))) shouldBe ShareError.MalformedPayload(path = "k[0].dt")
        ShareFixture.errorDecoding(ShareFixture.envelope(json = json.replace(""""n":"T"""", """"n":"T","pr":"critical""""))) shouldBe ShareError.MalformedPayload(path = "k[0].pr")
        error(""""w":1}""", """"w":8}""") shouldBe ShareError.MalformedPayload(path = "l[0].w")
        error(""""c":"#E53935"""", """"c":"red"""") shouldBe ShareError.MalformedPayload(path = "s[0].c")
    }

    // MARK: Limits

    @Test fun countLimits() {
        val subject = ShareSubject(name = "S", color = ColorValue.black)
        error { copy(subjects = List(201) { subject }) } shouldBe ShareError.TooMany(ShareCollection.subjects, count = 201)
        error { copy(subjects = List(200) { subject }) } shouldBe null
        val lesson = ShareFixture.minimalPayload().lessons[0]
        error { copy(lessons = List(2001) { lesson }) } shouldBe ShareError.TooMany(ShareCollection.lessons, count = 2001)
        error { copy(lessons = List(2000) { lesson }) } shouldBe null
        val schedule = ShareFixture.minimalPayload().bellSchedules[0]
        error { copy(bellSchedules = List(21) { schedule }) } shouldBe ShareError.TooMany(ShareCollection.bellSchedules, count = 21)
        error {
            copy(bellSchedules = bellSchedules.with(0) { copy(periods = (0 until 41).map {
                SharePeriod(key = it, start = LocalTime.of(it * 20)!!, end = LocalTime.of(it * 20 + 15)!!)
            }) })
        } shouldBe ShareError.TooMany(ShareCollection.periods, count = 41)
        val term = ShareTerm(name = "T", range = LocalDateRange(day = Fixture.date("2026-09-01")))
        error { copy(terms = List(21) { term }) } shouldBe ShareError.TooMany(ShareCollection.terms, count = 21)
        val holiday = ShareBreak(name = "B", range = LocalDateRange(day = Fixture.date("2026-09-01")))
        error { copy(breaks = List(201) { holiday }) } shouldBe ShareError.TooMany(ShareCollection.breaks, count = 201)
        error {
            copy(includesTasks = true, tasks = List(1001) { ShareTask(title = "T") })
        } shouldBe ShareError.TooMany(ShareCollection.tasks, count = 1001)
        error {
            copy(includesTasks = true, exams = List(1001) { ShareExam(title = "E", date = Fixture.date("2026-10-01")) })
        } shouldBe ShareError.TooMany(ShareCollection.exams, count = 1001)
        error { copy(lessons = lessons.with(0) { copy(bringList = List(51) { "x" }) }) } shouldBe ShareError.TooMany(ShareCollection.bringList, count = 51)
        error { copy(lessons = lessons.with(0) { copy(bringList = List(50) { "x" }) }) } shouldBe null
        error {
            copy(includesTasks = true, tasks = listOf(ShareTask(title = "T", subtasks = List(51) { "s" })))
        } shouldBe ShareError.TooMany(ShareCollection.subtasks, count = 51)
        error {
            copy(includesTasks = true, exams = listOf(ShareExam(title = "E", date = Fixture.date("2026-10-01"), topics = List(51) { "t" })))
        } shouldBe ShareError.TooMany(ShareCollection.topics, count = 51)
    }

    // MARK: Hostile text

    @Test fun forbiddenCharactersInNamesAreRejected() {
        for (bad in listOf(
        "\u0000", "\u0007", "\u0008", "\u001B[31m", "\u007F", "\u0085", "\u009B", "\n", "\r", "\t", "\u2028", "\u2029",
        "\u202A", "\u202B", "\u202C", "\u202D", "\u202E", "\u2066", "\u2067", "\u2068", "\u2069",
        "\uFFF9", ShareFixture.scalar(0xFFFE), ShareFixture.scalar(0xFFFF), ShareFixture.scalar(0xFDD0),
        ShareFixture.scalar(0x1FFFE), ShareFixture.scalar(0x10FFFF))) forbiddenCharactersInNamesAreRejected(bad)
    }

    private fun forbiddenCharactersInNamesAreRejected(bad: String) {
        error { copy(subjects = subjects.with(0) { copy(name = "Math${bad}") }) } shouldBe ShareError.InvalidCharacters(path = "s[0].n")
        error { copy(timetable = timetable.copy(name = "${bad}evil")) } shouldBe ShareError.InvalidCharacters(path = "t.n")
        error { copy(lessons = lessons.with(0) { copy(bringList = listOf("ok", "x${bad}")) }) } shouldBe ShareError.InvalidCharacters(path = "l[0].br[1]")
    }

    @Test fun notesAllowLineBreaksAndTabsOnly() {
        error { copy(subjects = subjects.with(0) { copy(notes = "Line 1\nLine 2\tTabbed") }) } shouldBe null
        error { copy(subjects = subjects.with(0) { copy(notes = "Line 1\r\nLine 2") }) } shouldBe ShareError.InvalidCharacters(path = "s[0].no")
        error { copy(subjects = subjects.with(0) { copy(notes = "abc\u202Edef") }) } shouldBe ShareError.InvalidCharacters(path = "s[0].no")
        error { copy(subjects = subjects.with(0) { copy(notes = "abc\u0000") }) } shouldBe ShareError.InvalidCharacters(path = "s[0].no")
    }

    @Test fun overlongTextIsRejected() {
        val tenK = "A".repeat(10_000)
        error { copy(subjects = subjects.with(0) { copy(name = tenK) }) } shouldBe ShareError.StringTooLong(path = "s[0].n", length = 10_000)
        error { copy(subjects = subjects.with(0) { copy(name = "é".repeat(101)) }) } shouldBe ShareError.StringTooLong(path = "s[0].n", length = 101)
        error { copy(subjects = subjects.with(0) { copy(name = "é".repeat(100)) }) } shouldBe null
        // Length counts Unicode scalars: a decomposed "é" is 2.
        error { copy(subjects = subjects.with(0) { copy(name = "e\u0301".repeat(51)) }) } shouldBe ShareError.StringTooLong(path = "s[0].n", length = 102)
        // Zalgo: one grapheme with thousands of combining marks.
        (error { copy(subjects = subjects.with(0) { copy(name = "Z" + "\u0336".repeat(5000)) }) }) shouldBe ShareError.StringTooLong(path = "s[0].n", length = 5001)
        error { copy(subjects = subjects.with(0) { copy(notes = "n".repeat(4001)) }) } shouldBe ShareError.StringTooLong(path = "s[0].no", length = 4001)
        error { copy(subjects = subjects.with(0) { copy(notes = "n".repeat(4000)) }) } shouldBe null
        error { copy(lessons = lessons.with(0) { copy(bringList = listOf("b".repeat(101))) }) } shouldBe ShareError.StringTooLong(path = "l[0].br[0]", length = 101)
        error { copy(timetable = timetable.copy(emoji = "😀".repeat(17))) } shouldBe ShareError.StringTooLong(path = "t.e", length = 17)
    }

    @Test fun textIsDataAndNeverInterpreted() {
        val tricky = listOf("%@ %d %n %s %1\$@", "{{name}} \${HOME} \$(rm -rf /)", "<script>alert(1)</script>", "'; DROP TABLE subjects;--",
                      "palette.classic.color.red", "share.error.invalidLink", "not an override but text",
                      "👩‍🔬 Lab", "שלום עולם", "مرحبا", "\u200FRTL mark is fine")
        var payload = ShareFixture.minimalPayload()
        payload = payload.copy(subjects = tricky.map { ShareSubject(name = it, color = ColorValue.black, colorName = TextValue.Literal(it), defaultRoom = it, notes = it) })
        payload = payload.copy(lessons = payload.lessons.with(0) { copy(room = tricky[0]) })
        val decoded = ShareCodec.decode(ShareCodec.encode(payload).text)
        decoded shouldBe payload
        val (db, _) = ShareFixture.importIntoEmptyDatabase(decoded)
        db.subjects.map { it.name } shouldBe tricky
        db.subjects.map { it.colorName } shouldBe tricky.map { TextValue.Literal(it) } // a literal that looks like a key stays literal
        db.lessons[0].room shouldBe tricky[0]
    }

    // MARK: Open vocabularies and warnings

    @Test fun unknownOpenVocabularyValuesArePreserved() {
        var payload = ShareFixture.minimalPayload()
        payload = payload.copy(timetable = payload.timetable.copy(defaultView = TimetableViewKind("kanban")))
        payload = payload.copy(timetable = payload.timetable.copy(palettePackID = PalettePackID("neon")))
        payload = payload.copy(timetable = payload.timetable.copy(fieldVisibility = setOf(LessonField.room, LessonField("zoomLink"))))
        payload = payload.copy(bellSchedules = payload.bellSchedules.with(0) { copy(periods = periods.with(1) { copy(kind = PeriodKind("assembly")) }) })
        payload = payload.copy(lessons = payload.lessons.with(0) { copy(lessonType = LessonType("workshop")) })
        payload = payload.copy(lessons = payload.lessons + ShareLesson(subject = 0, day = DayKey.Weekday(Weekday.tuesday), slot = ShareLessonSlot.Period(key = 1, span = 1),
                                           lessonType = LessonType("workshop")))
        payload = payload.copy(breaks = listOf(ShareBreak(name = "Strike", range = LocalDateRange(day = Fixture.date("2026-11-17")), kind = BreakKind("strike"))))
        payload = payload.copy(includesTasks = true)
        payload = payload.copy(tasks = listOf(ShareTask(title = "T", kind = TaskKind("project"),
                                   repeatRule = RepeatRule(frequency = RepeatFrequency("yearly")))))
        payload = payload.copy(exams = listOf(ShareExam(title = "E", kind = ExamKind("viva"), date = Fixture.date("2027-01-20"))))
        val warnings = payload.validate()
        warnings shouldBe listOf(
            ShareWarning.UnknownValue(field = "lessonField", value = "zoomLink"), ShareWarning.UnknownValue(field = "timetableView", value = "kanban"),
            ShareWarning.UnknownValue(field = "palettePack", value = "neon"), ShareWarning.UnknownValue(field = "periodKind", value = "assembly"),
            ShareWarning.UnknownValue(field = "breakKind", value = "strike"), ShareWarning.UnknownValue(field = "lessonType", value = "workshop"),
            ShareWarning.UnknownValue(field = "taskKind", value = "project"), ShareWarning.UnknownValue(field = "repeatFrequency", value = "yearly"),
            ShareWarning.UnknownValue(field = "examKind", value = "viva")) // one warning per distinct value, in validation order
        val decoded = ShareCodec.decode(ShareCodec.encode(payload).text)
        decoded shouldBe payload
        val (db, _) = ShareFixture.importIntoEmptyDatabase(decoded)
        db.timetables[0].defaultView.rawValue shouldBe "kanban"
        db.bellSchedules[0].periods[1].kind.rawValue shouldBe "assembly"
        expect(db.lessons.all { it.lessonType?.rawValue == "workshop" })
        db.breaks[0].kind.rawValue shouldBe "strike"
        db.tasks[0].kind.rawValue shouldBe "project"
        db.tasks[0].repeatRule?.frequency?.rawValue shouldBe "yearly"
        db.exams[0].kind.rawValue shouldBe "viva"
    }

    @Test fun importWarnings() {
        var payload = ShareFixture.minimalPayload()
        payload = payload.copy(subjects = payload.subjects.with(0) { copy(colorName = TextValue.Key("palette.neon.color.glow")) })
        payload = payload.copy(bellSchedules = payload.bellSchedules.with(0) { copy(periods = periods.with(1) { copy(start = Fixture.time("08:30")) }) }) // overlaps period 0
        payload = payload.copy(lessons = payload.lessons + ShareLesson(subject = 0, day = DayKey.Weekday(Weekday.saturday), slot = ShareLessonSlot.Period(key = 1, span = 1)))
        payload = payload.copy(lessons = payload.lessons + ShareLesson(subject = 0, day = DayKey.Weekday(Weekday.sunday), slot = ShareLessonSlot.Period(key = 1, span = 1)))
        payload.validate() shouldBe listOf(ShareWarning.UnknownColorName(subjectIndex = 0), ShareWarning.OverlappingPeriods(scheduleIndex = 0),
                                            ShareWarning.LessonsOnDisabledDays(count = 2))
        val preview = ShareImport.preview(payload)
        preview.warnings.size shouldBe 3
        val (db, _) = ShareFixture.importIntoEmptyDatabase(payload)
        db.subjects[0].colorName shouldBe null // unknown palette key dropped, colour kept
        db.subjects[0].color shouldBe payload.subjects[0].color

        payload = payload.copy(lessons = emptyList())
        expect(payload.validate().contains(ShareWarning.NoLessons))
    }

    // MARK: Accepted payloads are valid databases

    @Test fun everyFixtureImportsAsAnErrorFreeDatabase() {
        for ((db, id) in listOf(Pair(ShareFixture.secondary(), ShareFixture.secondaryTimetableID),
                         Pair(ShareFixture.university(), ShareFixture.universityTimetableID),
                         Pair(Fixture.fullDatabase(), Fixture.fullDatabase().timetables[0].id),
                         Pair(Fixture.fullDatabase(), Fixture.fullDatabase().timetables[1].id))) {
            val payload = ShareFixture.payload(db, id, includeTasks = true)
            val (imported, _) = ShareFixture.importIntoEmptyDatabase(payload)
            val errors = imported.validate().filter { it.severity == ValidationIssue.Severity.error }
            expect(errors.isEmpty(), "${errors}")
        }
    }
}
