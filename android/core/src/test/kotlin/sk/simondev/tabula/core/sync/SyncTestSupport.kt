package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant

// Helpers for the sync/repository tests, the port of SyncTestSupport.swift.

/** A unique scratch directory; [use] removes it. */
class SyncTempDirectory : AutoCloseable {
    val directory: File = Files.createTempDirectory("tabula-sync").toFile()
    fun file(name: String) = File(directory, name)
    fun write(data: ByteArray, name: String) = file(name).writeBytes(data)
    fun read(name: String): Data? = file(name).takeIf { it.exists() }?.let { Data(it.readBytes()) }
    fun exists(name: String): Boolean = file(name).exists()
    override fun close() {
        directory.deleteRecursively()
    }
}

/** A [DiskFileSystem] that "crashes" (throws, doing nothing) on the n-th `replaceItem` or `write`/`linkItem` call. */
class SyncCrashingFileSystem(private val crashOnReplace: Int? = null, private val crashOnWrite: Int? = null) :
    RepositoryFileSystem by DiskFileSystem() {
    private val base = DiskFileSystem()
    private var replaceCalls = 0
    private var writeCalls = 0

    private fun crashIf(crash: Boolean) {
        if (crash) throw IOException("simulated crash")
    }

    override fun write(data: ByteArray, to: File) {
        crashIf(++writeCalls == crashOnWrite)
        base.write(data, to)
    }

    override fun replaceItem(at: File, withItemAt: File) {
        crashIf(++replaceCalls == crashOnReplace)
        base.replaceItem(at, withItemAt)
    }

    override fun linkItem(at: File, to: File) {
        crashIf(++writeCalls == crashOnWrite)
        base.linkItem(at, to)
    }
}

object SyncFixture {
    val t0: Instant = Fixture.now

    /** `t0` + [millis]. */
    fun at(millis: Long): Instant = t0.plusMillis(millis)

    fun hlc(millis: Long, logical: UInt = 0u, node: ULong = 1u) = HLCTimestamp(t0.toEpochMilli() + millis, logical, node)

    /** A task created through the stamper on [clock] at `t0 + millis`. */
    fun task(
        id: EntityID<TaskItem>, title: String = "Task", clock: TimestampClock, at: Long = 0, subtasks: List<Subtask> = emptyList(),
        attachments: List<AttachmentRef> = emptyList(),
    ): TaskItem = MutationStamper.stamp(
        null, TaskItem(id, Fixture.meta(), title, subtasks = subtasks, attachments = attachments), clock, at(at),
    )

    fun taskID(n: Long): EntityID<TaskItem> = id(n)

    fun <T> id(n: Long, namespace: Long = 0x5E): EntityID<T> = SequentialIDGenerator(namespace, n).next()

    fun subtask(n: Long, title: String, sortIndex: Int = 0) = Subtask(id(n, 0x5B), Fixture.meta(), title, sortIndex = sortIndex)
}

/** Edits a JSON tree at a path of object keys (String) / array indices (Int). */
object SyncJSONPatch {
    fun set(tree: JSONValue, path: List<Any>, value: JSONValue): JSONValue {
        val first = path.firstOrNull() ?: return value
        val rest = path.drop(1)
        return when {
            first is String && tree is JSONValue.Object ->
                JSONValue.Object(tree.members + (first to set(tree.members[first] ?: JSONValue.Null, rest, value)))
            first is Int && tree is JSONValue.Array -> JSONValue.Array(tree.items.with(first) { set(this, rest, value) })
            else -> error("no $first in the tree")
        }
    }

    fun get(tree: JSONValue, path: List<Any>): JSONValue? = path.fold(tree as JSONValue?) { current, step ->
        if (step is Int) (current as? JSONValue.Array)?.items?.getOrNull(step) else current?.get(step as String)
    }
}
