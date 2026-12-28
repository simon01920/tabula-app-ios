package sk.simondev.tabula.core.imports

import java.text.Normalizer
import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.share.ShareCodec

/** Calendar files read by the real Swift engine (`tools/golden/…/ics.swift`). */
class ICSGoldenTests {
    private fun lines(data: ByteArray, zone: String): List<String> = try {
        val result = ICSImport.result(data, Fixture.zone(zone), Fixture.date("2026-12-28"), listOf("sk"), "Import", "Bez vyučovania")
        listOf("J|" + String(ShareCodec.canonicalJSON(result.payload))) + result.notices.map { "N|${it.text}" } + result.occurrences[0].let { "O|${result.occurrences.size}|${it.date}|${it.start}" }
    } catch (e: ICSImportError) {
        listOf("E|" + e.rawValue)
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
        val budget = FailureBudget()
        val cases = Golden.sections("ics-fuzz.json")
        expect(cases.size > 350)
        for ((key, expected) in cases) {
            val data = Base64.getDecoder().decode(key)
            val found = lines(data, "Europe/Bratislava")
            if (nfc(found) != nfc(expected)) budget.record("${String(data)}\nSwift: ${nfc(expected)}\nKotlin: ${nfc(found)}\n")
        }
        budget.verify()
    }
}
