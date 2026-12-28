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
import sk.simondev.tabula.core.sync.SyncFixture.at
import java.util.UUID

// The pure cloud mapping, the ledger and the first-sync logic, driven through an in-memory fake of the server (change tags +
// "record changed" conflicts), the way the app adapter uses them.

/** Saves succeed only with the current change tag; fetches return everything changed after a token. */
private class FakeCloudZone {
    class Stored(val record: CloudRecord, val tag: Int, val change: Int)
    /** [server]: the conflicting server copy, null when saved. */
    class SaveResult(val tag: Data, val server: CloudRecord?)

    val records = HashMap<String, Stored>()
    private var changeCounter = 0

    private fun data(tag: Int) = Data("$tag".toByteArray())

    fun save(record: CloudRecord, knownTag: Data?): SaveResult {
        val current = records[record.name]
        if (current != null && data(current.tag) != knownTag) return SaveResult(data(current.tag), current.record)
        val tag = (current?.tag ?: 0) + 1
        records[record.name] = Stored(record, tag, ++changeCounter)
        return SaveResult(data(tag), null)
    }

    /** Another device with a newer app overwrites the record. */
    fun overwrite(record: CloudRecord) = expect(save(record, data(records.getValue(record.name).tag)).server == null)

    fun changes(since: Int): Pair<List<Pair<CloudRecord, Data>>, Int> =
        records.values.filter { it.change > since }.sortedBy { it.change }.map { it.record to data(it.tag) } to changeCounter
}

/** One device; [persisted] is the store on disk (the ledger is written immediately). */
private class FakeDevice(var database: TabulaDatabase, node: ULong) {
    var persisted = database
    var ledger = CloudSyncLedger()
    val clock = HybridLogicalClock(node).also { it.receive(database.latestTimestamp, at(0)) }
    var token = 0
    /** Names whose conflicting server copy could not be merged. */
    var unmergeable = emptySet<String>()

    fun crash() {
        database = persisted
    }

    /** Merges, saves, then notes the server versions. */
    fun apply(fetched: List<Pair<CloudRecord, Data>>): CloudRecordBatch {
        val batch = CloudRecordBatch(fetched.map { it.first })
        database = SyncMerge.merge(database, batch.database)
        persisted = database
        clock.receive(batch.database.latestTimestamp, at(0))
        val tags = fetched.associate { it.first.name to it.second }.filterKeys { it in batch.hashes }
        ledger = ledger.copy(serverHashes = ledger.serverHashes + batch.hashes, systemFields = ledger.systemFields + tags)
        return batch
    }

    /** The token moves only when nothing was held back. */
    fun pull(zone: FakeCloudZone) {
        val (fetched, token) = zone.changes(since = token)
        if (!apply(fetched).holdsBackState) this.token = token
    }

    fun pending() = ledger.pending(database.cloudRecords(), skipping = unmergeable)

    /** Sends every pending record; a conflict merges the server copy and sends again (bounded). */
    fun push(zone: FakeCloudZone, flushFirst: Boolean = true) {
        repeat(3) {
            val pending = pending().ifEmpty { return }
            for (record in pending) {
                val result = zone.save(record, ledger.systemFields[record.name])
                if (result.server != null) {
                    unmergeable = unmergeable + apply(listOf(result.server to result.tag)).rejected.keys
                } else {
                    if (flushFirst) persisted = database
                    ledger = ledger.copy(
                        serverHashes = ledger.serverHashes + (record.name to record.payloadHash),
                        systemFields = ledger.systemFields + (record.name to result.tag),
                    )
                }
            }
        }
        expect(false, "push did not settle")
    }

    fun <E : SyncEntity> edited(entity: E, millis: Long, change: E.() -> E): E = MutationStamper.stamp(entity, entity.change(), clock, at(millis))
    fun editTask(index: Int, millis: Long, change: TaskItem.() -> TaskItem) {
        database = database.copy(tasks = database.tasks.with(index) { edited(this, millis, change) })
    }
    fun editSubject(index: Int, millis: Long, change: Subject.() -> Subject) {
        database = database.copy(subjects = database.subjects.with(index) { edited(this, millis, change) })
    }
}

class CloudSyncTests {
    private val emptyDatabase = TabulaDatabase(settings = AppSettings.untouchedDefaults)
    private val newerVersion = TabulaDatabase.currentSchemaVersion + 1

    /** Two devices with the same data, both in sync with the zone. */
    private fun syncedPair(): Triple<FakeCloudZone, FakeDevice, FakeDevice> {
        val zone = FakeCloudZone()
        val a = FakeDevice(Fixture.fullDatabase(), 0xAu).also { it.push(zone) }
        val b = FakeDevice(Fixture.fullDatabase(), 0xBu).also { it.pull(zone) }
        return Triple(zone, a, b)
    }

    @Test fun roundTripKeepsEveryEntityAndUnknownKeys() {
        val base = Fixture.fullDatabase()
        val database = base.copy(
            unknownFields = UnknownFields().withFields(
                EntityUnknownFields(mapOf("futureField" to jsonOf("from a newer app"))), EntityType.task, base.tasks[0].id.uuid,
            ),
        )
        val records = database.cloudRecords()
        records.size shouldBe 1 + 2 + 3 + 2 + 7 + 1 + 2 + 8 + 2 + 2 + 3
        records.map { it.name }.toSet().size shouldBe records.size
        expect(records.all { parseUUID(it.name) != null && !it.isTooLarge })
        expect("\"futureField\":\"from a newer app\"" in String(records.first { it.type == EntityType.task }.payload.bytes))
        val batch = CloudRecordBatch(records)
        batch.rejected shouldBe emptyMap()
        batch.database.canonicalized() shouldBe database.canonicalized()
        // Applied records are not pending: the batch hashes are what this build encodes locally.
        val ledger = CloudSyncLedger(serverHashes = batch.hashes)
        ledger.pending(batch.database.cloudRecords()) shouldBe emptyList()
        ledger.pending(records) shouldBe emptyList()
    }

    @Test fun tombstoneIsAnOrdinaryRecordAndWinsOverAnOlderEdit() {
        val (zone, a, b) = syncedPair()
        b.editSubject(0, 1_000) { copy(name = "Edited before the delete") }
        val id = a.database.subjects[0].id
        a.editSubject(0, 2_000) { copy(meta = meta.copy(isDeleted = true)) }
        a.push(zone)
        expect("\"isDeleted\":true" in String(zone.records.getValue(id.uuidString).record.payload.bytes))
        b.push(zone) // conflict: B merges A's tombstone (newer) and sends the merged tombstone
        b.pull(zone)
        a.pull(zone)
        expect(a.database.subjects.first { it.id == id }.isDeleted)
        a.database shouldBe b.database
    }

    @Test fun concurrentEditsMergeInBothDirectionsAndConverge() {
        val (zone, a, b) = syncedPair()
        // Offline on both: different fields of the same task, and the same field of a subject (later write wins).
        a.editTask(0, 1_000) { copy(title = "Title from A") }
        b.editTask(0, 1_100) { copy(notes = "Notes from B") }
        a.editSubject(0, 1_200) { copy(name = "Older name") }
        b.editSubject(0, 1_300) { copy(name = "Newer name") }
        b.push(zone)
        a.push(zone) // conflicts on both records: A merges B's copies, then sends the merge
        b.pull(zone)
        a.pull(zone)
        a.database shouldBe b.database
        expect(a.database.tasks[0].title == "Title from A" && a.database.tasks[0].notes == "Notes from B" && a.database.subjects[0].name == "Newer name")
        expect(a.pending().isEmpty() && b.pending().isEmpty())
    }

    @Test fun reapplyingFetchedRecordsIsIdempotent() {
        val zone = FakeCloudZone()
        val a = FakeDevice(Fixture.fullDatabase(), 0xAu)
        a.editTask(0, 500) { copy(title = "Sent") }
        a.push(zone)
        val b = FakeDevice(emptyDatabase, 0xBu)
        b.pull(zone)
        val once = b.database
        repeat(2) { b.apply(zone.changes(since = 0).first) } // the same records again (lost token, retried fetch)
        b.database shouldBe once
        b.database.canonicalized() shouldBe a.database.canonicalized()
        b.pending() shouldBe emptyList()
    }

    @Test fun badRecordsAreSkippedNotFatal() {
        val good = Fixture.fullDatabase().cloudRecords()
        val task = good.first { it.type == EntityType.task }
        val newer = task.copy(schemaVersion = newerVersion)
        val renamed = task.copy(name = UUID.randomUUID().uuidString)
        val huge = task.copy(payload = Data(ByteArray(CloudSyncSchema.maxPayloadBytes + 1)))
        val garbage = good[1].copy(payload = Data("[1,2]".toByteArray()))
        val batch = CloudRecordBatch(listOf(newer, renamed, huge, garbage, task.copy(type = EntityType.exam)))
        batch.rejected.keys shouldBe setOf(task.name, renamed.name, garbage.name)
        batch.hashes shouldBe emptyMap()
        expect(!batch.database.hasLiveContent)
        CloudRecordBatch(listOf(newer)).rejected[task.name] shouldBe CloudRecordError.NewerVersion
        expect(CloudRecordBatch(listOf(huge)).rejected[task.name] is CloudRecordError.Malformed && huge.isTooLarge && !task.isTooLarge)
    }

    @Test fun ledgerPersistsAtomicallyAndAnUnreadableFileStartsFresh() = SyncTempDirectory().use { dir ->
        val file = dir.file("nested/cloudsync.json")
        CloudSyncLedger.load(file) shouldBe CloudSyncLedger()
        val ledger = CloudSyncLedger(
            mapOf("x" to "abc"), mapOf("x" to Data(byteArrayOf(1, 2, 3))), Data("state".toByteArray()), initialSyncDone = true, lastSyncedAt = at(0),
        )
        ledger.save(file)
        CloudSyncLedger.load(file) shouldBe ledger
        file.parentFile.list()!!.toList() shouldBe listOf("cloudsync.json")
        file.writeText("{corrupt")
        CloudSyncLedger.load(file) shouldBe CloudSyncLedger()
    }

    @Test fun firstSyncAsksOnlyWhenBothSidesHaveData() {
        val full = Fixture.fullDatabase()
        expect(CloudFirstSync.needsChoice(full, full))
        expect(!CloudFirstSync.needsChoice(null, full) && !CloudFirstSync.needsChoice(emptyDatabase, full) && !CloudFirstSync.needsChoice(full, emptyDatabase))
    }

    /** The cloud holds A's data; device B has its own (one shared entity edited differently, one entity each side only). */
    @Test fun firstSyncChoiceConvergesOnEveryDevice() {
        for (choice in FirstSyncChoice.entries) {
            val cloud = FakeDevice(Fixture.fullDatabase(), 0xAu)
            val device = FakeDevice(Fixture.fullDatabase(), 0xBu)
            cloud.editSubject(0, 1_000) { copy(name = "Cloud name") }
            device.editSubject(0, 2_000) { copy(name = "Device name") }
            cloud.database = cloud.database.let { it.copy(tasks = it.tasks.dropLast(1)) }
            device.database = device.database.let { it.copy(exams = it.exams.dropLast(1)) }
            val sharedID = cloud.database.subjects[0].id
            val zone = FakeCloudZone()
            cloud.push(zone)
            val local = device.database
            val (fetched, token) = zone.changes(since = 0)
            val batch = CloudRecordBatch(fetched.map { it.first })
            val remote = batch.database
            device.clock.receive(remote.latestTimestamp, at(3_000))
            device.database = CloudFirstSync.resolve(choice, local, remote, device.clock, at(3_000))
            device.ledger = CloudSyncLedger(batch.hashes, fetched.associate { it.first.name to it.second })
            device.token = token
            device.push(zone)
            cloud.pull(zone)
            cloud.database shouldBe device.database

            fun live(db: TabulaDatabase) = (db.tasks + db.exams).filter { !it.isDeleted }.map { it.id.uuid }.toSet()
            val name = device.database.subjects.first { it.id == sharedID }.name
            when (choice) {
                FirstSyncChoice.merge -> {
                    name shouldBe "Device name" // later field write
                    live(device.database) shouldBe live(local) + live(remote)
                }
                FirstSyncChoice.keepThisDevice -> {
                    name shouldBe "Device name"
                    live(device.database) shouldBe live(local)
                }
                FirstSyncChoice.useCloud -> {
                    name shouldBe "Cloud name" // although the device's edit was later
                    live(device.database) shouldBe live(remote)
                    // Nothing is dropped: the device-only task stays as a tombstone with its data.
                    val dropped = local.tasks.first { it.id.uuid !in live(remote) }
                    val kept = device.database.tasks.first { it.id == dropped.id }
                    expect(kept.isDeleted && kept.title == dropped.title)
                }
            }
        }
    }

    @Test fun aSendIsAcknowledgedOnlyAfterTheDataIsSaved() {
        for (flushFirst in listOf(true, false)) {
            val (zone, a, b) = syncedPair()
            a.editTask(0, 1_000) { copy(title = "v2") }
            a.push(zone, flushFirst)
            a.crash() // killed inside the save debounce
            a.push(zone)
            b.pull(zone)
            // Saved first: nothing stale is pending after the restart. Acknowledged first: the old title overwrites v2.
            (b.database.tasks[0].title == "v2") shouldBe flushFirst
        }
    }

    @Test fun newerVersionRecordsHoldBackTheEngineState() {
        val zone = FakeCloudZone()
        FakeDevice(Fixture.fullDatabase(), 0xAu).push(zone)
        val newer = zone.records.values.first { it.record.type == EntityType.task }.record.copy(schemaVersion = newerVersion)
        zone.overwrite(newer)
        val b = FakeDevice(emptyDatabase, 0xBu)
        b.pull(zone)
        b.token shouldBe 0 // not acknowledged: fetched again (an updated app then applies it)
        expect(b.database.hasLiveContent && b.database.tasks.none { it.id.uuidString == newer.name })
        expect(CloudRecordBatch(emptyList(), unknownTypeNames = listOf("X")).holdsBackState) // unknown record types count too
        expect(!CloudRecordBatch(Fixture.fullDatabase().cloudRecords()).holdsBackState)
    }

    @Test fun aConflictWithAnUnmergeableServerCopyDoesNotLoop() {
        val zone = FakeCloudZone()
        val a = FakeDevice(Fixture.fullDatabase(), 0xAu)
        a.push(zone)
        val newer = zone.records.values.first { it.record.type == EntityType.task }.record.copy(schemaVersion = newerVersion)
        zone.overwrite(newer) // another device, newer app
        a.editTask(a.database.tasks.indexOfFirst { it.id.uuidString == newer.name }, 1_000) { copy(title = "Edited on the old app") }
        a.push(zone) // conflict → server copy rejected → not re-sent (push settles)
        a.unmergeable shouldBe setOf(newer.name)
        zone.records.getValue(newer.name).record.schemaVersion shouldBe newerVersion
        a.pending() shouldBe emptyList()
    }
}

class CloudSyncIncrementalTests {
    /** The full fixture plus a tombstone, an edited entity with field clocks, unknown keys and unknown override payloads. */
    private fun variedDatabase(): TabulaDatabase {
        val base = Fixture.fullDatabase()
        val clock = HybridLogicalClock(0xC1u).also { it.receive(base.latestTimestamp, at(0)) }
        val lesson = base.lessons[0]
        val task = base.tasks[0]
        val payloads = listOf(
            jsonObject("kind" to "futureKind", "ratio" to -0.0), jsonObject("kind" to "futureKind", "ratio" to 0.5, "big" to 1e300),
            jsonObject("kind" to "futureKind", "count" to -12, "huge" to Long.MAX_VALUE),
            jsonObject("kind" to "futureKind", "list" to listOf(0, JSONValue.Null, true, "-0")),
        )
        return base.copy(
            tasks = base.tasks.with(0) {
                MutationStamper.stamp(this, copy(title = "Úloha 3 – \"quoted\" \\ back/slash\n\u0001 🎒 e\u0301"), clock, at(60_000))
            },
            exams = base.exams.with(1) { MutationStamper.delete(this, clock, at(61_000)) },
            overrides = base.overrides + payloads.mapIndexed { index, payload ->
                base.overrides[0].copy(id = SyncFixture.id(900L + index), change = OverrideChange.Unknown(payload))
            },
            absences = listOf(
                Absence(EntityMeta.created(at = base.latestTimestamp), lesson.timetableID, lesson.id, date("2025-10-06"), lesson.subjectID, LessonType.seminar),
            ),
            grades = listOf(
                Grade(SyncFixture.id(950), EntityMeta.created(at = base.latestTimestamp), lesson.timetableID, lesson.subjectID, "Test", 150, date = date("2026-10-06")),
            ),
            unknownFields = UnknownFields()
                .withFields(EntityUnknownFields(mapOf("futureField" to jsonOf("from a newer app"))), EntityType.subject, base.subjects[0].id.uuid)
                .withFields(
                    EntityUnknownFields(children = mapOf("subtasks" to mapOf(task.subtasks[0].id.uuid to mapOf("futureChild" to jsonOf(7))))),
                    EntityType.task, task.id.uuid,
                ),
        )
    }

    /** Every payload is canonical (parse → encode gives the same bytes), for every entity type. */
    @Test fun recordsAreCanonicalForEveryEntityType() {
        val records = variedDatabase().cloudRecords()
        records.map { it.type }.toSet() shouldBe EntityType.entries.toSet()
        for (record in records) TabulaJSON.encodeToString(SyncJSONParser.parse(record.payload.bytes)) shouldBe
            String(record.payload.bytes).replace("\"ratio\":-0}", "\"ratio\":0}") // a hand-made -0.0
    }

    @Test fun namedRecordsEqualTheMatchingSubsetOfTheFullBuild() {
        val database = variedDatabase()
        val full = database.cloudRecords()
        val wanted = full.filterIndexed { index, _ -> index % 3 == 0 }
        val lowercase = full.last().name.lowercase()
        database.cloudRecords(named = wanted.map { it.name } + listOf("not-a-uuid", UUID.randomUUID().uuidString, lowercase)) shouldBe
            wanted.associateBy { it.name }
        val source = CloudRecordSource(database)
        for (record in full) source.record(record.name) shouldBe record
        source.record(lowercase) shouldBe null // record names are the canonical uppercase strings
        source.record("") shouldBe null
    }

    @Test fun indexEqualsTheFullBuildAndEncodesOnlyWhatChanged() {
        val database = variedDatabase()
        val index = CloudRecordIndex()
        val first = index.records(database)
        first.map { it.record } shouldBe database.cloudRecords()
        expect(first.all { it.hash == it.record.payloadHash } && index.lastEncodedCount == first.size)
        index.records(database) shouldBe first
        index.lastEncodedCount shouldBe 0

        // One edited entity, one changed unknown-keys entry, one new entity.
        val clock = HybridLogicalClock(0xC2u).also { it.receive(database.latestTimestamp, at(0)) }
        val changed = database.copy(
            lessons = database.lessons.with(2) { MutationStamper.stamp(this, copy(room = "B 12"), clock, at(70_000)) },
            tasks = database.tasks + SyncFixture.task(SyncFixture.taskID(4242), clock = clock, at = 71_000),
            unknownFields = database.unknownFields.withFields(
                EntityUnknownFields(mapOf("futureField" to jsonOf("changed"))), EntityType.subject, database.subjects[0].id.uuid,
            ),
        )
        index.records(changed).map { it.record } shouldBe changed.cloudRecords()
        index.lastEncodedCount shouldBe 3
        // Removed entities leave the index; a schema version change rebuilds everything.
        val removed = changed.copy(tasks = changed.tasks.dropLast(1))
        index.records(removed).map { it.record } shouldBe removed.cloudRecords()
        index.lastEncodedCount shouldBe 0
        val rebuilt = index.records(removed.copy(schemaVersion = 2))
        expect(index.lastEncodedCount == rebuilt.size && rebuilt.all { it.record.schemaVersion == 2 })
    }

    @Test fun hashedPendingEqualsThePlainPending() {
        val database = variedDatabase()
        val hashed = CloudRecordIndex().records(database)
        val ledger = CloudSyncLedger(serverHashes = hashed.filterIndexed { index, _ -> index % 2 == 0 }.associate { it.record.name to it.hash })
        val skipping = setOf(hashed[1].record.name)
        ledger.pendingHashed(hashed, skipping) shouldBe ledger.pending(database.cloudRecords(), skipping)
    }

    /** 5 000 tasks + 2 000 lessons, all on the server; one task edited → the scan returns exactly that record without encoding the others. */
    @Test fun oneEditInALargeDatabaseIsOneIncrementalRecord() {
        val database = SyncPerformanceTests.largeDatabase()
        val index = CloudRecordIndex()
        val all = index.records(database)
        val ledger = CloudSyncLedger(serverHashes = all.associate { it.record.name to it.hash })
        ledger.pendingHashed(all) shouldBe emptyList()
        val clock = HybridLogicalClock(0xC3u).also { it.receive(database.latestTimestamp, at(0)) }
        val edited = database.copy(
            tasks = database.tasks.with(2_500) { MutationStamper.stamp(this, copy(title = "Edited on this phone"), clock, at(90_000)) },
        )
        val start = System.nanoTime()
        val pending = ledger.pendingHashed(index.records(edited))
        expect(System.nanoTime() - start < 1_000_000_000)
        pending shouldBe listOf(edited.cloudRecord(edited.tasks[2_500]))
        index.lastEncodedCount shouldBe 1
    }
}

class SyncPerformanceTests {
    companion object {
        /** A heavy user's database. Every subject, lesson and task was edited once after creation. */
        fun largeDatabase(): TabulaDatabase {
            val ids = SequentialIDGenerator(0x9E)
            val created = SyncFixture.hlc(0, node = 0xABCDEFu)
            val edited = SyncFixture.hlc(60_000, node = 0xABCDEFu)
            fun meta(changed: String) = EntityMeta(created, edited, fieldClocks = mapOf(changed to edited))
            val timetable = Timetable(
                ids.next(), EntityMeta.created(at = created), "Uni", timeStructure = TimeStructure.FreeForm(90), fieldVisibility = FieldVisibility.all,
                density = Density.compact,
            )
            val subjects = List(40) {
                Subject(ids.next(), meta("name"), timetable.id, "Subject $it", color = sk.simondev.tabula.core.theme.ColorValue.black, defaultRoom = "R$it")
            }
            val lessons = List(2_000) {
                Lesson(
                    ids.next(), meta("room"), timetable.id, subjects[it % 40].id, LessonOccurrenceRule.every(Weekday.entries[it % 5]),
                    LessonSlot.Time(LocalTime.of(480 + it % 8 * 60)!!, LocalTime.of(525 + it % 8 * 60)!!), room = "Room $it", teacher = "Teacher ${it % 30}",
                    lessonType = LessonType.lecture, notes = if (it % 3 == 0) "Bring the lab coat and the notebook" else null, bringList = listOf("Notebook"),
                )
            }
            val tasks = List(5_000) {
                TaskItem(
                    ids.next(), meta("completedAt"), "Exercise $it on page ${it % 300}", subjectID = subjects[it % 40].id, timetableID = timetable.id,
                    due = TaskDue.DateTime(LocalDate.of(2026, 10, 1 + it % 28)!!, time("08:00")), notes = if (it % 2 == 0) "Remember to show the working" else null,
                    completedAt = if (it % 3 == 0) Fixture.now else null,
                    subtasks = if (it % 4 == 0) List(3) { step -> Subtask(ids.next(), EntityMeta.created(at = created), "Step $step", sortIndex = step) } else emptyList(),
                )
            }
            return TabulaDatabase(
                settings = AppSettings(meta = EntityMeta.created(at = created)), timetables = listOf(timetable), subjects = subjects, lessons = lessons, tasks = tasks,
            )
        }
    }

    @Test fun largeDatabaseLoadAndSaveUnderOneSecond() = SyncTempDirectory().use { dir ->
        val db = largeDatabase()
        val repository = FileRepository(dir.directory)
        repository.save(db) // creates the file the next save rotates
        // Best of 5 rounds (the budget is about capability, not scheduler noise of a parallel test run).
        val best = (1..5).minOf {
            val start = System.nanoTime()
            repository.save(db)
            FileRepository(dir.directory).load() shouldBe db.canonicalized()
            (System.nanoTime() - start) / 1_000_000
        }
        println("SyncPerformance: load+save $best ms, ${dir.file("tabula.json").length() / 1024} KiB")
        expect(best < 1_000, "$best ms")
    }
}
