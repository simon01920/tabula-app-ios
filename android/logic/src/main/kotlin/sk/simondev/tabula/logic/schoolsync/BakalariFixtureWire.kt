package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.delay
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.core.bakalari.BakalariWeekKind
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.jsonOf
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Answers like the Bakaláři finder and one school's public timetable, without a network: for the screenshot routes and seed runs of debug builds (release
 * builds do not contain it) and for tests. Every answer is made up here in Bakaláři's shapes (SCHOOL_SYNC_BAKALARI §1) with the invented names of the core
 * fixtures: no real school, town list, person or address. [mode]: the case a screen shows.
 */
class BakalariFixtureWire(private val today: LocalDate, private val mode: Mode = Mode.published, private val delay: Duration = 150.milliseconds) : BakalariWire {
    enum class Mode {
        published,
        /** This week and next week are not published: the week question. */
        noDatedWeeks,
        /** The school answers with its sign-in page. */
        signIn,
        /** No public class timetable (404). */
        notPublished,
        /** The permanent week has no lesson (holidays). */
        empty,
        offline,
    }

    override suspend fun send(request: BakalariRequest): BakalariAnswer {
        if (delay > Duration.ZERO) delay(delay)   // a visible spinner, as on a real connection
        if (mode == Mode.offline) throw IOException("offline")
        if (request.school == null) {
            fun town(name: String, count: Int) = mapOf("name" to name, "schoolCount" to count)
            if (request.url.endsWith("/municipality")) {
                return json(listOf(town("", 2), town(town, 3), town("Dolní Vzorovice", 1), town("Ukázkov n. Vltavou", 1), town("Příkladná Lhota", 2)))
            }
            fun school(id: Int, name: String, url: String) = mapOf("id" to "ZZVZOR000$id", "name" to name, "schoolUrl" to url)
            return json(
                mapOf(
                    "name" to town,
                    "schools" to listOf(
                        school(1, schoolName, address), school(2, "Základní škola Vzorov, Příkladová 3", "https://zs-vzorov.example:4443/bakaweb/"),
                        school(3, "Střední odborná škola Vzorov", "http://sos-vzorov.example/"),
                    ),
                ),
            )
        }
        if (mode == Mode.signIn) return html("""<form><input type="password" name="pwd"></form>""")
        if (mode == Mode.notPublished) return BakalariAnswer(404)
        // …/Timetable/Public/<kind>/Class/<id>, else the class list.
        val parts = request.url.split('/')
        val kind = BakalariWeekKind.entries.firstOrNull { it.rawValue == parts[parts.size - 3] } ?: return page(null, null)
        if (classes.none { it.first == parts.last() } || kind != BakalariWeekKind.permanent && mode == Mode.noDatedWeeks) return BakalariAnswer(404)
        return page(parts.last(), week(kind))
    }

    private fun json(value: Any) = BakalariAnswer(200, body = TabulaJSON.encode(jsonOf(value)))
    private fun html(text: String) = BakalariAnswer(200, body = text.toByteArray())

    private fun page(selected: String?, week: Map<String, Any>?): BakalariAnswer {
        val options = classes.joinToString("") { (id, name) -> """<option value="$id"${if (id == selected) " selected" else ""}>$name</option>""" }
        val radios = BakalariWeekKind.entries.joinToString("") { """<input type="radio" name="options" value="${it.rawValue}">""" }
        val data = week?.let { "<script>const timetableData = ${TabulaJSON.encodeToString(jsonOf(it))};</script>" }.orEmpty()
        return html("""<html><body><select id="selectedClass"><option></option>$options</select>$radios$data</body></html>""")
    }

    private class Lesson(val subject: String, val short: String, val teacher: String, val room: String, val groups: String = "", val cycles: List<String> = emptyList())

    /** One week as `timetableData`: this week (cycle week "L") with a cancelled and a substituted lesson, next week ("S") plain. */
    private fun week(kind: BakalariWeekKind): Map<String, Any> {
        val monday = today.adding(days = 1 - today.weekday.rawValue + if (kind == BakalariWeekKind.next) 7 else 0)
        val cycle = if (kind == BakalariWeekKind.next) "S" else "L"
        val isPermanent = kind == BakalariWeekKind.permanent
        return mapOf(
            "Hours" to periods.map { (caption, begin, end) -> mapOf("Caption" to caption, "BeginTime" to begin, "EndTime" to end) },
            "Days" to listOf("po", "út", "st", "čt", "pá").mapIndexed { day, abbrev ->
                val date = monday.adding(days = day)
                val slots = periods.mapIndexed { period, (_, begin, end) ->
                    val lessons = if (mode == Mode.empty) emptyList() else lessons[day].getOrNull(period).orEmpty()
                    val isCancelled = kind == BakalariWeekKind.actual && day == 2 && period == 2
                    val isSubstituted = kind == BakalariWeekKind.actual && day == 3 && period == 0
                    mapOf("Atoms" to lessons.filter { isPermanent || it.cycles.isEmpty() || cycle in it.cycles }.map {
                        mapOf(
                            "Type" to if (isCancelled) "removed" else "atom", "SubjectText" to it.subject, "SubjectAbbrev" to it.short,
                            "TeacherFullname" to if (isSubstituted) "Mgr. Karel Vzorek" else it.teacher, "Room" to it.room, "GroupsNames" to it.groups,
                            "CycleAbbreviations" to if (isPermanent) it.cycles else emptyList(), "Begin" to "$begin:00", "End" to "$end:00",
                            "HasChanged" to (isCancelled || isSubstituted), "InfoChangeCode" to if (isCancelled) 0 else if (isSubstituted) 1 else 2,
                        )
                    })
                }
                mapOf("DayAbbrev" to abbrev, "Date" to if (isPermanent) "" else "${date.day}.${date.month}.", "DayOff" to false, "DayOffName" to "", "Hours" to slots)
            },
        )
    }

    companion object {
        const val town = "Vzorov"
        const val schoolName = "Gymnázium Vzorové, Vzorov, Ukázková 12"
        const val address = "https://bakalari.gymnazium-vzorove.example/"
        private val classes = listOf("ZA" to "1.A", "ZB" to "2.A", "ZC" to "2.B", "ZD" to "10.A")

        private val periods = listOf(
            Triple("1", "8:00", "8:45"), Triple("2", "8:55", "9:40"), Triple("3", "10:00", "10:45"), Triple("4", "10:55", "11:40"), Triple("5", "11:50", "12:35"),
            Triple("6", "12:45", "13:30"),
        )

        private val maths = listOf(Lesson("Matematika", "M", "Mgr. Jana Vzorová", "12"))
        private val czech = listOf(Lesson("Český jazyk", "Čj", "Mgr. Petr Ukázka", "12"))
        private val english = listOf(
            Lesson("Anglický jazyk", "Aj", "Mgr. Eva Příkladná", "21", groups = "A1"), Lesson("Anglický jazyk", "Aj", "Mgr. Karel Vzorek", "22", groups = "A2"),
        )
        private val history = listOf(Lesson("Dějepis", "D", "Mgr. Petr Ukázka", "14"))
        private val sport = listOf(Lesson("Tělesná výchova", "Tv", "Mgr. Karel Vzorek", "TV"))
        private val physics = Lesson("Fyzika", "F", "RNDr. Josef Ukázal", "Lab")
        private val chemistry = Lesson("Chemie", "Ch", "RNDr. Josef Ukázal", "Lab")
        private val biology = listOf(Lesson("Biologie", "Bi", "Mgr. Eva Příkladná", "Lab"))
        private val geography = listOf(Lesson("Zeměpis", "Z", "Mgr. Karel Vzorek", "14"))
        private val computing = listOf(Lesson("Informatika", "Inf", "Ing. Lucie Vzorná", "PC"))
        /** Physics in "L" weeks, chemistry in "S" weeks. */
        private val alternating = listOf(
            Lesson(physics.subject, physics.short, physics.teacher, physics.room, cycles = listOf("L")),
            Lesson(chemistry.subject, chemistry.short, chemistry.teacher, chemistry.room, cycles = listOf("S")),
        )

        /** Per day, Monday to Friday, and period. */
        private val lessons = listOf(
            listOf(maths, czech, english, history, sport),
            listOf(listOf(physics), maths, biology, czech, alternating),
            listOf(english, geography, maths, computing),
            listOf(czech, listOf(chemistry), history, maths, sport, sport),
            listOf(biology, english, maths, geography),
        )
    }
}
