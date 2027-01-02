package sk.simondev.tabula.core.imports

import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.model.AppSettings
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.SequentialIDGenerator
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.core.theme.ColorValue

/** Calendar files read by the real Swift engine (`tools/golden/…/ics.swift`). */
class ICSGoldenTests {
    private fun lines(data: ByteArray, zone: String): List<String> = try {
        val result = ICSImport.result(data, Fixture.zone(zone), Fixture.date("2026-12-28"), listOf("sk"), "Import", "Bez vyučovania")
        listOf("J|" + String(ShareCodec.canonicalJSON(result.payload))) + result.notices.map { "N|${it.text}" } + 
            result.occurrences.firstOrNull().let { Golden.line("O", result.occurrences.size, it?.date, it?.start) } + singles(result)
    } catch (e: ICSImportError) {
        listOf("E|" + e.rawValue)
    }

    /** The student's own subjects an exam may name. */
    private val subjectLists = listOf(
        listOf("Matematika", "Fyzika", "Chémia", "Lineárna algebra", "Lineárna algebra a geometria", "IT", "M", "Dejepis", "Fyzikálna chémia", "Právo"),
        listOf("Fyzika", "Fyzikum", "Biológia", "Biologie", "Ekonómia", "Ekonomika", "История", "数学", "Café", "Cafe\u0301", "Anglický jazyk", "Nemecký jazyk"),
        listOf("Lab", "a b", "Informatika", "Informačné systémy", "Tělesná výchova", "Фізика", "Straße", "2", "Matematika 2", "Algebra lineárna"),
    )

    /** One-time events, the payloads of several choices, and the exams added to a timetable of the student. */
    private fun singles(result: ICSImportResult): List<String> {
        if (result.singles.isEmpty()) return emptyList()
        fun payload(choices: List<ICSSingleChoice>) = try {
            result.payload(choices).let { if (it == result.payload) "=" else String(ShareCodec.canonicalJSON(it)) }
        } catch (e: ICSImportError) {
            "E." + e.rawValue
        }
        val lines = result.singles.mapTo(ArrayList()) { Golden.line("S", it.date, it.start, it.end, it.subject, it.lessonType, it.room, it.examKind, it.suggestion) }
        lines += "P|" + payload(result.suggestedChoices)
        for (pattern in 0..2) {
            val text = payload(result.singles.indices.map { ICSSingleChoice.entries[(it + pattern) % 3] })
            lines += "C|" + if (text.length < 20) text else
                MessageDigest.getInstance("SHA-256").digest(Normalizer.normalize(text, Normalizer.Form.NFC).toByteArray()).joinToString("") { "%02x".format(it) }
        }
        val exams = result.draft(result.singles.map { ICSSingleChoice.exam }).exams
        subjectLists.forEachIndexed { number, names ->
            // One of them was typed by the student before, in capitals.
            val own = SharePayloadV1(
                ShareTimetable("Own", timeStructure = ShareTimeStructure.FreeForm(45)), names.map { ShareSubject(it, color = ColorValue.black) }, includesTasks = true,
                exams = listOf(ShareExam(exams[0].title.uppercase(), date = exams[0].date, start = exams[0].start)),
            )
            val ids = SequentialIDGenerator(0x1C5)
            val clock = HybridLogicalClock(0x1C5u)
            val now = Instant.ofEpochSecond(1_800_000_000)
            val imported = ShareImport.materialize(own, ids, clock, now)
            val database = imported.inserted(TabulaDatabase(settings = AppSettings.untouchedDefaults))
            fun add(database: TabulaDatabase) = calendarExams(exams, imported.timetable.id, database, ids, clock, now)
            val first = add(database)
            val subjects = first.exams.map { exam -> imported.subjects.indexOfFirst { it.id == exam.subjectID }.let { if (it < 0) "-" else "$it" } }
            if (number == 0) first.exams.zip(subjects) { exam, subject ->
                lines += Golden.line("X", exam.id, exam.title, subject, exam.kind, exam.date, exam.start, exam.end, exam.room)
            }
            lines += Golden.line("Y", number, subjects, first.skipped, add(database.copy(exams = database.exams + first.exams)).skipped)
        }
        return lines
    }

    /** Swift keeps the file's form of an accent, we store NFC. */
    private fun nfc(lines: List<String>) = lines.joinToString("\n") { Normalizer.normalize(it, Normalizer.Form.NFC) }

    @Test fun filesEqualSwift() {
        val cases = Golden.sections("ics.json").filterKeys { !it.startsWith("zone|") }
        cases.size shouldBe 15
        for ((key, expected) in cases) {
            val (name, zone) = key.split("|")
            expect(nfc(lines(Golden.file("ics/$name.ics"), zone)) == nfc(expected), "$key\n${nfc(expected)}\n${nfc(lines(Golden.file("ics/$name.ics"), zone))}")
        }
    }

    /** Known or not, and the converted time. The identifiers in the notice may be spelled differently ("GMT+0200", "GMT+02:00"). */
    @Test fun zoneNamesEqualSwift() {
        fun plain(lines: List<String>) = lines.map { it.substringBefore('(') }
        val differences = Golden.sections("ics.json").filterKeys { it.startsWith("zone|") }.filter { (key, expected) ->
            val event = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\nDTSTART;TZID=\"${key.removePrefix("zone|")}\":20270707T080000\nDURATION:PT1H\nEND:VEVENT\nEND:VCALENDAR"
            plain(lines(event.toByteArray(), "Pacific/Kiritimati").filter { !it.startsWith("J") }) != plain(expected)
        }
        // "BST" is Bangladesh in ICU and Britain on a Mac: unknown here, with the notice. The other two are no real zones.
        differences.keys shouldBe setOf("zone|BST", "zone|ROC", "zone|Factory")
    }

    @Test fun damagedFilesEqualSwift() {
        val cases = Golden.sections("ics-fuzz.json")
        expect(cases.size > 350)
        compare(cases)
    }

    /** Calendars full of exams; `TABULA_ICS=<file>` runs a longer list made with `run.sh ics <n> <seed> <file>`. */
    @Test fun examCalendarsEqualSwift() {
        val cases = System.getenv("TABULA_ICS")?.let { TabulaJSON.decode(Decode.map(Decode.list(Decode.string)), File(it).readBytes()) }
            ?: Golden.sections("ics-exams-fuzz.json")
        expect(cases.values.count { lines -> lines.any { it.startsWith("X|") } } > cases.size / 2)
        compare(cases)
    }

    private fun compare(cases: Map<String, List<String>>) {
        val budget = FailureBudget()
        for ((key, expected) in cases) {
            val data = Base64.getDecoder().decode(key)
            val found = lines(data, "Europe/Bratislava")
            if (nfc(found) != nfc(expected)) budget.record("${String(data)}\nSwift: ${nfc(expected)}\nKotlin: ${nfc(found)}\n")
        }
        budget.verify()
    }
}
