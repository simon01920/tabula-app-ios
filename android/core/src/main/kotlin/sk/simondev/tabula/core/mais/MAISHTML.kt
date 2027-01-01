package sk.simondev.tabula.core.mais

import sk.simondev.tabula.core.imports.swiftInt
import sk.simondev.tabula.core.support.collapsed

/**
 * A small, lenient HTML reader for MAIS pages (own code, no dependency): tags, attributes, text, comments, raw-text elements and
 * character references. Not a full HTML5 parser; enough for `<form>`, `<select>` and `<table>`. One pass over the bytes, bounded by
 * [maxBytes] and [maxTokens], so damaged or hostile pages cannot hang it.
 */
internal object HTML {
    const val maxBytes = 8 * 1024 * 1024
    const val maxTokens = 500_000
    /** Cells kept per table; more are dropped (no MAIS table comes near it). */
    const val maxCells = 50_000

    sealed interface Token {
        data class Tag(val name: String, val attributes: Map<String, String>, val isEnd: Boolean) : Token
        data class Text(val text: String) : Token
    }

    private val rawTextElements = setOf("script", "style", "textarea", "title")

    /** The tokens of [data] (UTF-8, invalid bytes replaced); null when it is over a limit (a cut page is not read at all). */
    fun tokens(data: ByteArray): List<Token>? {
        if (data.size > maxBytes) return null
        val count = data.size
        val tokens = ArrayList<Token>()
        var index = 0
        fun at(i: Int): Char = (data[i].toInt() and 0xFF).toChar()
        fun isLetter(c: Char) = c in 'A'..'Z' || c in 'a'..'z'
        fun isSpace(c: Char) = c == ' ' || c in '\t'..'\r'
        fun raw(from: Int, until: Int) = String(data, from, until - from)
        fun text(from: Int, until: Int) = decode(raw(from, until))
        fun indexOf(c: Char, from: Int): Int {
            for (i in from until count) if (at(i) == c) return i
            return count
        }
        /** The first index at or after [from] where [needle] (lower case) starts, ASCII case-insensitive; `count` when none. */
        fun find(needle: String, from: Int): Int {
            for (start in from..count - needle.length) {
                if (needle.indices.all { val c = at(start + it); c == needle[it] || (c.code or 0x20) == needle[it].code }) return start
            }
            return count
        }

        while (index < count) {
            if (tokens.size >= maxTokens) return null
            if (at(index) != '<' || index + 1 >= count) {
                val end = indexOf('<', index + 1)
                tokens += Token.Text(text(index, end))
                index = end
                continue
            }
            val next = at(index + 1)
            if (next == '!' || next == '?') {
                val isComment = index + 4 <= count && raw(index, index + 4) == "<!--"
                index = if (isComment) minOf(count, find("-->", index + 4) + 3) else minOf(count, indexOf('>', index) + 1)
                continue
            }
            val isEnd = next == '/'
            var cursor = index + if (isEnd) 2 else 1
            if (cursor >= count || !isLetter(at(cursor))) {
                tokens += Token.Text("<")
                index += 1
                continue
            }
            val nameStart = cursor
            while (cursor < count && !isSpace(at(cursor)) && at(cursor) != '>' && at(cursor) != '/') cursor += 1
            val name = raw(nameStart, cursor).lowercase()
            val attributes = HashMap<String, String>()
            while (cursor < count && at(cursor) != '>') {
                if (isSpace(at(cursor)) || at(cursor) == '/') {
                    cursor += 1
                    continue
                }
                val attributeStart = cursor
                while (cursor < count && !isSpace(at(cursor)) && at(cursor) !in "=>/") cursor += 1
                val attribute = raw(attributeStart, cursor).lowercase()
                while (cursor < count && isSpace(at(cursor))) cursor += 1
                var value = ""
                if (cursor < count && at(cursor) == '=') {
                    cursor += 1
                    while (cursor < count && isSpace(at(cursor))) cursor += 1
                    if (cursor < count && (at(cursor) == '"' || at(cursor) == '\'')) {
                        val end = indexOf(at(cursor), cursor + 1)
                        value = text(cursor + 1, end)
                        cursor = minOf(count, end + 1)
                    } else {
                        val valueStart = cursor
                        while (cursor < count && !isSpace(at(cursor)) && at(cursor) != '>') cursor += 1
                        value = text(valueStart, cursor)
                    }
                }
                if (attribute.isNotEmpty()) attributes.putIfAbsent(attribute, value)
                if (cursor == attributeStart) cursor += 1
            }
            index = minOf(count, cursor + 1)
            tokens += Token.Tag(name, attributes, isEnd)
            // Raw text: nothing inside is a tag. The page title is left out (it is no page content, e.g. for the owner check).
            if (!isEnd && name in rawTextElements) {
                val end = find("</$name", index)
                if (name == "textarea") tokens += Token.Text(text(index, end))
                index = end
            }
        }
        return tokens
    }

    // Character references

    private val named: Map<String, String> = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0", "ndash" to "–", "mdash" to "—", "shy" to "",
        "Aacute" to "Á", "aacute" to "á", "Auml" to "Ä", "auml" to "ä", "Ccaron" to "Č", "ccaron" to "č", "Dcaron" to "Ď", "dcaron" to "ď",
        "Eacute" to "É", "eacute" to "é", "Ecaron" to "Ě", "ecaron" to "ě", "Iacute" to "Í", "iacute" to "í", "Lacute" to "Ĺ", "lacute" to "ĺ",
        "Lcaron" to "Ľ", "lcaron" to "ľ", "Ncaron" to "Ň", "ncaron" to "ň", "Oacute" to "Ó", "oacute" to "ó", "Ocirc" to "Ô", "ocirc" to "ô",
        "Ouml" to "Ö", "ouml" to "ö", "Racute" to "Ŕ", "racute" to "ŕ", "Rcaron" to "Ř", "rcaron" to "ř", "Scaron" to "Š", "scaron" to "š",
        "Tcaron" to "Ť", "tcaron" to "ť", "Uacute" to "Ú", "uacute" to "ú", "Uring" to "Ů", "uring" to "ů", "Uuml" to "Ü", "uuml" to "ü",
        "Yacute" to "Ý", "yacute" to "ý", "Zcaron" to "Ž", "zcaron" to "ž", "szlig" to "ß", "copy" to "©",
    )

    /** [text] with `&amp;`, `&#39;`, `&#x161;` and the named references above replaced; unknown ones stay as written. */
    fun decode(text: String): String {
        if ('&' !in text) return text
        val result = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val amp = text.indexOf('&', index)
            if (amp < 0) break
            result.append(text, index, amp)
            val semicolon = (amp + 1 until minOf(amp + 12, text.length)).firstOrNull { text[it] == ';' }
            val replacement = semicolon?.let { reference(text.substring(amp + 1, it)) }
            if (replacement == null) result.append('&') else result.append(replacement)
            index = if (replacement == null) amp + 1 else semicolon + 1
        }
        return result.append(text, index, text.length).toString()
    }

    private val hexadecimal = Regex("\\+?[0-9A-Fa-f]+")

    private fun reference(body: String): String? {
        if (!body.startsWith("#")) return named[body]
        val digits = body.drop(1)
        val value = if (digits.startsWith("x", ignoreCase = true)) digits.drop(1).takeIf(hexadecimal::matches)?.toLong(16) else digits.swiftInt()
        if (value == null || value !in 0..0xFFFF_FFFFL) return null
        val isScalar = value in 1..0x10FFFF && value !in 0xD800..0xDFFF
        return if (isScalar) String(Character.toChars(value.toInt())) else "\uFFFD"
    }

    // Forms

    data class Option(val value: String, val label: String, val isSelected: Boolean)

    /** An `<input>` or a `<select>` (`type == "select"`). */
    data class Control(
        val name: String, val type: String, val value: String, val isChecked: Boolean, val isMultiple: Boolean = false, val isDisabled: Boolean = false,
        val options: List<Option> = emptyList(),
    )

    data class Form(
        val id: String?, val method: String,
        /** As written, without a ";jsessionid=…" part (never logged). */
        val action: String = "",
        val controls: List<Control> = emptyList(),
    ) {
        fun select(name: String): Control? = controls.firstOrNull { it.type == "select" && it.name == name }

        /**
         * What a browser sends for this form, in document order; [values] replace every control of that name (sent once), names the form
         * does not have are added at the end.
         */
        fun submission(values: Map<String, List<String>> = emptyMap()): List<MAISFormField> {
            val fields = ArrayList<MAISFormField>()
            val done = HashSet<String>()
            for (control in controls) {
                if (control.name.isEmpty() || control.isDisabled) continue
                val replaced = values[control.name]
                if (replaced != null) {
                    if (done.add(control.name)) replaced.mapTo(fields) { MAISFormField(control.name, it) }
                    continue
                }
                when (control.type) {
                    "select" -> {
                        val selected = control.options.filter { it.isSelected }
                        val chosen = if (control.isMultiple) selected else selected.ifEmpty { control.options }.take(1)
                        chosen.mapTo(fields) { MAISFormField(control.name, it.value) }
                    }
                    "radio", "checkbox" -> if (control.isChecked) fields += MAISFormField(control.name, control.value)
                    "button", "submit", "reset", "image", "file" -> {}
                    else -> fields += MAISFormField(control.name, control.value)
                }
            }
            for ((name, list) in values.toSortedMap()) {
                if (name !in done && controls.none { it.name == name }) list.mapTo(fields) { MAISFormField(name, it) }
            }
            return fields
        }
    }

    /** The forms of a page. A `<form>` inside an open one is ignored, as browsers do; a form without `</form>` ends with the page. */
    fun forms(tokens: List<Token>): List<Form> {
        val forms = ArrayList<Form>()
        var form: Form? = null
        val controls = ArrayList<Control>()
        val options = ArrayList<Option>()
        // The open option; a null value = no value attribute: the label is the value.
        var option: Pair<String?, Boolean>? = null
        val optionText = StringBuilder()
        var inSelect = false
        fun closeOption() {
            val open = option ?: return
            option = null
            if (controls.lastOrNull()?.type != "select") return
            val label = optionText.toString().collapsed()
            options += Option(open.first ?: label, label, open.second)
        }
        /** Gives the last select its options. */
        fun closeControl() {
            if (options.isNotEmpty()) controls[controls.size - 1] = controls.last().let { it.copy(options = it.options + options) }
            options.clear()
        }
        fun closeForm() {
            closeOption()
            closeControl()
            form?.let { forms += it.copy(controls = controls.toList()) }
            controls.clear()
            form = null
        }
        for (token in tokens) {
            if (token is Token.Text) {
                if (option != null) optionText.append(token.text)
                continue
            }
            val (name, attributes, isEnd) = token as Token.Tag
            when (name) {
                "form" -> if (isEnd) {
                    closeForm()
                    inSelect = false
                } else if (form == null) {
                    form = Form(attributes["id"] ?: attributes["name"], (attributes["method"] ?: "get").lowercase(), attributes["action"].orEmpty().substringBefore(';'))
                }
                "input" -> if (!isEnd && form != null) {
                    closeControl()
                    val type = attributes["type"].orEmpty().lowercase()
                    controls += Control(
                        attributes["name"].orEmpty(), if ("type" in attributes) type else "text",
                        attributes["value"] ?: if (type == "checkbox" || type == "radio") "on" else "", "checked" in attributes,
                        isDisabled = "disabled" in attributes,
                    )
                }
                "select" -> if (isEnd) {
                    closeOption()
                    inSelect = false
                } else if (form != null) {
                    closeOption()
                    closeControl()
                    inSelect = true
                    controls += Control(
                        attributes["name"].orEmpty(), "select", "", isChecked = false, isMultiple = "multiple" in attributes, isDisabled = "disabled" in attributes,
                    )
                }
                "option" -> {
                    if (isEnd || inSelect) closeOption()
                    if (!isEnd && inSelect) {
                        option = attributes["value"] to ("selected" in attributes)
                        optionText.clear()
                    }
                }
                "optgroup" -> closeOption()
            }
        }
        closeForm()
        return forms
    }

    // Elements

    /**
     * The text of the first element [match] finds (or of its first [inner] element, e.g. the `strong` in `#loggedIn`), collapsed; null when there
     * is none or it is empty.
     */
    fun firstText(tokens: List<Token>, inner: String? = null, match: (Token.Tag) -> Boolean): String? {
        var start = tokens.indexOfFirst { it is Token.Tag && !it.isEnd && match(it) }
        if (start < 0) return null
        var name = (tokens[start] as Token.Tag).name
        if (inner != null) {
            // The inner element must start before the outer one ends.
            start = (start + 1 until tokens.size).firstOrNull { index ->
                val tag = tokens[index] as? Token.Tag
                tag != null && (tag.name == inner && !tag.isEnd || tag.name == name && tag.isEnd)
            } ?: return null
            if ((tokens[start] as Token.Tag).isEnd) return null
            name = inner
        }
        val text = StringBuilder()
        for (index in start + 1 until tokens.size) {
            when (val token = tokens[index]) {
                is Token.Text -> text.append(token.text)
                is Token.Tag -> if (token.name == name && token.isEnd) break else text.append(' ')
            }
        }
        return text.toString().collapsed().ifEmpty { null }
    }

    /** The `href` of every link. */
    fun links(tokens: List<Token>): List<String> = tokens.mapNotNull { if (it is Token.Tag && it.name == "a" && !it.isEnd) it.attributes["href"] else null }

    // Grids

    class GridCell(
        val text: String, val isHeader: Boolean,
        /** `src` of the images in it, also in inner tables. */
        val images: List<String> = emptyList(),
        /** Its `colspan` (the columns after it are empty cells). */
        val span: Int = 1,
    )

    class GridRow {
        val cells = ArrayList<GridCell>()
        /** Every `onclick` in the row. */
        val onclicks = ArrayList<String>()
        val isHeader: Boolean get() = cells.isNotEmpty() && cells.all { it.isHeader }
    }

    /**
     * Every `<table>` with [className] among its classes, as rows. Unlike [tables], an inner table is part of the cell it is in (MAIS puts the icon
     * and the subject's name in one), and a `colspan` cell fills that many columns. Null over [maxCells]: a grid read in part is not read at all.
     */
    fun grids(tokens: List<Token>, className: String): List<List<GridRow>>? {
        val grids = ArrayList<List<GridRow>>()
        var rows = ArrayList<GridRow>()
        var depth = 0
        var cells = 0
        var span = 1
        // The open cell; null = none.
        var text: StringBuilder? = null
        var isHeader = false
        var images = ArrayList<String>()
        fun closeCell() {
            val done = text ?: return
            text = null
            cells += span
            if (rows.isEmpty()) rows += GridRow()
            rows.last().cells += GridCell(done.toString().collapsed(), isHeader, images, span)
            repeat(span - 1) { rows.last().cells += GridCell("", isHeader) }
        }
        for (token in tokens) {
            if (token is Token.Text) {
                text?.append(token.text)
                continue
            }
            val (name, attributes, isEnd) = token as Token.Tag
            if (depth == 0) {
                if (name == "table" && !isEnd && className in attributes["class"].orEmpty().split(' ')) {
                    depth = 1
                    rows = ArrayList()
                }
                continue
            }
            when {
                name == "table" && !isEnd -> depth += 1
                name == "table" -> {
                    depth -= 1
                    if (depth == 0) {
                        closeCell()
                        grids += rows
                    }
                }
                depth == 1 && (name == "td" || name == "th" || name == "tr") -> {
                    closeCell()
                    if (isEnd) {
                    } else if (name == "tr") {
                        rows += GridRow()
                    } else {
                        text = StringBuilder()
                        isHeader = name == "th"
                        images = ArrayList()
                        span = (attributes["colspan"]?.swiftInt() ?: 1).coerceIn(1, 50).toInt()
                    }
                }
                name == "img" && !isEnd -> if (text != null) attributes["src"]?.let { images += it }
                name == "br" || name == "td" || name == "th" || name == "tr" -> text?.append(' ')
            }
            val onclick = attributes["onclick"]
            if (onclick != null && !isEnd) rows.lastOrNull()?.onclicks?.add(onclick)
            if (cells > maxCells) return null
        }
        if (depth > 0) {
            closeCell()
            grids += rows
        }
        return if (cells <= maxCells) grids else null
    }

    // Tables

    private class OpenTable {
        val rows = ArrayList<MutableList<String>>()
        var cell: StringBuilder? = null
        var span = 1
        var cells = 0
    }

    /**
     * Every table as rows of cell texts; a cell with `colspan` fills that many columns. Inner tables are their own tables. Null when a
     * table has more than [maxCells] cells: a table read in part is not read at all.
     */
    fun tables(tokens: List<Token>): List<List<List<String>>>? {
        val stack = ArrayList<OpenTable>()
        val tables = ArrayList<List<List<String>>>()
        var isOver = false
        fun closeCell() {
            val open = stack.lastOrNull() ?: return
            val cell = open.cell ?: return
            open.cell = null
            open.cells += open.span
            if (open.cells > maxCells) {
                isOver = true
                return
            }
            if (open.rows.isEmpty()) open.rows += ArrayList<String>()
            open.rows.last() += cell.toString().collapsed()
            repeat(open.span - 1) { open.rows.last() += "" }
        }
        for (token in tokens) {
            val open = stack.lastOrNull()
            if (token is Token.Text) {
                open?.cell?.append(token.text)
                continue
            }
            val (name, attributes, isEnd) = token as Token.Tag
            when (name) {
                "table" -> if (!isEnd) stack += OpenTable() else if (open != null) {
                    closeCell()
                    tables += open.rows
                    stack.removeAt(stack.size - 1)
                }
                "tr" -> {
                    closeCell()
                    if (!isEnd) open?.rows?.add(ArrayList())
                }
                "td", "th" -> {
                    closeCell()
                    if (!isEnd && open != null) {
                        open.cell = StringBuilder()
                        open.span = (attributes["colspan"]?.swiftInt() ?: 1).coerceIn(1, 50).toInt()
                    }
                }
                "br" -> open?.cell?.append(' ')
            }
        }
        while (stack.isNotEmpty()) {
            closeCell()
            tables += stack.removeAt(stack.size - 1).rows
        }
        return if (isOver) null else tables
    }
}
