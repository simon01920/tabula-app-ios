package sk.simondev.tabula.logic.schoolsync

import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import sk.simondev.tabula.core.ais.AISProduct
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.calendar.LocalDate

/**
 * Two made-up AIS universities without a network, one AiS2 and one UIS: for the screenshot routes and seed runs of debug builds (release builds do not contain
 * them) and for tests. Every answer is built here in the shapes the core reads (SCHOOL_SYNC_AIS §3, from the open-source clients). No real university, person or
 * address (the repository is public): hosts end in `.example`, students and teachers are invented.
 */
class AISFixtureWire(private val today: LocalDate, private val mode: Mode = Mode.normal, private val delay: Duration = 120.milliseconds) : EduPageWire {
    enum class Mode {
        normal,
        /** Every signed-in read answers as a dead session. */
        sessionEnded,
        offline,
        /** The timetable has a key at its root nobody knows: refused. */
        unknownField,
        /** A lesson carries a group field: imported, the preview warns. */
        uncertain,
        /** One lesson runs in odd weeks. */
        oddWeeks,
        /** Two studies in the newest year. */
        twoStudies,
        /** The student's study ended; a new one (Mgr.) has another ID. */
        newStudy,
        /** Every answer is 503 (the system is down). */
        unavailable,
    }

    override suspend fun send(request: EduPageWireRequest, maxBytes: Int): EduPageAnswer {
        if (delay > Duration.ZERO) delay(delay)
        if (mode == Mode.offline) throw IOException("offline")
        if (mode == Mode.unavailable) return EduPageAnswer(503)
        val host = request.url.removePrefix("https://").substringBefore('/')
        val path = "/" + request.url.removePrefix("https://").substringAfter('/').substringBefore('?')
        val query = request.url.substringAfter('?', "")
        val cookie = request.headers["Cookie"]
        fun ok(text: String, headers: Map<String, String> = emptyMap()) = EduPageAnswer(200, body = text.toByteArray(), headers = headers)
        if (host == ais2.host) {
            if (path == "/ais/apps/student/sk/main.js") return ok("""x.retrieveAccessToken(){var r=new XMLHttpRequest;r.setRequestHeader("X-Demo-Key","demo-42")}""")
            if (cookie != "JSESSIONID=$ais2Session" || mode == Mode.sessionEnded) return EduPageAnswer(401)
            if (path == "/ais/rest/apps/get-access-token") return if (request.headers["X-Demo-Key"] == "demo-42") ok("", mapOf("AISAuth" to token)) else EduPageAnswer(401)
            if (request.headers["AISAuth"] != token) return EduPageAnswer(401)
            return when (path) {
                "/ais/rest/portal/student-predmety/studia" -> ok(studies())
                "/ais/rest/apps/rozvrh/data" -> ok(ais2Timetable())
                "/ais/rest/portal/student-predmety/znamky/ZL2026" -> ok(grades)
                "/ais/rest/portal/student-predmety/skusky/ZL2026/v2" -> ok(exams)
                else -> EduPageAnswer(404)
            }
        }
        if (host != uis.host) return EduPageAnswer(404)
        if (cookie != "UISAuth=$uisSession" || mode == Mode.sessionEnded) return EduPageAnswer(302, "https://${uis.host}/system/login.pl")
        return when {
            path == "/auth/" -> ok(
                "<html><body><a href=\"/auth/katalog/rozvrhy_view.pl?rozvrh_student=$student;zobraz=1;lang=sk\">Môj rozvrh</a> <a href=\"/system/logout.pl\">Odhlásiť</a></body></html>",
            )
            path != "/auth/katalog/rozvrhy_view.pl" || "rozvrh_student=$student;" !in query -> EduPageAnswer(404)
            "typ_vypisu=konani" in query -> ok(uisDated)
            else -> ok(uisTimetable())
        }
    }

    private fun studies(): String {
        fun study(id: String, name: String, sheet: String) = """{"id":"$id","name":"$name","zapisneListy":[{"id":"$sheet","akRok":"2026/2027","name":"1. ročník"}]}"""
        val first = study(study, "Aplikovaná informatika", "ZL2026")
        return """{"data":[${when (mode) {
            Mode.twoStudies -> first + "," + study(secondStudy, "Učiteľstvo matematiky", "ZL2027")
            Mode.newStudy -> study(newStudy, "Aplikovaná informatika (Mgr.)", "ZL2026")
            else -> first
        }}]}"""
    }

    private fun ais2Timetable(): String {
        fun lesson(day: Int, from: String, to: String, code: String, name: String, type: String, room: String, teacher: String, weeks: String = "TYZ", extra: String = "") =
            """{"den":$day,"casOd":"$from","casDo":"$to","predmetSkratka":"$code","predmetNazov":"$name","typ":"$type","miestnostNazov":"$room","vyucujuci":["$teacher"],"pravidelnost":"$weeks"$extra}"""
        val lessons = listOfNotNull(
            lesson(1, "08:00", "09:40", "KI/PROG1", "Programovanie 1", "RSP", "A-101", "doc. Eva Ukážková"),
            lesson(1, "10:00", "11:40", "KI/PROG1", "Programovanie 1", "RSC", "L-204", "Mgr. Peter Vzorník"),
            lesson(2, "09:00", "10:40", "KM/MAT1", "Matematika 1", "RSP", "B-12", "prof. Ivan Príkladný"),
            lesson(3, "12:00", "13:30", "JA/ANG1", "Angličtina 1", "RSS", "C-3", "Mgr. Jana Demová", extra = if (mode == Mode.uncertain) ""","skupina":"B2"""" else ""),
            if (mode == Mode.oddWeeks) lesson(4, "14:00", "15:40", "KF/FYZ1", "Fyzika 1", "RSC", "F-1", "Mgr. Jana Demová", weeks = "nepárny týždeň") else null,
        )
        return """{"data":[${lessons.joinToString(",")}]${if (mode == Mode.unknownField) ""","novyZoznam":[1]""" else ""}}"""
    }

    private val grades get() =
        """{"znamky":[{"predmetSkratka":"KI/PROG1","predmetNazov":"Programovanie 1","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":"B","hodnotenieDatum":"${today.adding(days = -5).isoString}"},""" +
            """{"predmetSkratka":"KM/MAT1","predmetNazov":"Matematika 1","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":null}]}"""

    private val exams get() =
        """[{"id":"T901","predmetSkratka":"KM/MAT1","predmetNazov":"Matematika 1","datumEn":"${today.adding(days = 7).isoString}","cas":"09:00","miestnost":"B-12","datumPrihlasenia":"${today.adding(days = -10).isoString}"},""" +
            """{"id":"T902","predmetSkratka":"KI/PROG1","predmetNazov":"Programovanie 1","datumEn":"${today.adding(days = 9).isoString}","cas":"10:00","miestnost":"A-101","datumPrihlasenia":null}]"""

    private fun uisTimetable(): String {
        fun lesson(day: Int, from: String, to: String, id: String, code: String, name: String, type: String, room: String, teacher: String) =
            """{"courseId":"$id","courseCode":"$code","courseName":"$name","dayOfWeek":"$day","startTime":"$from","endTime":"$to","room":"$room","teachers":[{"fullName":"$teacher"}],"typeName":"$type","periodicity":1}"""
        val lessons = listOf(
            lesson(1, "08:00", "09:50", "501", "B-ALG", "Algoritmy", "Prednáška", "AB-150", "doc. Eva Ukážková"),
            lesson(2, "11:00", "12:50", "502", "B-DBS", "Databázové systémy", "Cvičenie", "PC-7", "Ing. Tomáš Vzorník"),
            lesson(4, "13:00", "14:50", "503", "B-FYZ", "Fyzika", "Laboratórne cvičenie", "LAB-2", "Ing. Tomáš Vzorník"),
        )
        return """{"modificationDate":"${today.isoString}","periodicLessons":[${lessons.joinToString(",")}]}"""
    }

    private val uisDated get() = """{"blockLessons":[],"daysOff":[{"date":"${today.adding(days = 8).isoString}","name":"Dekanské voľno"}]}"""

    companion object {
        val ais2 = AISUniversity.madeUp("demo-ais2", "Univerzita Ukážková v Demove", AISProduct.ais2, "ais2.demo-univerzita.example")
        val uis = AISUniversity.madeUp("demo-uis", "Technická univerzita Príkladová", AISProduct.uis, "is.demo-technika.example")
        const val study = "S4711"
        const val secondStudy = "S4712"
        const val newStudy = "S5800"
        const val student = "104711"
        const val ais2Session = "fixture-ais2"
        const val uisSession = "fixture-uis"
        const val token = "fixture-token"

        /** The cookie the made-up sign-in page leaves. */
        fun cookie(university: AISUniversity) =
            MAISSignInPolicy.Cookie(university.product.sessionCookie, if (university.product == AISProduct.ais2) ais2Session else uisSession, university.host, "/", isSecure = true)
    }
}
