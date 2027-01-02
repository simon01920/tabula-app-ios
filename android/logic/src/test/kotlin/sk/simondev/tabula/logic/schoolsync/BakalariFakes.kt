package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Golden
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.core.bakalari.BakalariSchool
import java.io.File

// Fake answers for the Bakaláři tests, with the core's invented fixtures (this week 11.–15. 1. 2027, "S"; next week "L"). No network.

internal val bakalariToday = date("2027-01-11")
internal val bakalariSchool = BakalariSchool.of("https://bakalari.gymnazium-vzorove.example/")
internal fun bakalariFixture(name: String): ByteArray = File(Golden.fixtures, "bakalari/$name").readBytes()

/** Answers by path and records every request. */
internal class BakalariFakeWire(private val respond: suspend (BakalariRequest) -> BakalariAnswer) : BakalariWire {
    val requests = ArrayList<BakalariRequest>()
    val paths: List<String> get() = requests.map { it.path }

    override suspend fun send(request: BakalariRequest): BakalariAnswer {
        requests += request
        currentCoroutineContext().ensureActive()
        return respond(request)
    }

    companion object {
        val BakalariRequest.path: String get() = "/" + url.removePrefix("https://").substringAfter('/')

        /** The finder and the invented school; [special] answers first. */
        fun school(special: (String) -> BakalariAnswer? = { null }) = BakalariFakeWire { request ->
            val path = request.path
            special(path) ?: when {
                path.endsWith("/municipality") -> "municipality.json"
                "/municipality/" in path -> "town.json"
                path.endsWith("/Timetable/Public") -> "class-list.html"
                "/Permanent/" in path -> "permanent.html"
                "/Actual/" in path -> "actual.html"
                "/Next/" in path -> "next.html"
                else -> null
            }?.let { BakalariAnswer(200, body = bakalariFixture(it)) } ?: BakalariAnswer(404)
        }
    }
}

/** The sheet of the invented school up to its preview: class 2.A, group A1. */
internal suspend fun bakalariPreviewed(wire: BakalariWire = BakalariFakeWire.school()): BakalariConnecting =
    BakalariConnecting(wire, bakalariSchool, "Gymnázium").apply {
        resume(bakalariToday)
        chooseClass("ZB", bakalariToday)
        setGroup("A1", timetable!!.divisions[0])
        confirmGroups()
    }

internal fun bakalariConnected(): BakalariConnection = runBlocking {
    val steps = bakalariPreviewed()
    BakalariConnection(bakalariSchool, "Gymnázium", steps.selection!!, steps.preview(bakalariToday).snapshot, SchoolRefreshStatus(java.time.Instant.EPOCH))
}
