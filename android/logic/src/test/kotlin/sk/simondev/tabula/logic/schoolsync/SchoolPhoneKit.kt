package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.Fixture
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.schoolsync.CalendarLinkApply
import sk.simondev.tabula.core.sync.DiskFileSystem
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.sync.RepositoryFileSystem
import sk.simondev.tabula.core.sync.latestTimestamp
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.secondary
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/** For the tests of every school connection: the files of one phone and what is written on them in which order. Each [Phone] is one start of the app. */
internal class SchoolPhoneKit(name: String) {
    private val folder = java.nio.file.Files.createTempDirectory("tabula-school").toFile()
    val directory = File(folder, name)
    val keys = MemoryKeys()
    val zone: ZoneId = ZoneId.of("Europe/Bratislava")
    val events = ArrayList<String>()
    /** The database as it is on disk: what survives a kill. */
    var database: TabulaDatabase = SampleScenarios.secondary().database

    fun clean() { folder.deleteRecursively() }
    fun files() = directory.listFiles().orEmpty().map { it.name }.sorted()

    /** The process was killed here. */
    class Killed : Error()

    fun killed(body: () -> Unit) = expect(runCatching(body).exceptionOrNull() is Killed)

    /** Notes every file that arrives under its name; [killAt]: the process dies when this one should (after it did [skips] times); [failAt]: the disk is full then. */
    inner class Files(private val killAt: String? = null, private val failAt: String? = null, private var skips: Int = 0) : RepositoryFileSystem by DiskFileSystem() {
        override fun replaceItem(at: File, withItemAt: File) {
            if (at.name == killAt && skips-- == 0) throw Killed()
            if (at.name == failAt) throw IOException("full")
            DiskFileSystem().replaceItem(at, withItemAt)
            events += at.name
        }
    }

    open class Phone(private val kit: SchoolPhoneKit, private val killAtFlush: Boolean = false) : SchoolSyncHost {
        override var database: TabulaDatabase? = kit.database
        override var isReadOnly = false
        override var now: Instant = CalendarContext(kit.zone, Weekday.monday).date(date("2027-01-11"), Fixture.time("07:00"))
        override val today: LocalDate get() = CalendarContext(kit.zone, Weekday.monday).localDate(now)
        override var timeZone: ZoneId = kit.zone
        override val languages = listOf("sk")
        override var isAppActive = true
        var flushes = true
        var backsUp = true
        /** Runs while the database is being saved. */
        var onFlush: suspend () -> Unit = {}

        fun hours(hours: Long) { now = now.plusSeconds(hours * 3600) }
        override suspend fun load() {}
        override fun apply(mutation: DatabaseMutation): CalendarLinkApply {
            if (isReadOnly) return CalendarLinkApply.refused
            val clock = HybridLogicalClock(0x5Cu).also { it.receive(database!!.latestTimestamp, now) }
            database = try { mutation.apply(database!!, clock, now).database } catch (error: MutationError) { return error.schoolSyncResult }
            kit.events += "apply"
            return CalendarLinkApply.applied
        }
        override suspend fun flush(): Boolean {
            if (killAtFlush) throw Killed()
            onFlush()
            if (flushes) { kit.database = database!!; kit.events += "database" }
            return flushes
        }
        override suspend fun backUp(label: String): Boolean { kit.events += "backup $label"; return backsUp }
    }
}
