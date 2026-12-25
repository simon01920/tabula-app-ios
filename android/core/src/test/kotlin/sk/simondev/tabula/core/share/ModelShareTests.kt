package sk.simondev.tabula.core.share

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
import sk.simondev.tabula.core.model.OpenVocabularyDegradationTests.Companion.futureDatabase
import sk.simondev.tabula.core.theme.ColorValue
import java.util.Locale

// The share parts of the model suites: subject order, open vocabularies, absences, nesting. The codec itself is tested elsewhere.

private fun payload(db: TabulaDatabase, includeTasks: Boolean = false) =
    ShareExport.makePayload(db, db.timetables[0].id, includeTasks).payload

private fun unvalidatedJSON(payload: SharePayloadV1) = TabulaJSON.encodeToString(payload.wire())
private fun envelope(json: String) = "1." + Base64URL.encode(ShareDeflate.compress(json.toByteArray()))

private fun minimalPayload(sortIndex: Int? = null) = SharePayloadV1(
    ShareTimetable("Mini", timeStructure = ShareTimeStructure.FreeForm(45)), listOf(ShareSubject("Math", color = ColorValue.black, sortIndex = sortIndex)),
    lessons = listOf(ShareLesson(0, DayKey.Weekday(Weekday.monday), slot = ShareLessonSlot.Time(time("08:00"), time("08:45")))),
)

private fun imported(payload: SharePayloadV1) = ShareImport.materialize(payload, SequentialIDGenerator(0x1E_0000), TestClock(0xBEEFu), Fixture.now)
    .inserted(into = TabulaDatabase(settings = AppSettings.untouchedDefaults))

class SubjectOrderShareTests {
    private fun names(db: TabulaDatabase) = SubjectOrder.live(db, db.timetables[0].id, Locale.US).map { it.name }

    @Test fun exportWritesDenseRanksAndImportRestoresTheOrder() {
        // Gaps and a tie in the source: ranks are dense, the tie stays a tie, null stays absent.
        val base = Golden.database("secondary")
        val indices = listOf(10, 10, 30, null, 2, 50, 51, 52, 53, null)
        val db = base.copy(subjects = base.subjects.take(10).mapIndexed { index, subject -> subject.copy(sortIndex = indices[index]) })
            .let { cut -> cut.copy(lessons = cut.lessons.filter { lesson -> cut.subjects.any { it.id == lesson.subjectID } }) }
        val payload = payload(db)
        payload.subjects.associate { it.name to it.sortIndex } shouldBe
            db.subjects.map { it.name }.zip(listOf(1, 1, 2, null, 0, 3, 4, 5, 6, null)).toMap()
        names(imported(payload)) shouldBe names(db)
    }

    @Test fun secondaryFixtureKeepsItsManualOrderThroughALink() {
        val db = Golden.database("secondary").let { it.copy(subjects = it.subjects.mapIndexed { index, subject -> subject.copy(sortIndex = 20 - index) }) }
        val decoded = ShareCodec.decode(ShareExport.encode(db, db.timetables[0].id, includeTasks = false).first.text)
        names(imported(decoded)) shouldBe names(db)
        expect(names(db) != names(db).sorted(), "manual order, not alphabetical")
    }

    /** A payload written before the order key existed still imports; its subjects have no index. */
    @Test fun oldPayloadWithoutOrderImports() {
        val json = """{"b":[{"n":"Normal","p":[{"a":"08:00","k":0,"z":"08:45"},{"a":"08:55","k":1,"z":"09:40"}]}],""" +
            """"l":[{"p":0,"s":0,"w":1}],""" +
            """"s":[{"c":"#E53935","ck":"palette.classic.color.red","n":"Math","se":"➗"},{"c":"#1E88E5","n":"Art"}],""" +
            """"t":{"d":[1,2],"de":"comfortable","dv":"grid","n":"Mini","ts":{"d":0,"k":"b"}},"v":1}"""
        val db = imported(ShareCodec.decode(envelope(json)))
        db.subjects.map { it.sortIndex } shouldBe listOf(null, null)
        names(db) shouldBe listOf("Art", "Math")
    }

    @Test fun orderKeyIsOptionalAndOmittedWhenNil() {
        expect("\"o\":" !in unvalidatedJSON(minimalPayload()))
        expect("\"n\":\"Math\",\"o\":0" in unvalidatedJSON(minimalPayload(0)))
        ShareCodec.decode(ShareCodec.encode(minimalPayload(0)).text) shouldBe minimalPayload(0)
    }

    @Test fun orderOutsideTheSubjectLimitIsRejected() {
        for (value in listOf(-1, ShareLimits.maxSubjects, Int.MAX_VALUE)) {
            val bad = minimalPayload(value)
            expectThrows<ShareError.InvalidValue>(value) { bad.validate() }.path shouldBe "s[0].o"
            expectThrows<ShareError.InvalidValue>(value) { ShareCodec.decode(envelope(unvalidatedJSON(bad))) }.path shouldBe "s[0].o"
        }
        minimalPayload(ShareLimits.maxSubjects - 1).validate()
        // Not an integer: malformed.
        val text = unvalidatedJSON(minimalPayload()).replace("\"n\":\"Math\"", "\"n\":\"Math\",\"o\":\"first\"")
        expectThrows<ShareError.MalformedPayload> { ShareCodec.decode(envelope(text)) }.path shouldBe "s[0].o"
    }
}

class OpenVocabularyShareTests {
    @Test fun shareExportDropsWhatV1CannotExpress() {
        val future = futureDatabase()
        val result = ShareExport.makePayload(future.db, future.db.timetables[0].id, includeTasks = true)
        result.payload.lessons.size shouldBe future.db.lessons.count { it.timetableID == future.db.timetables[0].id } - 1 // unknown validity left out
        val title = future.db.tasks.first { it.id == future.taskID }.title
        result.payload.tasks.first { it.title == title }.due shouldBe null // an unknown due kind is shared as "no due date"
        // The unknown density is a valid vocabulary string: kept, and reported by the recipient's validation.
        result.payload.timetable.density shouldBe Density("spacious")
        expect(result.warnings.any { it is ShareWarning.ValuesDropped && it.count >= 2 })
        expect(ShareWarning.UnknownValue("density", "spacious") in result.payload.validate())
    }

    @Test fun validationAndShareReportTheUnknownPolicy() {
        val base = Fixture.fullDatabase()
        val anchor = WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy("schoolTerm"), 0)
        val db = base.copy(timetables = base.timetables.with(0) { copy(rotation = RotationScheme.WeekCycle(WeekCycle(2, anchor, listOf("A", "B")))) })
        val issue = db.validate().first { it.code == ValidationIssue.Code.unknownValue && it.field == "rotation.anchor.policy" }
        expect(issue.severity == ValidationIssue.Severity.info && issue.value == "schoolTerm" && db.isValid)
        val decoded = ShareCodec.decode(ShareCodec.encode(payload(db)).text)
        decoded.timetable.rotation shouldBe db.timetables[0].rotation
        expect(ShareWarning.UnknownValue("parityPolicy", "schoolTerm") in decoded.validate())
    }
}

class AbsenceShareTests {
    private val base = Fixture.fullDatabase()
    private val absence = Absence(Fixture.meta(), base.timetables[0].id, base.lessons[0].id, date("2026-10-05"), base.subjects[0].id)

    /** Absences, allowances and absence settings never leave the device through a share code. */
    @Test fun shareExcludesAbsences() {
        val db = base.copy(
            absences = listOf(absence), subjects = base.subjects.with(0) { withAbsenceAllowance(4, LessonType.seminar) },
            settings = base.settings.withAbsenceSettings(base.settings.absenceSettings),
        )
        payload(db, includeTasks = true) shouldBe payload(base, includeTasks = true)
        val inserted = imported(payload(db, includeTasks = true))
        expect(inserted.absences.isEmpty() && inserted.subjects.all { it.absenceAllowances == null })
    }

    /** A hostile share payload that carries absences and allowances: the keys are ignored, nothing is imported. */
    @Test fun hostileShareJSONCannotImportAbsences() {
        fun poisoned(value: JSONValue): JSONValue = when (value) {
            is JSONValue.Object -> JSONValue.Object(
                value.members.mapValues { poisoned(it.value) } + jsonObject(
                    "absenceAllowances" to mapOf("seminar" to -5, "" to 1_000_000), "absences" to listOf(absence), "absenceMode" to "overall",
                ).members,
            )
            is JSONValue.Array -> JSONValue.Array(value.items.map(::poisoned))
            else -> value
        }
        // The free-form timetable: every object of its payload takes unknown keys (a weekday map would not).
        val payload = ShareExport.makePayload(base, base.timetables[1].id, includeTasks = true).payload
        val decoded = ShareCodec.decode(envelope(TabulaJSON.encodeToString(poisoned(TabulaJSON.parse(ShareCodec.canonicalJSON(payload))))))
        decoded shouldBe payload
        val db = imported(decoded)
        expect(db.absences.isEmpty() && db.subjects.all { it.absenceAllowances == null } && db.settings.absenceMode == null)
    }
}

class ShareNestingTests {
    @Test fun deeperInputIsATypedErrorNotACrash() {
        for (depth in listOf(TabulaJSON.maxNestingDepth + 1, 600, 100_000)) onSmallStack {
            expectThrows<ShareError> { ShareCodec.decode(envelope("[".repeat(depth) + "]".repeat(depth))) }
        }
    }
}
