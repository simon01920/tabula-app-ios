package sk.simondev.tabula.core.support

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json

import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import java.time.Instant

/** Hostile numbers in persisted data must be rejected with a [DecodingError] or tolerated, never crash. */
class HostileNumberTests {
    private data class Box(val at: Instant) : JSONEncodable {
        override fun toJSON() = jsonObject("at" to at)

        companion object : JSONDecodable<Box> {
            override fun fromJSON(json: JSONValue) = Box(json.need("at", Decode.instant))
        }
    }

    companion object {
        /** Literals that must be rejected wherever an instant is expected. */
        val invalidInstantLiterals = listOf(
            "1e300", "-1e300", "1.7976931348623157e308", "-1.7976931348623157e308", "1e309", "-1e309", "9223372036854775807", "-9223372036854775808",
            "9223372036854775808", "-9223372036854775809", "18446744073709551616", "1e19", "-1e19", "4.5e15", "253402214400000", "-62135510400001",
            "253402214399999.6", "-62135510400000.6", "\"NaN\"", "\"Infinity\"", "\"-Infinity\"", "\"1791280800000\"", "true", "[]", "{}",
        )

        /** Valid instants, with the milliseconds they decode to. */
        val validInstantLiterals = mapOf(
            "0" to 0L, "-0" to 0L, "1e-300" to 0L, "0.4" to 0L, "0.5" to 1L, "1791280800000.4" to 1_791_280_800_000, "1.7912808e12" to 1_791_280_800_000,
            "-62135510400000" to -62_135_510_400_000, "253402214399999" to 253_402_214_399_999, "253402214399999.4" to 253_402_214_399_999,
        )
    }

    private fun box(literal: String) = """{"at":$literal}"""

    @Test fun decoderRejectsOutOfRangeAndNonNumericInstants() {
        for (literal in invalidInstantLiterals) expectThrows<DecodingError>(literal) { Fixture.decode(Box, box(literal)) }
        for ((literal, millis) in validInstantLiterals) Fixture.decode(Box, box(literal)).at.toEpochMilli() shouldBe millis
    }

    @Test fun boundsAreInclusiveAndByteStable() {
        val range = TabulaJSON.millisecondsRange
        for (millis in listOf(range.first, range.last, 0, -1, 1)) json(Fixture.decode(Box, box("$millis"))) shouldBe box("$millis")
        // The bounds keep every persisted instant inside years 1…9999 in every time zone.
        for (zone in listOf("Pacific/Kiritimati", "Etc/GMT+12", "UTC")) {
            val context = CalendarContext(Fixture.zone(zone), Weekday.monday)
            expect(context.localDate(Instant.ofEpochMilli(range.first)) in LocalDate.earliest..date("0001-01-03"))
            expect(context.localDate(Instant.ofEpochMilli(range.last)) in date("9999-12-29")..LocalDate.latest)
        }
    }

    @Test fun encoderRefusesWhatTheDecoderWouldReject() {
        val range = TabulaJSON.millisecondsRange
        for (date in listOf(Instant.MAX, Instant.MIN, Instant.ofEpochMilli(range.last + 1), Instant.ofEpochMilli(range.first - 1))) {
            expectThrows<EncodingError>(date) { json(Box(date)) }
            TabulaJSON.checkedMilliseconds(date) shouldBe null
        }
        TabulaJSON.milliseconds(Instant.MAX) shouldBe range.last
        TabulaJSON.milliseconds(Instant.MIN) shouldBe range.first
        json(Box(Instant.parse("4001-01-01T00:00:00Z"))) shouldBe box("64092211200000")
    }

    /** JSON paths of every instant in [tree]. */
    private fun instantPaths(tree: JSONValue, prefix: List<Any> = emptyList()): List<List<Any>> = when (tree) {
        is JSONValue.Object -> tree.members.flatMap { (key, value) ->
            if (key in listOf("completedAt", "onboardingCompletedAt") && value is JSONValue.Integer) listOf(prefix + key) else instantPaths(value, prefix + key)
        }
        is JSONValue.Array -> tree.items.flatMapIndexed { index, value -> instantPaths(value, prefix + index) }
        else -> emptyList()
    }

    /** A backup file whose database part is [database] (manifest consistent with it). */
    private fun archive(database: ByteArray, createdAt: String = "1791280800000"): ByteArray =
        ("${BackupArchive.magicLine}\n" + """{"createdAt":$createdAt,"databaseByteCount":${database.size},"entityCounts":{},"format":"tabula.backup",""" +
            """"formatVersion":1,"schemaVersion":1,"sha256":"${TabulaSHA256.hexDigest(database)}"}""" + "\n").toByteArray() + database

    @Test fun everyInstantPathRejectsHostileNumbersThroughDecodeAndBackupImport() {
        val base = Fixture.fullDatabase()
        val db = base.copy(
            tasks = base.tasks.with(0) { copy(completedAt = Fixture.now, subtasks = subtasks.with(0) { copy(completedAt = Fixture.now) }) },
            exams = base.exams.with(0) { copy(completedAt = Fixture.now) },
        )
        val tree = db.toJSON()
        val paths = instantPaths(tree)
        expect(paths.size >= 5, "settings, tasks, subtask and exam instants: $paths")
        fun patched(path: List<Any>, literal: String) =
            TabulaJSON.encodeToString(SyncJSONPatch.set(tree, path, JSONValue.Text("__hostile__"))).replace("\"__hostile__\"", literal).toByteArray()
        TabulaDatabase.decode(patched(paths[0], (SyncJSONPatch.get(tree, paths[0]) as JSONValue.Integer).value.toString())) shouldBe db.canonicalized()
        BackupArchive.decode(archive(db.encoded())).database() shouldBe db.canonicalized()
        for (path in paths) {
            for (literal in invalidInstantLiterals) {
                val data = patched(path, literal)
                expectThrows<DecodingError>("$path = $literal") { TabulaDatabase.decode(data) }
                expectThrows<BackupArchiveError.UnreadableDatabase>("backup $path = $literal") { BackupArchive.decode(archive(data)).database() }
            }
            for (literal in validInstantLiterals.keys) {
                val decoded = TabulaDatabase.decode(patched(path, literal))
                TabulaDatabase.decode(decoded.encoded()) shouldBe decoded
            }
        }
        // The manifest's own instant.
        for (literal in invalidInstantLiterals) {
            expectThrows<BackupArchiveError.MalformedManifest>("manifest createdAt = $literal") { BackupArchive.decode(archive(db.encoded(), literal)) }
        }
    }

    /** Instants and offsets far outside years 1…9999 saturate instead of crashing. */
    @Test fun extremeDatesSaturate() {
        val context = CalendarContext(Fixture.zone("UTC"), Weekday.monday)
        context.local(Instant.MAX) shouldBe LocalDateTime(LocalDate.latest, time("23:59"))
        context.local(Instant.MIN) shouldBe LocalDateTime(LocalDate.earliest, LocalTime.midnight)
        LocalDate.latest.adding(days = 1) shouldBe LocalDate.latest
        LocalDate.earliest.adding(days = Int.MIN_VALUE) shouldBe LocalDate.earliest
        LocalDate.latest.addingIfValid(days = 1) shouldBe null
        LocalDate.earliest.addingIfValid(days = Int.MAX_VALUE) shouldBe null
        date("2026-10-07").addingIfValid(days = -1) shouldBe date("2026-10-06")
    }
}

/** Runs [body] on a thread with a small stack (iOS tests use 256 KiB; Android threads have about 1 MiB). */
fun <T> onSmallStack(body: () -> T): T {
    var result: Result<T>? = null
    Thread(null, { result = runCatching(body) }, "small", 256 * 1024).apply { start(); join() }
    return result!!.getOrThrow()
}

/** Every untrusted JSON entry point rejects input nested deeper than 64 before any recursion; everything at the limit works on a small stack. */
class NestingGuardTests {
    /** The full fixture with an unknown root field nested so that the whole document has [depth] levels. */
    private fun database(depth: Int): ByteArray =
        (String(Fixture.fullDatabase().encoded()).dropLast(1) + ",\"zzDeep\":" + "[".repeat(depth - 1) + "1" + "]".repeat(depth - 1) + "}").toByteArray()

    @Test fun nestingDepthIsIterativeAndIgnoresStrings() {
        TabulaJSON.nestingDepth(ByteArray(1_000_000) { '['.code.toByte() }, limit = 64) shouldBe 65
        TabulaJSON.nestingDepth("""{"a":"[[[[\"]]","b":[[1]]}""".toByteArray(), limit = 64) shouldBe 3
        TabulaJSON.maxNestingDepth shouldBe 64
    }

    @Test fun databaseAtTheLimitDecodesMergesAndParsesOnASmallStack() {
        val data = database(TabulaJSON.maxNestingDepth)
        TabulaJSON.nestingDepth(data, limit = 100) shouldBe 64
        val merged = onSmallStack {
            val viaFile = DatabaseFileDecoder.decode(data, MigrationChain.standard) as DatabaseFileDecoder.Outcome.Current
            SyncJSONParser.parse(data)
            SyncMerge.merge(TabulaDatabase.decode(data), viaFile.database).encoded()
        }
        expect("zzDeep" in TabulaDatabase.decode(merged).unknownFields.root)
    }

    @Test fun deeperInputIsATypedErrorNotACrash() {
        for (depth in listOf(TabulaJSON.maxNestingDepth + 1, 600, 100_000)) {
            val data = database(depth)
            val sha = TabulaSHA256.hexDigest(data)
            onSmallStack {
                expectThrows<DecodingError> { TabulaDatabase.decode(data) }
                val outcome = DatabaseFileDecoder.decode(data, MigrationChain.standard) as DatabaseFileDecoder.Outcome.Corrupt
                expect(outcome.reason is CorruptionReason.InvalidJSON)
                expectThrows<DecodingError> { SyncJSONParser.parse(data) }
                expectThrows<DecodingError> { SyncJSONParser.parse(("[".repeat(depth) + "]".repeat(depth)).toByteArray()) }
                val manifest = BackupArchive.Manifest(BackupArchive.formatName, 1, 1, Fixture.now, emptyMap(), data.size, sha)
                val file = "${BackupArchive.magicLine}\n${json(manifest)}\n".toByteArray() + data
                expectThrows<BackupArchiveError.UnreadableDatabase> { BackupArchive.decode(file).database() }
            }
        }
    }
}
