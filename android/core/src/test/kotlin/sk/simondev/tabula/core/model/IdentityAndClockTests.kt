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
import java.util.UUID

class EntityIDTests {
    @Test fun codesAsPlainUUIDString() {
        val id = EntityID.parse<Lesson>("0000ABCD-0000-4000-8000-000000000001")!!
        json(id) shouldBe "\"0000ABCD-0000-4000-8000-000000000001\""
        Fixture.decode(EntityID.json<Lesson>(), "\"0000abcd-0000-4000-8000-000000000001\"") shouldBe id
        expectThrows<DecodingError> { Fixture.decode(EntityID.json<Lesson>(), "\"not-a-uuid\"") }
        for (bad in listOf("nope", "1-1-1-1-1", "{0000ABCD-0000-4000-8000-000000000001}", "0000ABCD-0000-4000-8000-00000000000G")) {
            EntityID.parse<Lesson>(bad) shouldBe null
        }
        id.toString() shouldBe id.uuidString
        id.retyped<Subject>().uuid shouldBe id.uuid
    }

    @Test fun orderingIsUUIDByteOrder() {
        val rng = TestRNG(7)
        val ids = List(200) { EntityID<Lesson>(UUID(rng.nextLong(), rng.nextLong())) }
        ids.sorted().map { it.uuidString } shouldBe ids.map { it.uuidString }.sorted()
    }
}

class HLCTimestampTests {
    @Test fun fixedWidthStringForm() {
        val ts = HLCTimestamp(1_791_273_600_000, 3u, 0xCAFE_BABEu)
        ts.stringValue shouldBe "001791273600000-0000000003-00000000cafebabe"
        ts.stringValue.length shouldBe HLCTimestamp.stringLength
        HLCTimestamp.parse(ts.stringValue) shouldBe ts
        json(ts) shouldBe "\"001791273600000-0000000003-00000000cafebabe\""
        roundTrip(HLCTimestamp, ts) shouldBe ts
        val max = HLCTimestamp(HLCTimestamp.maxPhysicalMillis, UInt.MAX_VALUE, ULong.MAX_VALUE)
        max.stringValue shouldBe "999999999999999-4294967295-ffffffffffffffff"
        HLCTimestamp.parse(max.stringValue) shouldBe max
        HLCTimestamp.zero.stringValue shouldBe "000000000000000-0000000000-0000000000000000"
    }

    @Test fun rejectsMalformedStrings() {
        for (bad in listOf(
            "001791273600000-0000000003-00000000CAFEBABE", // uppercase hex
            "001791273600000-0000000003-cafebabe", // short node
            "001791273600000_0000000003-00000000cafebabe", // separator
            "001791273600000-4294967296-00000000cafebabe", // logical > UInt32.max
            "00179127360000a-0000000003-00000000cafebabe", // non-digit
            "",
        )) HLCTimestamp.parse(bad) shouldBe null
        expectThrows<DecodingError> { Fixture.decode(HLCTimestamp, "\"garbage\"") }
    }

    @Test fun stringOrderEqualsTimeOrder() {
        val rng = TestRNG(2026)
        // Mix of nearby and far-apart values, including digit-count boundaries.
        fun random() = HLCTimestamp(
            when (rng.nextInt(4)) {
                0 -> rng.nextLong(HLCTimestamp.maxPhysicalMillis + 1)
                1 -> listOf(999L, 1000L, 9_999L, 10_000L, 999_999_999_999L, 1_000_000_000_000L).random(rng)
                else -> 1_791_273_600_000 + rng.nextInt(4)
            },
            if (rng.nextBoolean()) rng.nextInt(4).toUInt() else rng.nextInt().toUInt(),
            if (rng.nextBoolean()) rng.nextInt(4).toULong() else rng.nextLong().toULong(),
        )
        val budget = FailureBudget()
        repeat(5_000) {
            val a = random()
            val b = random()
            if ((a < b) != (a.stringValue < b.stringValue)) budget.record("order mismatch $a vs $b")
            if ((a == b) != (a.stringValue == b.stringValue)) budget.record("equality mismatch $a vs $b")
        }
        budget.verify()
    }

    @Test fun tieBreakIsNode() {
        expect(HLCTimestamp(5, 1u, 1u) < HLCTimestamp(5, 1u, 2u) && HLCTimestamp(5, 1u, 2u) < HLCTimestamp(5, 2u, 0u))
    }
}

class EntityMetaTests {
    @Test fun defaultsAndFieldClocks() {
        val t0 = HLCTimestamp(10, 0u, 1u)
        val t1 = HLCTimestamp(20, 0u, 1u)
        val created = EntityMeta.created(at = t0)
        expect(created.createdAt == t0 && created.updatedAt == t0 && !created.isDeleted && created.fieldClocks.isEmpty())
        val meta = created.copy(updatedAt = t1, fieldClocks = mapOf("name" to t1))
        meta.clock("name") shouldBe t1
        meta.clock("room") shouldBe t0 // absent → createdAt, never updatedAt
        meta.canonicalized() shouldBe meta
        meta.copy(fieldClocks = meta.fieldClocks + ("notes" to t0)).canonicalized() shouldBe meta
        EntityMeta.untouchedSingleton shouldBe EntityMeta(HLCTimestamp.zero, HLCTimestamp.zero)
        AppSettings.untouchedDefaults.meta shouldBe EntityMeta.untouchedSingleton
        json(meta) shouldBe """{"createdAt":"000000000000010-0000000000-0000000000000001","fieldClocks":{"name":"000000000000020-0000000000-0000000000000001"},"isDeleted":false,"updatedAt":"000000000000020-0000000000-0000000000000001"}"""
        roundTrip(EntityMeta, meta) shouldBe meta
    }

    @Test fun entityTypesAndSingletonSettings() {
        expect(Timetable.entityType == EntityType.timetable && TaskItem.entityType == EntityType.task && AppSettings.entityType == EntityType.settings)
        EntityType.entries.size shouldBe 13
        for (type in EntityType.entries) type.type.entityType shouldBe type
        EntityType.calendarBreak.l10nKey shouldBe "entityType.calendarBreak"
        AppSettings(meta = Fixture.meta()).id shouldBe AppSettings.singletonID
        val lesson = Fixture.fullDatabase().lessons[0]
        expect(!lesson.isDeleted && lesson.withMeta(lesson.meta.copy(isDeleted = true)).isDeleted)
    }
}
