package sk.simondev.tabula.core.sync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/** Unknown JSON keys survive an older app re-saving the database. */
class UnknownFieldsTests {
    private val collections = listOf(
        "timetables", "subjects", "bellSchedules", "lessons", "terms", "breaks", "overrides", "tasks", "exams", "reminderRules",
    )

    /**
     * The full fixture as a "newer version" file: an extra key on the root, on settings, on the first element of every entity array, on a
     * subtask and an attachment, plus a whole unknown entity array.
     */
    private val injected: List<Pair<List<Any>, JSONValue>> = listOf(
        listOf("syncGeneration") to jsonOf(42),
        listOf("notes") to jsonOf(listOf(jsonObject("id" to "00000000-0000-4000-8000-0000000000AA", "body" to "Bring calculator", "meta" to Fixture.meta()))),
        listOf("settings", "widgetAccent") to jsonOf("#FF0000"),
    ) + collections.mapIndexed { index, collection ->
        listOf(collection, 0, "futureField") to jsonObject("n" to index, "flags" to listOf(true, JSONValue.Null, 1.5))
    } + listOf(
        listOf("tasks", 0, "subtasks", 0, "estimateMinutes") to jsonOf(25),
        listOf("tasks", 0, "attachments", 1, "thumbnailHash") to jsonOf("abc"),
    )
    private val newerTree: JSONValue =
        injected.fold(Fixture.fullDatabase().toJSON() as JSONValue) { tree, (path, value) -> SyncJSONPatch.set(tree, path, value) }

    @Test fun extraKeysAtEveryLevelSurviveDecodeMutateEncode() {
        val input = TabulaJSON.encode(newerTree)
        val original = TabulaDatabase.decode(input)
        String(original.encoded()) shouldBe String(input) // unmodified: byte for byte
        original.unknownFields.root["syncGeneration"] shouldBe jsonOf(42)
        original.unknownFields.fields(of = original.settings)?.fields?.get("widgetAccent") shouldBe jsonOf("#FF0000")
        original.unknownFields.entities.size shouldBe collections.size + 1

        // Mutate known fields at every level the side table covers.
        val db = original.copy(
            settings = original.settings.copy(hourCycle = HourCycle.h12),
            tasks = original.tasks.map { task ->
                if (original.unknownFields.fields(of = task) == null) task
                else task.copy(title = "Renamed", subtasks = task.subtasks.map { it.copy(title = it.title + "!") }, attachments = task.attachments.reversed())
            },
            lessons = original.lessons.map { it.copy(room = "B-12") }, timetables = original.timetables.reversed(),
        )
        val output = db.toJSON()
        for ((path, value) in injected) SyncJSONPatch.get(output, path) shouldBe value
        output["settings"]?.get("hourCycle") shouldBe jsonOf("h12")
        TabulaDatabase.decode(TabulaJSON.encode(output)) shouldBe db.canonicalized()
    }

    @Test fun unknownRootEntityArraysArePreserved() {
        val db = TabulaDatabase.decode(TabulaJSON.encode(newerTree))
        (db.unknownFields.root["notes"] as JSONValue.Array).items.size shouldBe 1
        db.toJSON()["notes"] shouldBe newerTree["notes"]
    }

    @Test fun knownKeysWinAndOrphansAreDropped() {
        val base = Fixture.fullDatabase()
        val task = base.tasks[0]
        val db = base.copy(
            unknownFields = UnknownFields(root = mapOf("timetables" to jsonOf("shadow")))
                .withFields(EntityUnknownFields(mapOf("title" to jsonOf("shadow"), "extra" to jsonOf(1))), EntityType.task, task.id.uuid)
                .withFields(EntityUnknownFields(mapOf("extra" to jsonOf(2))), EntityType.lesson, parseUUID("00000000-0000-4000-8000-00000000BEEF")!!),
        )
        val tree = db.toJSON()
        val encodedTask = (tree["tasks"] as JSONValue.Array).items.first { it["id"]?.stringValue == task.id.uuidString }
        expect(encodedTask["title"] == jsonOf(task.title) && encodedTask["extra"] == jsonOf(1) && tree["timetables"] is JSONValue.Array)
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded shouldBe db.canonicalized()
        expect(EntityType.lesson !in decoded.unknownFields.entities && decoded.unknownFields.root.isEmpty())
    }

    @Test fun encodingWithUnknownFieldsIsDeterministic() {
        val original = TabulaDatabase.decode(TabulaJSON.encode(newerTree))
        val rng = TestRNG(4)
        repeat(10) {
            val db = original.copy(
                tasks = original.tasks.shuffled(rng).map { it.copy(subtasks = it.subtasks.shuffled(rng)) }, lessons = original.lessons.shuffled(rng),
            )
            String(db.encoded()) shouldBe String(original.encoded())
        }
    }

    /** The catalog equals the properties of every type, and covers every key `toJSON` writes. */
    @Test fun catalogMatchesTheModelTypes() {
        val notPersisted = setOf("entityType")
        fun properties(type: Class<*>) = type.declaredFields.filter { !java.lang.reflect.Modifier.isStatic(it.modifiers) }.map { it.name }.toSet() - notPersisted
        val db = Fixture.fullDatabase()
        val absence = Absence(Fixture.meta(), db.timetables[0].id, db.lessons[0].id, date("2026-10-05"), db.subjects[0].id)
        val grade = Grade(SyncFixture.id(950), Fixture.meta(), db.timetables[0].id, db.subjects[0].id, valueHundredths = 150, date = date("2026-10-05"))
        val entities = db.copy(absences = listOf(absence), grades = listOf(grade)).allEntities.toList()
        entities.map { it.entityType }.toSet() shouldBe EntityType.entries.toSet()
        for (entity in entities) {
            val catalog = EntityFieldCatalog.fieldKeys(entity.entityType) + EntityFieldCatalog.identityKeys
            properties(entity.javaClass) shouldBe catalog
            expect(catalog.containsAll(SyncJSON.record(entity).keys), entity.entityType)
        }
        val children = EntityFieldCatalog.childCollections(EntityType.task)
        children.keys shouldBe setOf("subtasks", "attachments")
        properties(Subtask::class.java) shouldBe children.getValue("subtasks") + EntityFieldCatalog.identityKeys
        properties(AttachmentRef::class.java) shouldBe children.getValue("attachments") + EntityFieldCatalog.identityKeys
        for (type in EntityType.entries - EntityType.task) EntityFieldCatalog.childCollections(type) shouldBe emptyMap()
    }

    @Test fun extractedAndAppliedAreInverse() {
        val task = Fixture.fullDatabase().tasks.first { it.subtasks.isNotEmpty() }
        val unknown = EntityUnknownFields(mapOf("x" to jsonOf(1)), mapOf("subtasks" to mapOf(task.subtasks[0].id.uuid to mapOf("y" to jsonOf(true)))))
        EntityUnknownFields.extracted(unknown.applied(SyncJSON.record(task), EntityType.task), EntityType.task) shouldBe unknown
        expect(EntityUnknownFields.extracted(SyncJSON.record(task), EntityType.task).isEmpty)
    }
}

class SyncJSONParserTests {
    @Test fun agreesWithJSONValueDecoding() {
        val base = Fixture.fullDatabase()
        val db = base.copy(
            tasks = base.tasks.with(0) { copy(notes = "Quote \" backslash \\ newline \n tab \t emoji 😀 control \u0001 slash /") },
            unknownFields = UnknownFields(
                mapOf("numbers" to jsonOf(listOf(Long.MAX_VALUE, Long.MIN_VALUE, 1.5, -2.25e-7, true, false, JSONValue.Null, jsonObject(), emptyList<Int>()))),
            ),
        )
        val reference = db.toJSON()
        for (pretty in listOf(true, false)) {
            SyncJSONParser.parse(db.encoded(pretty)) shouldBe reference
            TabulaJSON.parse(db.encoded(pretty)) shouldBe reference
        }
        SyncJSONParser.parse("\"\\ud83d\\ude00\\u00e9\"".toByteArray()) shouldBe JSONValue.Text("😀é")
        SyncJSONParser.parse("""{"a":1,"a":2}""".toByteArray()) shouldBe jsonObject("a" to 2) // the last one wins here
    }

    @Test fun rejectsMalformedInput() {
        for (bad in listOf(
            "", "{", "[1,]", "{\"a\" 1}", "tru", "\"unterminated", "1 2", "{\"a\":1,}", "\"\\x\"", "\"\\ud800\"", "-", "nan", "\"\u0001\"",
            "[".repeat(600) + "]".repeat(600),
        )) expectThrows<DecodingError>(bad) { SyncJSONParser.parse(bad.toByteArray()) }
    }
}
