package sk.simondev.tabula.core

import java.io.File
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.DayKey
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.support.*

/** Reads `android/golden` and writes our results in its line shape (documented in tools/golden/…/main.swift). */
object Golden {
    val repo = File(System.getProperty("tabula.repo"))
    val folder = File(repo, "android/golden")
    val fixtures = File(repo, "Packages/TimetableCore/Tests/Fixtures")
    val scenarios = listOf("elementary", "secondary", "university", "preview", "secondary-en", "university-uk")

    fun file(name: String): ByteArray = File(folder, name).readBytes()
    fun text(name: String): String = String(file(name))
    fun database(scenario: String): TabulaDatabase = TabulaDatabase.decode(file("$scenario.database.json"))
    fun sections(file: String): Map<String, List<String>> = TabulaJSON.decode(Decode.map(Decode.list(Decode.string)), file(file))

    fun line(tag: String, vararg fields: Any?): String = (listOf(tag) + fields.map(::text)).joinToString("|")

    private fun text(value: Any?): String = when (value) {
        null -> ""
        is Boolean -> if (value) "1" else "0"
        is Double -> BigDecimal(value * 1e9).setScale(0, RoundingMode.HALF_UP).toPlainString()
        is Instant -> value.toEpochMilli().toString()
        is List<*> -> value.joinToString(";") { text(it) }
        is DayKey.Weekday -> "w${value.weekday.rawValue}"
        is DayKey.CycleDay -> "c${value.index}"
        is EntityID<*> -> value.uuidString
        is OpenVocabulary -> value.rawValue
        else -> value.toString()
    }

    private fun rect(r: NormalizedRect?): String = r?.let { listOf(it.x, it.y, it.width, it.height).joinToString(",") { d -> text(d) } }.orEmpty()

    fun candidate(c: ImportCandidate): List<String> =
        listOf(line("I", c.orientation, c.days.map { it.rawValue }, c.weekCycleLength, c.notices, c.languages, c.isTimed)) +
            c.periods.map { line("P", it.number, it.start, it.end, it.timeSource) } +
            c.lessons.map { l ->
                line(
                    "L", l.id, l.day.rawValue, l.period, l.span, l.times?.start, l.times?.end, l.cycleWeeks?.sorted(), l.subject, l.room,
                    l.teacher, l.building, l.lessonType, l.notes, l.sourceText, rect(l.box), l.ocrConfidence, l.confidence,
                    l.reasons.sorted(), l.alternatives.map { "${it.field}/${it.kind}=${it.values.joinToString("~")}" },
                )
            }

    fun cells(table: RecognizedTable): List<String> =
        table.lines.map { line("N", it.text, rect(it.box), rect(it.cell), rect(it.flat)) } + table.blankCells.map { line("Z", rect(it)) }

    fun assertLines(expected: List<String>, actual: List<String>, name: String) =
        assertEquals(expected.joinToString("\n"), actual.joinToString("\n"), name)
}

/** Rows of parameterised tests. */
data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** `#expect(throws: ShareError.x) { … }`: the very error. */
fun failsWith(expected: Throwable, body: () -> Unit) = assertEquals(expected, runCatching(body).exceptionOrNull())

data class Quint<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)

/** Swift `Int(rng.next() % UInt64(n))`. */
fun TestRNG.below(n: Int): Int = java.lang.Long.remainderUnsigned(next(), n.toLong()).toInt()
