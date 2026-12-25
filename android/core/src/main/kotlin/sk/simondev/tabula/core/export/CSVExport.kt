package sk.simondev.tabula.core.export

/** RFC 4180 with a UTF-8 byte order mark, which Excel needs to read the text correctly. */
object CSVExport {
    fun data(rows: List<ExportRow>, labels: ExportLabels): ByteArray =
        ("\uFEFF" + record(labels.header) + rows.joinToString("") { record(labels.cells(it)) }).toByteArray()

    internal fun record(fields: List<String>): String = fields.joinToString(",", postfix = "\r\n", transform = ::field)

    internal fun field(value: String): String {
        // Subjects can come from someone else's share code: a leading = + - @ TAB CR would run as a spreadsheet
        // formula (CSV injection), so it gets a leading apostrophe (OWASP); XLSX inline strings never evaluate.
        val safe = if (startsLikeFormula(value)) "'$value" else value
        if (safe.none { it == ',' || it == '"' || isNewline(it) }) return safe
        return "\"" + safe.replace("\"", "\"\"") + "\""
    }

    internal fun startsLikeFormula(value: String): Boolean = value.isNotEmpty() && value[0] in "=+-@\t\r \uFF1D\uFF0B\uFF0D\uFF20"
}
