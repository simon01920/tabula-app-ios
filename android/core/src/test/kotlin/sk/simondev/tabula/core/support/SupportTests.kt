package sk.simondev.tabula.core.support

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.utc
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.time.Instant

class JSONValueTests {
    private fun decode(json: String) = Fixture.decode(Decode.value, json)

    @Test fun decodesEveryKindWithoutConfusingBoolsAndNumbers() {
        decode("null") shouldBe JSONValue.Null
        decode("true") shouldBe JSONValue.Bool(true)
        decode("false") shouldBe JSONValue.Bool(false)
        decode("1") shouldBe JSONValue.Integer(1)
        decode("0") shouldBe JSONValue.Integer(0)
        decode("-42") shouldBe JSONValue.Integer(-42)
        decode("1.5") shouldBe JSONValue.Real(1.5)
        decode("9007199254740993") shouldBe JSONValue.Integer(9_007_199_254_740_993)
        decode("\"x\"") shouldBe JSONValue.Text("x")
        decode("[1,\"a\",null]") shouldBe JSONValue.Array(listOf(JSONValue.Integer(1), JSONValue.Text("a"), JSONValue.Null))
        decode("""{"b":{"c":[]},"a":true}""") shouldBe jsonObject("a" to true, "b" to jsonObject("c" to emptyList<Int>()))
    }

    @Test fun encodesCanonically() {
        val value = jsonObject("z" to 1, "a" to listOf(0.25, false, JSONValue.Null), "m" to "é/ü")
        Fixture.json(value) shouldBe """{"a":[0.25,false,null],"m":"é/ü","z":1}"""
        Fixture.roundTrip(Decode.value, value) shouldBe value
    }

    @Test fun bridgesTypedValues() {
        val range = LocalDateRange(date("2026-09-01"), date("2026-09-30"))
        val tree = range.toJSON()
        tree shouldBe jsonObject("start" to "2026-09-01", "end" to "2026-09-30")
        tree["start"]?.stringValue shouldBe "2026-09-01"
        tree["missing"] shouldBe null
        JSONValue.Text("x")["a"] shouldBe null
        tree.decoded(LocalDateRange) shouldBe range
    }

    /** Expected values printed by Foundation's `JSONEncoder` (swift-foundation 6.4). */
    @Test fun writesNumbersKeysAndEscapesLikeFoundation() {
        for ((value, text) in listOf(
            1.0 to "1", -0.0 to "-0", 0.1 to "0.1", 1e15 to "1000000000000000", 1e16 to "1e+16", 9007199254740992.0 to "9007199254740992",
            9007199254740994.0 to "9.007199254740994e+15", 1e-4 to "0.0001", 1e-5 to "1e-05", 1.5e-5 to "1.5e-05", 1e100 to "1e+100",
            1.5e300 to "1.5e+300", 5e-324 to "5e-324", 123456.789 to "123456.789", 2e23 to "2e+23", 5.684341886080802e-14 to "5.684341886080802e-14",
            Double.MAX_VALUE to "1.7976931348623157e+308", 9.5367431640625e-07 to "9.5367431640625e-07", -1.5e-10 to "-1.5e-10",
            1.8446744073709552e19 to "1.8446744073709552e+19",
        )) TabulaJSON.number(value) shouldBe text
        expectThrows<EncodingError> { TabulaJSON.number(Double.NaN) }
        val keys = listOf("", "B", "C", "Z", "_", "a", "a10", "a2", "e\u0301x", "z", "é", "\uFFFD", "😀")
        Fixture.json(keys.shuffled(TestRNG(1)).associateWith { 1 }) shouldBe keys.joinToString(",", "{", "}") { "\"$it\":1" }
        Fixture.json("\u0000\b\t\n\u000b\u000c\r\u001f \"\\/\u007f\u2028") shouldBe
            "\"\\u0000\\b\\t\\n\\u000b\\f\\r\\u001f \\\"\\\\/\u007f\u2028\""
        TabulaJSON.encodeToString(jsonObject("a" to emptyList<Int>(), "b" to jsonObject(), "c" to listOf(1, 2)), pretty = true) shouldBe
            "{\n  \"a\" : [\n\n  ],\n  \"b\" : {\n\n  },\n  \"c\" : [\n    1,\n    2\n  ]\n}"
    }

    /** What Foundation's `JSONDecoder` accepts and refuses (probed with swift-foundation 6.4). */
    @Test fun readsLikeFoundation() {
        for ((json, value) in listOf(
            "1.0" to JSONValue.Integer(1), "-0" to JSONValue.Integer(0), "-0.0" to JSONValue.Integer(0), "1e3" to JSONValue.Integer(1000),
            "1e19" to JSONValue.Real(1e19), "9223372036854775807" to JSONValue.Integer(Long.MAX_VALUE),
            "9223372036854775808" to JSONValue.Real(9.223372036854776e18), "9007199254740993.0" to JSONValue.Integer(9_007_199_254_740_993),
            "1e-400" to JSONValue.Integer(0), "\"\\ud83d\\ude00\"" to JSONValue.Text("😀"), "\"\\u0000\"" to JSONValue.Text("\u0000"),
            "[1,]" to jsonOf(listOf(1)), "{\"a\":1,}" to jsonObject("a" to 1), "{\"a\":1,\"a\":2}" to jsonObject("a" to 1),
            " 1 " to JSONValue.Integer(1), "\uFEFF1" to JSONValue.Integer(1),
        )) decode(json) shouldBe value
        for (bad in listOf("01", "1.", "1e309", "-", "\"\\ud800\"", "\"\\udc00\"", "\"a\tb\"", "[1] x", "\"\\x\"", "+1", ".5", "", "[1", "nul")) {
            expectThrows<DecodingError>(bad) { decode(bad) }
        }
        expectThrows<DecodingError> { TabulaJSON.parse(byteArrayOf(0x22, 0xC3.toByte(), 0x22)) } // invalid UTF-8
        Fixture.decode(Decode.int, "1e3") shouldBe 1000
        for (bad in listOf("1.5", "true", "\"1\"", "2147483648")) expectThrows<DecodingError>(bad) { Fixture.decode(Decode.int, bad) }
    }
}

class TabulaJSONTests {
    private data class Sample(val b: Instant, val a: String) : JSONEncodable {
        override fun toJSON() = jsonObject("b" to b, "a" to a)

        companion object : JSONDecodable<Sample> {
            override fun fromJSON(json: JSONValue) = Sample(json.need("b", Decode.instant), json.need("a", Decode.string))
        }
    }

    @Test fun sortedKeysUnescapedSlashesIntegerMillis() {
        val sample = Sample(Instant.ofEpochMilli(1_759_742_400_123), "https://x/y")
        Fixture.json(sample) shouldBe """{"a":"https://x/y","b":1759742400123}"""
        expect("\n" in TabulaJSON.encodeToString(sample, pretty = true))
    }

    @Test fun dateDecodingAcceptsFractionalMillisAndRounds() {
        val decoded = Fixture.decode(Sample, """{"a":"","b":1759742400123.6}""")
        TabulaJSON.milliseconds(decoded.b) shouldBe 1_759_742_400_124
        Fixture.json(decoded) shouldBe """{"a":"","b":1759742400124}"""
    }

    @Test fun millisecondRoundTripIsStable() {
        val rng = TestRNG(42)
        val budget = FailureBudget()
        repeat(2_000) {
            val millis = rng.nextLong(-2_000_000_000_000, 32_503_680_000_001) // ≈ 1906…3000
            if (TabulaJSON.milliseconds(TabulaJSON.date(millis)) != millis) budget.record("millis $millis drifted")
            val json = "{\"a\":\"\",\"b\":$millis}"
            if (Fixture.json(Fixture.decode(Sample, json)) != json) budget.record(json)
        }
        budget.verify()
        // Sub-millisecond instants round to the nearest, ties away from zero, as Swift's `rounded()`.
        for ((nanos, millis) in listOf(499_999L to 0L, 500_000L to 1L, -499_999L to 0L, -500_000L to -1L, -1_500_000L to -2L)) {
            TabulaJSON.milliseconds(Instant.EPOCH.plusNanos(nanos)) shouldBe millis
        }
    }
}

class IDGeneratorTests {
    @Test fun sequentialIsDeterministicAndFormatted() {
        val a = SequentialIDGenerator()
        a.nextUUID().uuidString shouldBe "00000000-0000-4000-8000-000000000001"
        a.nextUUID().uuidString shouldBe "00000000-0000-4000-8000-000000000002"
        SequentialIDGenerator().nextUUID().uuidString shouldBe "00000000-0000-4000-8000-000000000001"
        val namespaced = SequentialIDGenerator(namespace = 0xABCD, start = 0xFFFF)
        namespaced.nextUUID().uuidString shouldBe "0000ABCD-0000-4000-8000-00000000FFFF"
        namespaced.counter shouldBe 0x10000
        SequentialIDGenerator(namespace = 0xFFFF_FFFF, start = SequentialIDGenerator.maxCounter).nextUUID().uuidString shouldBe
            "FFFFFFFF-0000-4000-8000-FFFFFFFFFFFF"
    }

    @Test fun typedIDsAndNamespacesDoNotCollide() {
        val a = SequentialIDGenerator(namespace = 1)
        val b = SequentialIDGenerator(namespace = 2)
        val lessonID: EntityID<Lesson> = a.next()
        val subjectID = a.next<Subject>()
        expect(lessonID.uuid != subjectID.uuid)
        val first = List(100) { a.nextUUID() }.toSet()
        val second = List(100) { b.nextUUID() }.toSet()
        expect(first.size == 100 && (first intersect second).isEmpty())
    }

    @Test fun systemGeneratorProducesDistinctV4UUIDs() {
        val generator = SystemIDGenerator()
        val ids = List(1_000) { generator.nextUUID() }
        ids.toSet().size shouldBe 1_000
        expect(ids.all { it.uuidString[14] == '4' })
    }
}

class LocalizedTextTests {
    @Test fun jsonShapeAndRoundTrip() {
        val text = LocalizedText(
            "validation.danglingReference",
            listOf(
                LocalizedArgument.Localized(LocalizedText("entityType.lesson")), LocalizedArgument.Text("subjectID"), LocalizedArgument.Integer(3),
                LocalizedArgument.Date(date("2026-10-06")), LocalizedArgument.Time(time("08:00")),
            ),
        )
        Fixture.roundTrip(LocalizedText, text) shouldBe text
        Fixture.json(LocalizedText("k", listOf(LocalizedArgument.Integer(2)))) shouldBe """{"args":[{"kind":"integer","value":2}],"key":"k"}"""
        expect(text.toString().startsWith("validation.danglingReference(entityType.lesson, \"subjectID\", 3"))
    }

    @Test fun textValueShape() {
        Fixture.json(TextValue.Key("palette.classic.color.red")) shouldBe """{"kind":"key","value":"palette.classic.color.red"}"""
        Fixture.json(TextValue.Literal("Brick")) shouldBe """{"kind":"literal","value":"Brick"}"""
        Fixture.roundTrip(TextValue, TextValue.Literal("Brick")) shouldBe TextValue.Literal("Brick")
        expectThrows<DecodingError> { Fixture.decode(TextValue, """{"kind":"emoji","value":"x"}""") }
    }
}

class OpenVocabularyTests {
    @Test fun unknownValuesRoundTrip() {
        val type = Fixture.decode(LessonType, "\"colloquium\"")
        expect(!type.isKnown && type.rawValue == "colloquium")
        Fixture.json(type) shouldBe "\"colloquium\""
        expect(LessonType.lecture.isKnown)
        Fixture.decode(Decode.list(PeriodKind), """["break","assembly"]""") shouldBe listOf(PeriodKind.breakTime, PeriodKind("assembly"))
    }

    @Test fun knownValuesAreUniquePerVocabulary() {
        for (type in listOf(
            LessonType, LessonField, TimetableViewKind, PeriodKind, BreakKind, TaskKind, ExamKind, AttachmentKind, ReminderTarget, RepeatFrequency,
            PalettePackID, Density, UserProfile, HourCycle, GridLayoutStyle, Appearance, DeliveryTier, AbsenceMode, ISOWeekParityPolicy,
        )) expect(type.knownValues.isNotEmpty() && type.knownValues.toSet().size == type.knownValues.size && type.knownValues.all { it.isKnown })
        PeriodKind.breakTime.rawValue shouldBe "break"
        ExamKind.final.rawValue shouldBe "final"
    }

    @Test fun orderingIsByRawValue() {
        listOf(LessonField.teacher, LessonField.room, LessonField.bringList).sorted() shouldBe
            listOf(LessonField.bringList, LessonField.room, LessonField.teacher)
        expect(TaskPriority.low < TaskPriority.normal && TaskPriority.high < TaskPriority.urgent)
        expect(DeliveryTier.standard < DeliveryTier.timeSensitive && DeliveryTier.timeSensitive < DeliveryTier.alarm)
        listOf("😀", "\uFFFD", "z", "é").sortedByScalars() shouldBe listOf("z", "é", "\uFFFD", "😀")
    }
}
