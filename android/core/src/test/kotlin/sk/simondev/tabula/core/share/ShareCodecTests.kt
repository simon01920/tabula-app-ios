package sk.simondev.tabula.core.share

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.ColorValue

/** Round trip, determinism, size budget, envelope. */
class ShareCodecTests {
    private val fixtures = listOf(
        ShareFixture.secondary() to ShareFixture.secondaryTimetableID, ShareFixture.university() to ShareFixture.universityTimetableID,
    )
    private val minimal = ShareFixture.minimalPayload()
    private val minimalJSON = ShareFixture.unvalidatedJSON(minimal)

    private fun errorOfJSON(json: String) = ShareFixture.errorDecoding(ShareFixture.envelope(json))
    private fun errorOfBytes(compressed: ByteArray) = ShareFixture.errorDecoding("1." + Base64URL.encode(compressed))
    private fun randomText(rng: TestRNG, length: Int): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        return String(CharArray(length) { alphabet[rng.below(alphabet.length)] })
    }

    // Round trip

    /** export → encode → decode == payload; materialize → export again == payload (same canonical JSON). */
    private fun assertRoundTrip(db: TabulaDatabase, id: EntityID<Timetable>, includeTasks: Boolean) {
        val exported = ShareExport.makePayload(db, id, includeTasks)
        exported.warnings shouldBe emptyList()
        val decoded = ShareCodec.decode(ShareCodec.encode(exported.payload).text)
        decoded shouldBe exported.payload
        val (imported, newID) = ShareFixture.importIntoEmptyDatabase(decoded)
        imported.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
        val reexported = ShareFixture.payload(imported, newID, includeTasks)
        reexported shouldBe exported.payload
        String(ShareCodec.canonicalJSON(reexported)) shouldBe String(ShareCodec.canonicalJSON(exported.payload))
    }

    @Test fun secondaryRoundTripsThroughEnvelopeAndDatabase() {
        for (tasks in listOf(false, true)) assertRoundTrip(ShareFixture.secondary(), ShareFixture.secondaryTimetableID, tasks)
    }

    @Test fun universityRoundTripsThroughEnvelopeAndDatabase() {
        for (tasks in listOf(false, true)) assertRoundTrip(ShareFixture.university(), ShareFixture.universityTimetableID, tasks)
    }

    @Test fun exportSelectsTheRightEntities() {
        val db = ShareFixture.secondary()
        val without = ShareFixture.payload(db, ShareFixture.secondaryTimetableID)
        without.subjects.size shouldBe 14
        without.bellSchedules.size shouldBe 2
        expect(without.bellSchedules.all { schedule -> schedule.periods.map { it.key } == (0 until 10).toList() })
        without.lessons.size shouldBe 32
        without.terms.size shouldBe 2
        without.breaks.size shouldBe 6
        expect(!without.includesTasks && without.tasks.isEmpty() && without.exams.isEmpty())

        val with = ShareFixture.payload(db, ShareFixture.secondaryTimetableID, includeTasks = true)
        expect(with.includesTasks)
        // The completed task and the completed exam are personal history and are not shared; the task without a
        // timetable is included because its subject belongs to the timetable.
        with.tasks.map { it.title } shouldBe listOf("Slohová práca – úvaha", "Pracovný zošit s. 42", "Slovíčka Unit 3")
        with.tasks[0].subtasks shouldBe listOf("Osnova", "Koncept")
        with.tasks[1].linkedLesson shouldBe ShareLessonLink(1, Fixture.date("2026-10-12"))
        with.exams.map { it.title } shouldBe listOf("Písomka – funkcie")
    }

    @Test fun exportSkipsDeletedEntitiesAndOtherTimetables() {
        var db = ShareFixture.secondary()
        val sjl = db.subjects[0].id // deleted below → its lessons are skipped
        val sjlLessons = db.lessons.count { it.subjectID == sjl }
        val otherID = EntityID.parse<Timetable>("07E40000-0000-4000-8000-000000000001")!!
        db = db.copy(
            subjects = db.subjects.with(0) { copy(meta = meta.copy(isDeleted = true)) } +
                Subject(EntityID.parse("07E40000-0000-4000-8000-000000000002")!!, Fixture.meta(), otherID, "Elsewhere", color = ColorValue.black),
            lessons = db.lessons.with(5) { copy(meta = meta.copy(isDeleted = true)) },
            timetables = db.timetables + db.timetables[0].copy(id = otherID),
        )
        val result = ShareExport.makePayload(db, ShareFixture.secondaryTimetableID, includeTasks = false)
        result.payload.subjects.size shouldBe 13
        expect(result.payload.subjects.none { it.name == "Elsewhere" })
        val deletedIsSJL = db.lessons[5].subjectID == sjl
        result.payload.lessons.size shouldBe 32 - sjlLessons - (if (deletedIsSJL) 0 else 1)
        result.warnings shouldBe listOf(ShareWarning.SkippedLessons(sjlLessons - (if (deletedIsSJL) 1 else 0)))
        db = db.copy(timetables = db.timetables.with(0) { copy(meta = meta.copy(isDeleted = true)) })
        failsWith(ShareError.TimetableNotFound) { ShareExport.makePayload(db, ShareFixture.secondaryTimetableID, includeTasks = false) }
    }

    // Determinism

    @Test fun permutedDatabasesProduceByteIdenticalEnvelopes() {
        for ((db, id) in fixtures) {
            val reference = ShareExport.encode(db, id, includeTasks = true).first
            val rng = TestRNG(42)
            repeat(10) {
                val shuffled = db.copy(
                    subjects = db.subjects.shuffled(rng), lessons = db.lessons.shuffled(rng),
                    bellSchedules = db.bellSchedules.shuffled(rng).map { it.copy(periods = it.periods.shuffled(rng)) },
                    terms = db.terms.shuffled(rng), breaks = db.breaks.shuffled(rng),
                    tasks = db.tasks.shuffled(rng).map { it.copy(subtasks = it.subtasks.shuffled(rng)) }, exams = db.exams.shuffled(rng),
                )
                ShareExport.encode(shuffled, id, includeTasks = true).first shouldBe reference
            }
        }
    }

    @Test fun encodingIsStableAcrossRepeatedCalls() {
        val payload = ShareFixture.payload(ShareFixture.university(), ShareFixture.universityTimetableID, includeTasks = true)
        val first = ShareCodec.encode(payload)
        repeat(5) { ShareCodec.encode(payload) shouldBe first }
        // decode → encode reproduces the same envelope (canonical input).
        ShareCodec.encode(ShareCodec.decode(first.text)) shouldBe first
    }

    /** Golden wire format of a small payload. A change here is a wire-format change (see SHARE_FORMAT.md §10). */
    @Test fun goldenCanonicalJSON() {
        fun range(start: String, end: String) = LocalDateRange(Fixture.date(start), Fixture.date(end))
        val tuesday = DayKey.Weekday(Weekday.tuesday)
        val payload = minimal.copy(
            timetable = minimal.timetable.copy(
                rotation = RotationScheme.WeekCycle(WeekCycle(2, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 1), listOf("A", "B"))),
                fieldVisibility = setOf(LessonField.teacher, LessonField.room),
            ),
            subjects = minimal.subjects.with(0) {
                copy(colorName = TextValue.Key("palette.classic.color.red"), symbol = SubjectSymbol.Emoji("➗"))
            },
            terms = listOf(ShareTerm("Winter", range("2026-09-01", "2027-01-31"))),
            breaks = listOf(ShareBreak("Xmas", range("2026-12-23", "2027-01-07"), BreakKind.vacation)),
            lessons = minimal.lessons + listOf(
                ShareLesson(
                    0, tuesday, setOf(2), ShareLessonSlot.Period(1, 2), ShareValidity.Terms(setOf(0)), room = "101", bringList = listOf("Ruler"),
                ),
                ShareLesson(
                    0, tuesday, slot = ShareLessonSlot.Time(Fixture.time("12:00"), Fixture.time("12:45")),
                    validity = ShareValidity.Range(range("2026-09-01", "2026-12-31")),
                ),
            ),
            includesTasks = true,
            tasks = listOf(ShareTask(
                "HW", subject = 0, due = TaskDue.DateTime(Fixture.date("2026-10-08"), Fixture.time("08:00")),
                linkedLesson = ShareLessonLink(0, Fixture.date("2026-10-05")), priority = TaskPriority.high,
                repeatRule = RepeatRule(RepeatFrequency.weekly, weekdays = setOf(Weekday.wednesday, Weekday.monday)), subtasks = listOf("Read"),
            )),
            exams = listOf(ShareExam(
                "Test", ExamKind.quiz, 0, Fixture.date("2026-10-20"), Fixture.time("08:00"), Fixture.time("08:45"), topics = listOf("Fractions"),
            )),
        )
        String(ShareCodec.canonicalJSON(payload)) shouldBe
            """{"b":[{"n":"Normal","p":[{"a":"08:00","k":0,"z":"08:45"},{"a":"08:55","k":1,"z":"09:40"}]}],""" +
            """"h":[{"a":"2026-12-23","n":"Xmas","t":"vacation","z":"2027-01-07"}],""" +
            """"k":[{"dd":"2026-10-08","dt":"08:00","ll":{"d":"2026-10-05","l":0},"n":"HW","pr":"high","rp":{"f":"weekly","w":[1,3]},"s":0,"st":["Read"]}],""" +
            """"l":[{"p":0,"s":0,"w":1},{"br":["Ruler"],"cw":[2],"n":2,"p":1,"r":"101","s":0,"vt":[0],"w":2},""" +
            """{"a":"12:00","s":0,"vr":{"a":"2026-09-01","z":"2026-12-31"},"w":2,"z":"12:45"}],""" +
            """"r":[{"a":"2026-09-01","n":"Winter","z":"2027-01-31"}],""" +
            """"s":[{"c":"#E53935","ck":"palette.classic.color.red","n":"Math","se":"➗"}],""" +
            """"t":{"d":[1,2],"de":"comfortable","dv":"grid","fv":["room","teacher"],"n":"Mini",""" +
            """"ro":{"a":{"k":"iso","o":1,"p":"strict"},"k":"w","lb":["A","B"],"n":2},"ts":{"d":0,"k":"b"}},""" +
            """"v":1,""" +
            """"x":[{"a":"08:00","d":"2026-10-20","n":"Test","s":0,"t":"quiz","tp":["Fractions"],"z":"08:45"}]}"""
        ShareCodec.decode(ShareCodec.encode(payload).text) shouldBe payload
    }

    // Size budget

    @Test fun sizeBudgetRoutesSecondaryInlineAndUniversityToShortCode() {
        for ((index, fixture) in fixtures.withIndex()) for (tasks in listOf(false, true)) {
            val envelope = ShareExport.encode(fixture.first, fixture.second, tasks).first
            val link = ShareLink.Inline(envelope.text).urlString()
            println("SHARE-SIZE $index tasks=$tasks: json=${envelope.jsonByteCount} B, deflate=${envelope.compressedByteCount} B, link=${link.length}")
            envelope.route shouldBe if (index == 0) ShareRoute.inline else ShareRoute.shortCode
            expect(envelope.text.length <= ShareLimits.maxEnvelopeBytes)
            // An inline link must fit a QR code at error-correction level L (2953 bytes in byte mode).
            if (envelope.route == ShareRoute.inline) expect(link.length <= 2953)
        }
    }

    @Test fun inlineRouteBoundaryIsInclusive() {
        // Find payloads just below/above the 2048-byte boundary by growing incompressible notes.
        val rng = TestRNG(7)
        val routes = (2000..3600 step 16).map { length ->
            val envelope = ShareCodec.encode(minimal.copy(subjects = minimal.subjects.with(0) { copy(notes = randomText(rng, length)) }))
            envelope.route shouldBe
                if (envelope.compressedByteCount <= ShareLimits.inlineCompressedBytes) ShareRoute.inline else ShareRoute.shortCode
            envelope.route
        }
        routes.toSet() shouldBe ShareRoute.entries.toSet()
    }

    @Test fun oversizedPayloadIsRefusedOnExport() {
        // Maximal counts with incompressible notes exceed the 64 KB envelope.
        val rng = TestRNG(99)
        val payload = minimal.copy(
            subjects = List(ShareLimits.maxSubjects) { ShareSubject("S$it", color = ColorValue.black, notes = randomText(rng, 1000)) },
        )
        val error = expectThrows<ShareError.EnvelopeTooLarge> { ShareCodec.encode(payload) }
        expect(error.byteCount > ShareLimits.maxEnvelopeBytes)
        error.text.key shouldBe "share.error.tooLarge"
    }

    // Envelope versions and transport errors

    @Test fun envelopePrefixes() {
        val body = ShareCodec.encode(minimal).text.drop(2)
        ShareCodec.decode("1.$body") shouldBe minimal
        val cases = mapOf(
            "2.$body" to ShareError.NewerVersion(2), "17.$body" to ShareError.NewerVersion(17), "999.$body" to ShareError.NewerVersion(999),
            "0.$body" to ShareError.UnsupportedVersion, "01.$body" to ShareError.UnsupportedVersion,
            "1000.$body" to ShareError.UnsupportedVersion, "v1.$body" to ShareError.UnsupportedVersion, ".$body" to ShareError.UnsupportedVersion,
            "-1.$body" to ShareError.UnsupportedVersion, "１.$body" to ShareError.UnsupportedVersion, // fullwidth digit
            "" to ShareError.MalformedEnvelope, "1." to ShareError.MalformedEnvelope, body to ShareError.MalformedEnvelope, // no prefix at all
            "1.$body=" to ShareError.InvalidBase64, "1.$body " to ShareError.InvalidBase64, "1.A" to ShareError.InvalidBase64,
            "1.Zh" to ShareError.InvalidBase64, // non-canonical trailing bits
            "1.$body.x" to ShareError.InvalidBase64,
            "1." + "A".repeat(ShareLimits.maxEnvelopeBytes) to ShareError.EnvelopeTooLarge(ShareLimits.maxEnvelopeBytes + 2),
        )
        for ((envelope, error) in cases) expect(ShareFixture.errorDecoding(envelope) == error, envelope.take(40))
    }

    @Test fun payloadVersions() {
        errorOfJSON(minimalJSON) shouldBe null
        errorOfJSON(minimalJSON.replace("\"v\":1", "\"v\":2")) shouldBe ShareError.NewerVersion(2)
        // A newer payload is reported as newer even if the rest of its shape is unknown.
        errorOfJSON("""{"v":3,"data":[1,2,3]}""") shouldBe ShareError.NewerVersion(3)
        errorOfJSON("""{"v":0,"t":{}}""") shouldBe ShareError.UnsupportedVersion
        errorOfJSON("""{"v":-1}""") shouldBe ShareError.UnsupportedVersion
        errorOfJSON("""{"v":"1"}""") shouldBe ShareError.MalformedPayload("v")
        errorOfJSON("""{"t":{}}""") shouldBe ShareError.MalformedPayload("v")
        for (text in listOf("[]", "1", "null", "\"v\"", "{", "", "{\"v\":1", "{\"v\":1}}", """{"v":1.5}""", """{"v":1e30}""")) {
            expect(errorOfJSON(text) is ShareError.MalformedPayload, text)
        }
        ShareError.NewerVersion(2).text shouldBe LocalizedText("share.error.newerVersion")
    }

    @Test fun unknownKeysAreIgnoredWithinVersionOne() {
        ShareCodec.decode(ShareFixture.envelope(minimalJSON.replace("\"v\":1", "\"v\":1,\"zz\":{\"future\":true}"))) shouldBe minimal
    }

    @Test fun zipBombIsStoppedAtTheLimit() {
        // 4 MB of spaces compress to a few KB; inflating stops after 1 MB.
        val envelope = ShareFixture.envelope(" ".repeat(4 * 1_048_576))
        expect(envelope.length < 10_000)
        ShareFixture.errorDecoding(envelope) shouldBe ShareError.DecompressedTooLarge
        // Exactly at the limit is accepted (valid JSON padded with whitespace); one byte more is not.
        val padded = minimalJSON + " ".repeat(ShareLimits.maxJSONBytes - minimalJSON.toByteArray().size)
        ShareCodec.decode(ShareFixture.envelope(padded)) shouldBe minimal
        errorOfJSON("$padded ") shouldBe ShareError.DecompressedTooLarge
    }

    @Test fun corruptOrTruncatedStreamsFail() {
        val compressed = ShareDeflate.compress(minimalJSON.toByteArray())
        for (cut in listOf(1, 2, compressed.size / 2, compressed.size - 1)) {
            expect(errorOfBytes(compressed.copyOf(cut)) == ShareError.DecompressionFailed, "cut $cut")
        }
        errorOfBytes(compressed + 0) shouldBe ShareError.DecompressionFailed
        errorOfBytes(compressed + compressed) shouldBe ShareError.DecompressionFailed
        // A stored block header with a wrong length complement.
        errorOfBytes(byteArrayOf(1, 5, 0, 0, 0)) shouldBe ShareError.DecompressionFailed
        // Reserved block type 3.
        errorOfBytes(byteArrayOf(7, 0)) shouldBe ShareError.DecompressionFailed
    }

    @Test fun invalidUTF8IsRejected() {
        val prefix = """{"v":1,"t":{"n":"""".toByteArray()
        val suffix = """","d":[1],"ts":{"k":"f","m":45},"dv":"grid","de":"compact"}}""".toByteArray()
        ShareCodec.decode(ShareFixture.envelope(prefix + "Škola".toByteArray() + suffix)).timetable.name shouldBe "Škola"
        val bad = listOf(
            intArrayOf(0x80), intArrayOf(0xC3), intArrayOf(0xC0, 0xAF), intArrayOf(0xE0, 0x80, 0xAF), intArrayOf(0xED, 0xA0, 0x80),
            intArrayOf(0xF5, 0x80, 0x80, 0x80), intArrayOf(0xF4, 0x90, 0x80, 0x80), intArrayOf(0xFF), intArrayOf(0xC3, 0x28),
        )
        for (values in bad) {
            val bytes = ByteArray(values.size) { values[it].toByte() }
            expect(ShareFixture.errorDecoding(ShareFixture.envelope(prefix + bytes + suffix)) == ShareError.InvalidUTF8, values.toList())
        }
    }

    @Test fun deepNestingIsRejectedBeforeDecoding() {
        errorOfJSON("[".repeat(100_000) + "]".repeat(100_000)) shouldBe ShareError.MalformedPayload("")
        errorOfJSON("{\"v\":1,\"zz\":" + "{\"a\":".repeat(20) + "1" + "}".repeat(21)) shouldBe ShareError.MalformedPayload("")
        // Brackets inside strings do not count.
        ShareCodec.nestingDepth("""{"a":"[[[[[[[[[[[[[[[[[[[[[[\"]]"}""".toByteArray(), limit = 16) shouldBe 1
    }

    @Test fun errorsMapToLocalizationKeys() {
        ShareError.InvalidBase64.text.key shouldBe "share.error.damaged"
        ShareError.MalformedPayload("x").text.key shouldBe "share.error.damaged"
        ShareError.UnsupportedVersion.text.key shouldBe "share.error.unsupportedVersion"
        ShareError.DecompressedTooLarge.text.key shouldBe "share.error.tooLarge"
        ShareError.DanglingReference("l[0].s").text.key shouldBe "share.error.invalidContent"
        ShareError.TooMany(ShareCollection.lessons, 2001).text shouldBe
            LocalizedText("share.error.tooMany.lessons", listOf(LocalizedArgument.Integer(2000)))
        ShareError.TooMany(ShareCollection.bringList, 51).text.key shouldBe "share.error.invalidContent"
        ShareError.IdCollision.text.key shouldBe "share.error.failed"
        ShareWarning.LessonsOnDisabledDays(3).message shouldBe
            LocalizedText("share.warning.lessonsOnDisabledDays", listOf(LocalizedArgument.Integer(3)))
        ShareError.allL10nKeys.toSet().size shouldBe ShareError.allL10nKeys.size
        ShareWarning.allL10nKeys.toSet().size shouldBe ShareWarning.allL10nKeys.size
    }
}
