package sk.simondev.tabula.core.export

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.share.ShareDeflate
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.core.support.prefixCharacters

/** A minimal Excel workbook with one sheet, written by hand (no dependency). */
object XLSXExport {
    fun data(rows: List<ExportRow>, labels: ExportLabels, sheetName: String = "Sheet1"): ByteArray = Zip.archive(parts(rows, labels, sheetName))

    private const val declaration = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
    private const val mainNS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    private const val relNS = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val docRel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val columns = "ABCDEFG" // shortcut: 7 fixed columns; a 27th needs two-letter references.

    internal fun parts(rows: List<ExportRow>, labels: ExportLabels, sheetName: String): List<Pair<String, ByteArray>> {
        val contentTypes = declaration +
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
            """<Default Extension="xml" ContentType="application/xml"/>""" +
            """<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""" +
            """<Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""" +
            """<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>""" +
            "</Types>"
        val rootRels = declaration + """<Relationships xmlns="${relNS}">""" +
            """<Relationship Id="rId1" Type="${docRel}/officeDocument" Target="xl/workbook.xml"/></Relationships>"""
        val workbook = declaration + """<workbook xmlns="${mainNS}" xmlns:r="${docRel}"><sheets>""" +
            """<sheet name="${escape(sanitizedSheetName(sheetName))}" sheetId="1" r:id="rId1"/></sheets></workbook>"""
        val workbookRels = declaration + """<Relationships xmlns="${relNS}">""" +
            """<Relationship Id="rId1" Type="${docRel}/worksheet" Target="worksheets/sheet1.xml"/>""" +
            """<Relationship Id="rId2" Type="${docRel}/styles" Target="styles.xml"/></Relationships>"""
        // Column A is widened so a formatted date never shows as "####" at the default width.
        val sheet = StringBuilder(
            """$declaration<worksheet xmlns="$mainNS"><cols><col min="1" max="1" width="12" customWidth="1"/></cols><sheetData>""",
        )
        sheet.append("""<row r="1">""")
        labels.header.forEachIndexed { column, value -> sheet.append(textCell("${columns[column]}1", value)) }
        sheet.append("</row>")
        rows.forEachIndexed { index, row ->
            val number = index + 2
            val cells = labels.cells(row)
            val serial = serialDay(row.date)
            sheet.append("""<row r="$number">""")
            sheet.append(if (serial != null) numberCell("A$number", CellStyle.date, serial.toString()) else textCell("A$number", cells[0]))
            sheet.append(numberCell("B$number", CellStyle.time, dayFraction(row.start)))
            sheet.append(numberCell("C$number", CellStyle.time, dayFraction(row.end)))
            for (column in 3 until cells.size) sheet.append(textCell("${columns[column]}$number", cells[column]))
            sheet.append("</row>")
        }
        sheet.append("</sheetData></worksheet>")
        // The styles part goes last so the earlier parts keep their archive positions.
        return listOf(
            "[Content_Types].xml" to contentTypes, "_rels/.rels" to rootRels, "xl/workbook.xml" to workbook,
            "xl/_rels/workbook.xml.rels" to workbookRels, "xl/worksheets/sheet1.xml" to sheet.toString(), "xl/styles.xml" to styles,
        ).map { (name, text) -> name to text.toByteArray() }
    }

    // Styles and typed cells

    /** Indices into `cellXfs`. */
    internal enum class CellStyle { general, date, time, formulaLikeText }

    private const val dateFormatID = 164
    private const val timeFormatID = 165

    private val styles = declaration + """<styleSheet xmlns="${mainNS}">""" +
        """<numFmts count="2"><numFmt numFmtId="${dateFormatID}" formatCode="yyyy-mm-dd"/>""" +
        """<numFmt numFmtId="${timeFormatID}" formatCode="hh:mm"/></numFmts>""" +
        """<fonts count="1"><font><sz val="11"/><name val="Calibri"/><family val="2"/></font></fonts>""" +
        """<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>""" +
        """<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>""" +
        """<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>""" +
        """<cellXfs count="4">""" +
        """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>""" +
        """<xf numFmtId="${dateFormatID}" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""" +
        """<xf numFmtId="${timeFormatID}" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>""" +
        """<xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0" quotePrefix="1"/>""" +
        "</cellXfs>" +
        """<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>""" +
        "</styleSheet>"

    private const val serialEpochOffset = 25_569

    /** Excel's day number (1900 system with its false leap day), or null before 1900. */
    internal fun serialDay(date: LocalDate): Int? {
        val days = date.daysSinceEpoch + serialEpochOffset // 61 = 1900-03-01
        return (if (days < 61) days - 1 else days).takeIf { it >= 1 }
    }

    internal fun dayFraction(time: LocalTime): String =
        if (time == LocalTime.midnight) "0.0" else TabulaJSON.number(time.minuteOfDay.toDouble() / LocalTime.minutesPerDay)

    private fun numberCell(reference: String, style: CellStyle, value: String): String =
        """<c r="$reference" s="${style.ordinal}"><v>$value</v></c>"""

    private fun textCell(reference: String, value: String): String {
        val style = if (CSVExport.startsLikeFormula(value)) """ s="${CellStyle.formulaLikeText.ordinal}"""" else ""
        return """<c r="$reference"$style t="inlineStr"><is><t xml:space="preserve">""" + escape(value) + "</t></is></c>"
    }

    /** Characters that XML 1.0 does not allow are left out. */
    internal fun escape(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                c == '"' -> out.append("&quot;")
                c == '\'' -> out.append("&apos;")
                c == '\t' || c == '\n' || c == '\r' -> out.append(c)
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> {}
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    internal fun sanitizedSheetName(name: String): String {
        // Excel rejects a name that starts or ends with an apostrophe and the reserved name "History".
        val cleaned = name.filter { it !in "[]:*?/\\" }.prefixCharacters(31).trim('\'')
        return if (cleaned.lowercase() == "history") cleaned + "_" else cleaned.ifEmpty { "Sheet1" }
    }
}

/**
 * A minimal ZIP writer (PKWARE APPNOTE 4.3): local headers, central directory, end record. Each entry is compressed when that
 * is smaller, else stored. Own code because timestamps must be fixed (1980-01-01 00:00) and the bytes equal those of iOS.
 */
internal object Zip {
    fun archive(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        val central = ByteArrayOutputStream()
        for ((entryName, bytes) in entries) {
            val name = entryName.toByteArray()
            val deflated = ShareDeflate.compress(bytes).takeIf { it.size < bytes.size }
            val payload = deflated ?: bytes
            // version needed 2.0, flags 0, method, DOS time 00:00, DOS date 1980-01-01, CRC, sizes, name length.
            val common = ByteArrayOutputStream()
            common.le16(20); common.le16(0); common.le16(if (deflated != null) 8 else 0); common.le16(0); common.le16(0x21)
            common.le32(crc32(bytes)); common.le32(payload.size.toLong()); common.le32(bytes.size.toLong()); common.le16(name.size)
            val offset = out.size().toLong()
            out.le32(0x0403_4B50); common.writeTo(out); out.le16(0); out.write(name); out.write(payload)
            central.le32(0x0201_4B50); central.le16(20); common.writeTo(central)
            repeat(4) { central.le16(0) }; central.le32(0) // extra, comment, disk, attributes
            central.le32(offset); central.write(name)
        }
        val centralOffset = out.size().toLong()
        central.writeTo(out)
        out.le32(0x0605_4B50); out.le16(0); out.le16(0); out.le16(entries.size); out.le16(entries.size)
        out.le32(central.size().toLong()); out.le32(centralOffset); out.le16(0)
        return out.toByteArray()
    }

    fun crc32(bytes: ByteArray): Long = CRC32().also { it.update(bytes) }.value

    private fun ByteArrayOutputStream.le16(value: Int) { write(value); write(value shr 8) }
    private fun ByteArrayOutputStream.le32(value: Long) { for (shift in 0..24 step 8) write((value shr shift).toInt()) }
}
