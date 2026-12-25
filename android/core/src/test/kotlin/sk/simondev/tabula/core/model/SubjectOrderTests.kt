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
import sk.simondev.tabula.core.model.SubjectOrderFixture as F
import sk.simondev.tabula.core.presets.SampleData
import sk.simondev.tabula.core.sync.SyncFixture.at
import sk.simondev.tabula.core.theme.ColorValue
import java.util.Locale

/** Shared helpers of the subject-order suites. */
object SubjectOrderFixture {
    val english: Locale = Locale.US
    val timetable: EntityID<Timetable> = SyncFixture.id(1, 0x7A)
    val otherTimetable: EntityID<Timetable> = SyncFixture.id(2, 0x7A)

    fun id(n: Long): EntityID<Subject> = SyncFixture.id(n, 0x5C)

    fun subject(n: Long, name: String, index: Int?, timetable: EntityID<Timetable> = this.timetable, deleted: Boolean = false) =
        Subject(id(n), Fixture.meta().copy(isDeleted = deleted), timetable, name, color = ColorValue.black, sortIndex = index)

    fun database(vararg subjects: Subject) = TabulaDatabase(settings = AppSettings.untouchedDefaults, subjects = subjects.toList())
    fun names(subjects: List<Subject>) = subjects.map { it.name }
    fun live(db: TabulaDatabase, timetable: EntityID<Timetable> = this.timetable) = SubjectOrder.live(db, timetable, english)
    /** Live subject IDs in display order. */
    fun order(db: TabulaDatabase) = live(db).map { it.id }
    fun reordered(order: List<EntityID<Subject>>, db: TabulaDatabase) = SubjectOrder.reordered(order, db, timetable, english)

    private fun apply(db: TabulaDatabase, edits: List<Subject>, clock: HybridLogicalClock, millis: Long) = db.copy(
        subjects = db.subjects.map { old -> edits.firstOrNull { it.id == old.id }?.let { MutationStamper.stamp(old, it, clock, at(millis)) } ?: old },
    )

    /** Applies a reorder like the app does: one stamped upsert per changed subject. */
    fun reorder(db: TabulaDatabase, order: List<EntityID<Subject>>, clock: HybridLogicalClock, millis: Long) =
        apply(db, reordered(order, db), clock, millis)

    /** Creates a subject like the app does: the insertion plan (renumbering first), then the new subject. */
    fun add(db: TabulaDatabase, subject: Subject, clock: HybridLogicalClock, millis: Long): TabulaDatabase {
        val plan = SubjectOrder.insertion(db, subject.timetableID, english)
        val renumbered = apply(db, plan.renumbered, clock, millis)
        val added = MutationStamper.stamp(null, subject.copy(sortIndex = plan.sortIndex), clock, at(millis))
        return renumbered.copy(subjects = renumbered.subjects + added)
    }
}

class SubjectSortIndexSchemaTests {
    /** A subject exactly as schema version 1 wrote it before `sortIndex` existed. */
    private val oldSubjectJSON = """{"color":"#E53935","colorName":{"kind":"key","value":"palette.classic.color.red"},""" +
        """"defaultRoom":"101","id":"000000F1-0000-4000-8000-000000000007",""" +
        """"meta":{"createdAt":"001759744800000-0000000000-0000000000c0ffee","fieldClocks":{},"isDeleted":false,""" +
        """"updatedAt":"001759744800000-0000000000-0000000000c0ffee"},""" +
        """"name":"Matematika","shortName":"MAT","symbol":{"kind":"emoji","value":"➗"},""" +
        """"timetableID":"000000F1-0000-4000-8000-000000000001"}"""

    /** A whole database file written by the first app versions. */
    private val oldDatabaseJSON = """{"bellSchedules":[],"breaks":[],"exams":[],"lessons":[],"overrides":[],""" +
        """"reminderRules":[],"schemaVersion":1,""" +
        """"settings":{"alarmPolicy":{"allowsPresetRules":false,"isEnabled":false},"appearance":"auto","hourCycle":"auto",""" +
        """"id":"7AB01A00-5E77-4000-8000-000000000001",""" +
        """"meta":{"createdAt":"000000000000000-0000000000-0000000000000000","fieldClocks":{},"isDeleted":false,""" +
        """"updatedAt":"000000000000000-0000000000-0000000000000000"},""" +
        """"palettePackID":"classic","profile":"secondary","syncEnabled":true,""" +
        """"timeSensitivePolicy":{"isEnabled":true,"maxLeadMinutes":60},"timeZoneMode":{"kind":"followDevice"}},""" +
        """"subjects":[$oldSubjectJSON,{"color":"#1E88E5","id":"000000F1-0000-4000-8000-000000000008",""" +
        """"meta":{"createdAt":"001759744800000-0000000000-0000000000c0ffee","fieldClocks":{},"isDeleted":false,""" +
        """"updatedAt":"001759744800000-0000000000-0000000000c0ffee"},""" +
        """"name":"Fyzika","timetableID":"000000F1-0000-4000-8000-000000000001"}],""" +
        """"tasks":[],"terms":[],"timetables":[]}"""
    private val oldDatabase get() = TabulaDatabase.decode(oldDatabaseJSON.toByteArray())

    @Test fun oldSubjectJSONDecodesUnchanged() {
        val subject = Fixture.decode(Subject, oldSubjectJSON)
        subject.sortIndex shouldBe null
        expect(subject.name == "Matematika" && subject.shortName == "MAT" && subject.defaultRoom == "101")
        json(subject) shouldBe oldSubjectJSON
    }

    @Test fun oldDatabaseFileDecodesAndReencodesByteForByte() {
        val db = oldDatabase
        db.schemaVersion shouldBe 1
        db.subjects.map { it.sortIndex } shouldBe listOf(null, null)
        expect(db.unknownFields.isEmpty)
        String(db.encoded()) shouldBe oldDatabaseJSON
        // Never ordered: alphabetical.
        F.names(F.live(db, db.subjects[0].timetableID)) shouldBe listOf("Fyzika", "Matematika")
    }

    @Test fun sortIndexIsWrittenAndRoundTrips() {
        val subject = Fixture.decode(Subject, oldSubjectJSON).copy(sortIndex = 3)
        expect(""""sortIndex":3,"symbol"""" in json(subject))
        roundTrip(Subject, subject) shouldBe subject
    }

    @Test fun sortIndexIsAKnownFieldNotAnUnknownKey() {
        expect("sortIndex" in EntityFieldCatalog.fieldKeys(EntityType.subject))
        val db = TabulaDatabase.fromJSON(SyncJSONPatch.set(oldDatabase.toJSON(), listOf("subjects", 1, "sortIndex"), JSONValue.Integer(0)))
        db.subjects[1].sortIndex shouldBe 0
        expect(db.unknownFields.isEmpty)
    }

    @Test fun olderReadersKeepAnUnknownSubjectKey() {
        val bytes = TabulaJSON.encode(
            SyncJSONPatch.set(oldDatabase.toJSON(), listOf("subjects", 0, "sortIndexFromTheFuture"), JSONValue.Integer(4)),
        )
        val db = TabulaDatabase.decode(bytes)
        db.unknownFields.fields(of = db.subjects[0])?.fields?.get("sortIndexFromTheFuture") shouldBe JSONValue.Integer(4)
        String(db.encoded()) shouldBe String(bytes)
    }

    @Test fun schemaVersionStaysOne() {
        TabulaDatabase.currentSchemaVersion shouldBe 1
        TimetableCoreInfo.schemaVersion shouldBe 1
    }

    @Test fun sampleSubjectsAreNumberedInSeedOrder() {
        val subjects = SampleData.make(
            UserProfile.secondary, Fixture.fullDatabase().timetables[0], null, today = date("2026-10-06"), localize = { it.key },
            ids = SequentialIDGenerator(0x5A), clock = TestClock(), now = Fixture.now,
        ).subjects
        subjects.map { it.sortIndex } shouldBe subjects.indices.toList()
        SubjectOrder.sorted(subjects.reversed(), F.english) shouldBe subjects
    }
}

class SubjectCanonicalOrderTests {
    private fun sorted(vararg subjects: Subject) = SubjectOrder.sorted(subjects.toList(), F.english)

    @Test fun indexedFirstThenNilsAlphabetically() {
        F.names(
            sorted(
                F.subject(1, "Zoology", null), F.subject(2, "art", null), F.subject(3, "Physics", 1), F.subject(4, "Biology", 0),
                F.subject(5, "Chemistry", null),
            ),
        ) shouldBe listOf("Biology", "Physics", "art", "Chemistry", "Zoology")
    }

    @Test fun equalIndicesFallBackToNameThenID() {
        // "Math" and "math" compare equal case-insensitively: the smaller ID (3) first.
        sorted(F.subject(9, "Math", 2), F.subject(3, "math", 2), F.subject(5, "Biology", 2), F.subject(1, "Art", 1)).map { it.id } shouldBe
            listOf(F.id(1), F.id(5), F.id(3), F.id(9))
    }

    @Test fun caseInsensitiveNameOrder() {
        F.names(listOf(F.subject(1, "banana", null), F.subject(2, "Apple", null), F.subject(3, "cherry", null)).sortedForDisplay(F.english)) shouldBe
            listOf("Apple", "banana", "cherry")
    }

    /** Values of Foundation's localized comparison: accents count, "ch" sorts after "h" in Slovak only. */
    @Test fun namesFollowTheLocale() {
        fun precedes(a: String, b: String, locale: Locale) = SubjectOrder.precedes(F.subject(1, a, null), F.subject(2, b, null), locale)
        val slovak = Locale.forLanguageTag("sk")
        expect(precedes("Hudba", "Chémia", slovak) && !precedes("Hudba", "Chémia", F.english))
        expect(precedes("Čeština", "Chémia", slovak) && precedes("Čeština", "Chémia", F.english))
        expect(!precedes("é", "e", F.english) && precedes("e", "é", F.english) && precedes("á", "b", slovak) && precedes("Z", "ž", slovak))
    }

    @Test fun negativeAndLargeIndicesOrderNumerically() {
        F.names(sorted(F.subject(1, "A", Int.MAX_VALUE), F.subject(2, "B", -5), F.subject(3, "C", 0), F.subject(4, "D", Int.MIN_VALUE))) shouldBe
            listOf("D", "B", "C", "A")
    }

    /** The order is total and independent of the input order (random indices, nulls, equal names). */
    @Test fun orderIsIndependentOfInputPermutation() {
        val rng = TestRNG(0x50_27)
        val pool = listOf("Math", "math", "Art", "Biology", "biology", "Chemistry", "Ético", "Zed")
        repeat(300) {
            val subjects = List(rng.nextInt(13)) { F.subject(it + 1L, pool.random(rng), if (rng.nextBoolean()) null else rng.nextInt(-2, 5)) }
            val sorted = SubjectOrder.sorted(subjects, F.english)
            SubjectOrder.sorted(subjects.shuffled(rng), F.english) shouldBe sorted
            for ((a, b) in sorted.zipWithNext()) {
                expect(SubjectOrder.precedes(a, b, F.english) && !SubjectOrder.precedes(b, a, F.english))
                expect(a.sortIndex != null || b.sortIndex == null)
            }
        }
    }

    @Test fun liveFiltersByTimetableAndSkipsTombstones() {
        val db = F.database(
            F.subject(1, "B", 1), F.subject(2, "A", 0, deleted = true), F.subject(3, "C", 0), F.subject(4, "Other", 0, F.otherTimetable),
        )
        F.names(F.live(db)) shouldBe listOf("C", "B")
        F.names(F.live(db, F.otherTimetable)) shouldBe listOf("Other")
    }

    @Test fun mixedTimetablesGroupByTimetableOrder() {
        val subjects = listOf(
            F.subject(1, "B", 0, F.otherTimetable), F.subject(2, "Z", 1), F.subject(3, "Q", null, SyncFixture.id(9, 0x7A)), F.subject(4, "A", 0),
            F.subject(5, "C", null, F.otherTimetable),
        )
        F.names(SubjectOrder.sorted(subjects, listOf(F.otherTimetable, F.timetable), F.english)) shouldBe listOf("B", "C", "A", "Z", "Q")
        // Repeated timetable IDs in the order use the first position.
        F.names(SubjectOrder.sorted(subjects, listOf(F.timetable, F.otherTimetable, F.timetable), F.english)) shouldBe listOf("A", "Z", "B", "C", "Q")
    }

    @Test fun denseRanksShareTiesAndSkipNils() {
        SubjectOrder.denseRanks(
            listOf(F.subject(1, "A", 5), F.subject(2, "B", 5), F.subject(3, "C", 9), F.subject(4, "D", null), F.subject(5, "E", -1)),
        ) shouldBe mapOf(F.id(1) to 1, F.id(2) to 1, F.id(3) to 2, F.id(5) to 0)
        SubjectOrder.denseRanks(emptyList()) shouldBe emptyMap()
    }
}

class SubjectReorderPlanTests {
    private fun ids(vararg n: Long) = n.map(F::id)
    private fun insertion(db: TabulaDatabase) = SubjectOrder.insertion(db, F.timetable, F.english)
    private fun plan(subjects: List<Subject>) = subjects.map { it.name to it.sortIndex }

    @Test fun reorderAssignsDenseIndicesAndReturnsOnlyChanges() {
        val db = F.database(F.subject(1, "A", 0), F.subject(2, "B", 1), F.subject(3, "C", 2))
        plan(F.reordered(ids(1, 3, 2), db)) shouldBe listOf("C" to 1, "B" to 2)
        F.reordered(F.order(db), db) shouldBe emptyList()
    }

    @Test fun reorderNumbersNeverOrderedSubjects() {
        val db = F.database(F.subject(1, "C", null), F.subject(2, "A", null), F.subject(3, "B", null))
        plan(F.reordered(ids(1), db)) shouldBe listOf("C" to 0, "A" to 1, "B" to 2)
    }

    @Test fun reorderIgnoresForeignDeletedAndRepeatedIDs() {
        val db = F.database(
            F.subject(1, "A", 0), F.subject(2, "B", 1), F.subject(3, "C", 2), F.subject(4, "Gone", 3, deleted = true),
            F.subject(5, "Other", 0, F.otherTimetable),
        )
        plan(F.reordered(ids(5, 3, 4, 3, 99, 1), db)) shouldBe listOf("C" to 0, "A" to 1, "B" to 2)
    }

    @Test fun reorderCompactsGapsAndTies() {
        val db = F.database(F.subject(1, "A", 7), F.subject(2, "B", 7), F.subject(3, "C", 40))
        F.reordered(F.order(db), db).map { it.sortIndex } shouldBe listOf(0, 1, 2)
    }

    @Test fun insertionIntoAnEmptyTimetableStartsAtZero() = insertion(F.database()) shouldBe SubjectOrder.Insertion(0, emptyList())

    @Test fun insertionAppendsAfterTheHighestIndex() {
        insertion(
            F.database(F.subject(1, "A", 0), F.subject(2, "B", 4), F.subject(3, "Gone", 9, deleted = true), F.subject(4, "Other", 20, F.otherTimetable)),
        ) shouldBe SubjectOrder.Insertion(5, emptyList())
    }

    @Test fun insertionWritesDownTheVisibleOrderWhenSomeSubjectsHaveNoIndex() {
        val legacy = insertion(F.database(F.subject(1, "Chemistry", null), F.subject(2, "Art", null)))
        legacy.sortIndex shouldBe 2
        plan(legacy.renumbered) shouldBe listOf("Art" to 0, "Chemistry" to 1)
        val mixed = insertion(F.database(F.subject(1, "B", 3), F.subject(2, "A", 1), F.subject(3, "Zed", null)))
        mixed.sortIndex shouldBe 3
        plan(mixed.renumbered) shouldBe listOf("A" to 0, "B" to 1, "Zed" to 2)
    }

    @Test fun newSubjectsAreAlwaysLast() {
        val rng = TestRNG(0xADD)
        repeat(200) {
            val db = F.database(
                *Array(rng.nextInt(9)) {
                    F.subject(it + 1L, listOf("A", "b", "C", "d").random(rng), if (rng.nextBoolean()) null else rng.nextInt(6), deleted = rng.nextInt(6) == 0)
                },
            )
            val added = F.add(db, F.subject(100, listOf("A", "Zz", "0").random(rng), null), HybridLogicalClock(3u), 10)
            F.order(added) shouldBe F.order(db) + F.id(100)
        }
    }

    @Test fun insertionAfterIntMaxRenumbersInsteadOfTrapping() {
        val result = insertion(F.database(F.subject(1, "A", 0), F.subject(2, "B", Int.MAX_VALUE), F.subject(3, "C", 5)))
        result.sortIndex shouldBe 3
        plan(result.renumbered) shouldBe listOf("C" to 1, "B" to 2)
        SubjectOrder.appendedIndex(listOf(Int.MAX_VALUE)) shouldBe null
        SubjectOrder.appendedIndex(listOf(Int.MAX_VALUE - 1)) shouldBe Int.MAX_VALUE
        SubjectOrder.appendedIndex(emptyList()) shouldBe 0
        SubjectOrder.appendedIndex(listOf(Int.MIN_VALUE)) shouldBe Int.MIN_VALUE + 1
    }

    @Test fun movingUpAndDown() {
        val all = ids(1, 2, 3)
        SubjectOrder.moving(F.id(2), by = -1, all) shouldBe ids(2, 1, 3)
        SubjectOrder.moving(F.id(2), by = 1, all) shouldBe ids(1, 3, 2)
        SubjectOrder.moving(F.id(1), by = 2, all) shouldBe ids(2, 3, 1)
        SubjectOrder.moving(F.id(1), by = -1, all) shouldBe null
        SubjectOrder.moving(F.id(3), by = 1, all) shouldBe null
        SubjectOrder.moving(F.id(2), by = 0, all) shouldBe null
        SubjectOrder.moving(F.id(9), by = 1, all) shouldBe null
    }
}

class SubjectReorderSyncTests {
    private val allNames = listOf("Xylophone", "Yarn", "Zinc", "Walnut", "Violet", "Umber", "Tin", "Sage")

    /** Subjects created at t0 with indices 0, 1, 2 … on a shared clock. */
    private fun base(count: Int = 3, indexed: Boolean = true): TabulaDatabase {
        val clock = HybridLogicalClock(1u)
        return F.database(
            *Array(count) { MutationStamper.stamp(null, F.subject(it + 1L, allNames[it], if (indexed) it else null), clock, at(0)) },
        )
    }

    private fun ids(db: TabulaDatabase, vararg names: String) = names.map { name -> db.subjects.first { it.name == name }.id }
    private fun reorder(db: TabulaDatabase, clock: HybridLogicalClock, millis: Long, vararg names: String) = F.reorder(db, ids(db, *names), clock, millis)

    /** Merges both ways and checks that the result is the same. */
    private fun merged(a: TabulaDatabase, b: TabulaDatabase) = SyncMerge.merge(a, b).also { it shouldBe SyncMerge.merge(b, a) }

    @Test fun reorderStampsOnlyTheMovedSubjects() {
        val before = base()
        val db = reorder(before, HybridLogicalClock(0xAu), 100, "Xylophone", "Zinc", "Yarn")
        db.subjects[0] shouldBe before.subjects[0] // index unchanged: not rewritten
        for (subject in db.subjects.drop(1)) {
            subject.meta.fieldClocks shouldBe mapOf("sortIndex" to subject.meta.updatedAt)
            expect(subject.meta.updatedAt > before.subjects[0].meta.updatedAt)
        }
        F.names(F.live(db)) shouldBe listOf("Xylophone", "Zinc", "Yarn")
    }

    @Test fun aReorderSurvivesAMergeWithAnUntouchedReplica() {
        val base = base(indexed = false)
        val a = reorder(base, HybridLogicalClock(0xAu), 100, "Zinc", "Xylophone", "Yarn")
        F.names(F.live(merged(a, base))) shouldBe listOf("Zinc", "Xylophone", "Yarn")
    }

    @Test fun theLaterOfTwoFullReordersWinsWhole() {
        val a = reorder(base(), HybridLogicalClock(0xAu), 100, "Zinc", "Xylophone", "Yarn")
        val b = reorder(base(), HybridLogicalClock(0xBu), 200, "Yarn", "Zinc", "Xylophone")
        F.names(F.live(merged(a, b))) shouldBe listOf("Yarn", "Zinc", "Xylophone")
    }

    /**
     * Per-subject LWW: when the later reorder leaves a subject's index unchanged, that subject keeps the earlier device's index. Indices may then
     * tie; the canonical order decides deterministically, and the next reorder writes dense indices again.
     */
    @Test fun partialConcurrentReordersMergeDeterministically() {
        val a = reorder(base(), HybridLogicalClock(0xAu), 100, "Zinc", "Xylophone", "Yarn") // Z0 X1 Y2
        val b = reorder(base(), HybridLogicalClock(0xBu), 200, "Yarn", "Xylophone", "Zinc") // Y0 X1 (Z stays 2)
        val ab = merged(a, b)
        ab.subjects.associate { it.name to it.sortIndex } shouldBe mapOf("Yarn" to 0, "Xylophone" to 1, "Zinc" to 0)
        F.names(F.live(ab)) shouldBe listOf("Yarn", "Zinc", "Xylophone") // tie Yarn/Zinc broken by name
        val next = F.reorder(ab, F.order(ab), HybridLogicalClock(0xCu), 300)
        next.subjects.sortedBy { it.sortIndex }.map { it.name to it.sortIndex } shouldBe listOf("Yarn" to 0, "Zinc" to 1, "Xylophone" to 2)
    }

    @Test fun aConcurrentlyAddedSubjectStaysLast() {
        val a = reorder(base(), HybridLogicalClock(0xAu), 100, "Zinc", "Xylophone", "Yarn")
        val b = F.add(base(), F.subject(50, "Apple", null), HybridLogicalClock(0xBu), 150)
        F.names(F.live(merged(a, b))) shouldBe listOf("Zinc", "Xylophone", "Yarn", "Apple")
    }

    /** A reorder on a device that has not yet seen a delete resurrects a moved subject; an unmoved one stays deleted. */
    @Test fun reorderAfterAnUnseenDeleteResurrectsOnlyMovedSubjects() {
        val base = base(count = 4) // X0 Y1 Z2 W3
        val clockA = HybridLogicalClock(0xAu)
        val clockB = HybridLogicalClock(0xBu)
        val a = base.copy(
            subjects = base.subjects.map { if (it.name in listOf("Walnut", "Xylophone")) MutationStamper.delete(it, clockA, at(100)) else it },
        )
        // B swaps Y and Z: X and W keep their indices (not rewritten).
        val b = reorder(base, clockB, 200, "Xylophone", "Zinc", "Yarn", "Walnut")
        F.names(F.live(merged(a, b))) shouldBe listOf("Zinc", "Yarn")
        // Moving W on B (it was deleted on A before) resurrects it.
        expect("Walnut" in F.names(F.live(merged(a, reorder(base, clockB, 200, "Walnut", "Xylophone", "Yarn", "Zinc")))))
    }

    /** Random concurrent reorders, additions and deletions on two devices converge; a one-sided reorder survives. */
    @Test fun randomConcurrentReordersConverge() {
        for (seed in 1L..150L) {
            val rng = TestRNG(seed)
            val base = base(count = rng.nextInt(2, 9), indexed = rng.nextBoolean())
            var nextID = 100L
            fun act(start: TabulaDatabase, clock: HybridLogicalClock): TabulaDatabase = (0..rng.nextInt(3)).fold(start) { db, _ ->
                val millis = rng.nextLong(10, 401)
                when (rng.nextInt(6)) {
                    in 0..3 -> F.reorder(db, F.order(db).shuffled(rng), clock, millis)
                    4 -> F.add(db, F.subject(++nextID, "New $nextID", null), clock, millis)
                    else -> db.subjects.filter { !it.isDeleted }.randomOrNull(rng)?.let { victim ->
                        db.copy(subjects = db.subjects.map { if (it.id == victim.id) MutationStamper.delete(it, clock, at(millis)) else it })
                    } ?: db
                }
            }
            val a = act(base, HybridLogicalClock(0xAu))
            F.order(SyncMerge.merge(a, base)) shouldBe F.order(a)
            val b = act(base, HybridLogicalClock(0xBu))
            val ab = merged(a, b)
            for (other in listOf(ab, a, b)) SyncMerge.merge(ab, other) shouldBe ab // idempotent, absorbs both sides
            val order = F.order(ab)
            order.toSet() shouldBe ab.subjects.filter { !it.isDeleted }.map { it.id }.toSet()
            // The next reorder (keeping the merged order) writes dense indices and does not change the order.
            val dense = F.reorder(ab, order, HybridLogicalClock(0xCu), 1_000)
            F.order(dense) shouldBe order
            dense.subjects.filter { !it.isDeleted }.mapNotNull { it.sortIndex }.sorted() shouldBe order.indices.toList()
        }
    }
}

class SubjectOrderBackupTests {
    @Test fun backupKeepsTheOrder() {
        val db = Fixture.fullDatabase().let { it.copy(subjects = it.subjects.with(2) { copy(sortIndex = 7) }) }
        val restored = BackupArchive.decode(BackupArchive.make(db, Fixture.now).encoded()).database()
        restored shouldBe db.canonicalized()
        expect(restored.subjects.any { it.sortIndex == 7 })
    }
}
