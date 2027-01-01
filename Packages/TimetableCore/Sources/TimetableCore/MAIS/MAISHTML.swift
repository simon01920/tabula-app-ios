import Foundation

// A small, lenient HTML reader for MAIS pages (own code, no dependency): tags, attributes, text, comments, raw-text elements
// and character references. Not a full HTML5 parser; enough for `<form>`, `<select>` and `<table>`. One pass over the bytes,
// bounded by `maxBytes` and `maxTokens`, so damaged or hostile pages cannot hang it.

enum HTML {
    static let maxBytes = 8 * 1024 * 1024
    static let maxTokens = 500_000
    /// Cells kept per table; more are dropped (no MAIS table comes near it).
    static let maxCells = 50_000

    struct Tag: Hashable {
        var name: String
        var attributes: [String: String]
        var isEnd: Bool
    }

    enum Token: Hashable {
        case tag(Tag)
        case text(String)
    }

    /// The tokens of `data` (UTF-8, invalid bytes replaced); `nil` when it is over a limit (a cut page is not read at all).
    static func tokens(_ data: Data) -> [Token]? {
        guard data.count <= maxBytes else { return nil }
        let bytes = [UInt8](data)
        let count = bytes.count
        var tokens: [Token] = []
        var index = 0
        func isLetter(_ byte: UInt8) -> Bool { (65...90).contains(byte) || (97...122).contains(byte) }
        func isSpace(_ byte: UInt8) -> Bool { byte == 32 || (9...13).contains(byte) }
        func text(_ range: Range<Int>) -> String { decode(String(decoding: bytes[range], as: UTF8.self)) }
        /// The first index at or after `from` where `needle` starts, ASCII case-insensitive; `count` when none.
        func find(_ needle: String, from: Int) -> Int {
            let pattern = Array(needle.lowercased().utf8)
            var start = from
            while start + pattern.count <= count {
                if zip(bytes[start..<(start + pattern.count)], pattern).allSatisfy({ ($0 | 0x20) == $1 || $0 == $1 }) { return start }
                start += 1
            }
            return count
        }

        while index < count {
            guard tokens.count < maxTokens else { return nil }
            guard bytes[index] == UInt8(ascii: "<"), index + 1 < count else {
                let end = bytes[(index + 1)...].firstIndex(of: UInt8(ascii: "<")) ?? count
                tokens.append(.text(text(index..<end)))
                index = end
                continue
            }
            let next = bytes[index + 1]
            if next == UInt8(ascii: "!") || next == UInt8(ascii: "?") {
                let isComment = bytes[index...].starts(with: Array("<!--".utf8))
                let end = isComment ? find("-->", from: index + 4) : (bytes[index...].firstIndex(of: UInt8(ascii: ">")) ?? count)
                index = min(count, end + (isComment ? 3 : 1))
                continue
            }
            let isEnd = next == UInt8(ascii: "/")
            var cursor = index + (isEnd ? 2 : 1)
            guard cursor < count, isLetter(bytes[cursor]) else {
                tokens.append(.text("<"))
                index += 1
                continue
            }
            let nameStart = cursor
            while cursor < count, !isSpace(bytes[cursor]), bytes[cursor] != UInt8(ascii: ">"), bytes[cursor] != UInt8(ascii: "/") { cursor += 1 }
            let name = String(decoding: bytes[nameStart..<cursor], as: UTF8.self).lowercased()
            var attributes: [String: String] = [:]
            while cursor < count, bytes[cursor] != UInt8(ascii: ">") {
                if isSpace(bytes[cursor]) || bytes[cursor] == UInt8(ascii: "/") {
                    cursor += 1
                    continue
                }
                let attributeStart = cursor
                while cursor < count, !isSpace(bytes[cursor]), !"=>/".utf8.contains(bytes[cursor]) { cursor += 1 }
                let attribute = String(decoding: bytes[attributeStart..<cursor], as: UTF8.self).lowercased()
                while cursor < count, isSpace(bytes[cursor]) { cursor += 1 }
                var value = ""
                if cursor < count, bytes[cursor] == UInt8(ascii: "=") {
                    cursor += 1
                    while cursor < count, isSpace(bytes[cursor]) { cursor += 1 }
                    if cursor < count, bytes[cursor] == UInt8(ascii: "\"") || bytes[cursor] == UInt8(ascii: "'") {
                        let quote = bytes[cursor]
                        let end = bytes[(cursor + 1)...].firstIndex(of: quote) ?? count
                        value = text((cursor + 1)..<end)
                        cursor = min(count, end + 1)
                    } else {
                        let valueStart = cursor
                        while cursor < count, !isSpace(bytes[cursor]), bytes[cursor] != UInt8(ascii: ">") { cursor += 1 }
                        value = text(valueStart..<cursor)
                    }
                }
                if !attribute.isEmpty, attributes[attribute] == nil { attributes[attribute] = value }
                if cursor == attributeStart { cursor += 1 }
            }
            index = min(count, cursor + 1)
            tokens.append(.tag(Tag(name: name, attributes: attributes, isEnd: isEnd)))
            // Raw text: nothing inside is a tag. The page title is left out (it is no page content, e.g. for the owner check).
            if !isEnd, ["script", "style", "textarea", "title"].contains(name) {
                let end = find("</" + name, from: index)
                if name == "textarea" { tokens.append(.text(text(index..<end))) }
                index = end
            }
        }
        return tokens
    }

    // MARK: Character references

    private static let named: [String: String] = [
        "amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": "\u{A0}", "ndash": "–", "mdash": "—", "shy": "",
        "Aacute": "Á", "aacute": "á", "Auml": "Ä", "auml": "ä", "Ccaron": "Č", "ccaron": "č", "Dcaron": "Ď", "dcaron": "ď",
        "Eacute": "É", "eacute": "é", "Ecaron": "Ě", "ecaron": "ě", "Iacute": "Í", "iacute": "í", "Lacute": "Ĺ", "lacute": "ĺ",
        "Lcaron": "Ľ", "lcaron": "ľ", "Ncaron": "Ň", "ncaron": "ň", "Oacute": "Ó", "oacute": "ó", "Ocirc": "Ô", "ocirc": "ô",
        "Ouml": "Ö", "ouml": "ö", "Racute": "Ŕ", "racute": "ŕ", "Rcaron": "Ř", "rcaron": "ř", "Scaron": "Š", "scaron": "š",
        "Tcaron": "Ť", "tcaron": "ť", "Uacute": "Ú", "uacute": "ú", "Uring": "Ů", "uring": "ů", "Uuml": "Ü", "uuml": "ü",
        "Yacute": "Ý", "yacute": "ý", "Zcaron": "Ž", "zcaron": "ž", "szlig": "ß", "copy": "©",
    ]

    /// `text` with `&amp;`, `&#39;`, `&#x161;` and the named references above replaced; unknown ones stay as written.
    static func decode(_ text: String) -> String {
        guard text.contains("&") else { return text }
        var result = ""
        var rest = text[...]
        while let amp = rest.firstIndex(of: "&") {
            result += rest[..<amp]
            rest = rest[amp...]
            guard let semicolon = rest.prefix(12).firstIndex(of: ";") else {
                result.append("&")
                rest = rest.dropFirst()
                continue
            }
            let body = rest[rest.index(after: rest.startIndex)..<semicolon]
            var replacement: String?
            if body.hasPrefix("#") {
                let digits = body.dropFirst()
                let value = digits.first == "x" || digits.first == "X" ? UInt32(digits.dropFirst(), radix: 16) : UInt32(digits)
                if let value { replacement = String(Unicode.Scalar(value).map { $0.value == 0 ? "\u{FFFD}" : Character($0) } ?? "\u{FFFD}") }
            } else {
                replacement = named[String(body)]
            }
            if let replacement {
                result += replacement
                rest = rest[rest.index(after: semicolon)...]
            } else {
                result.append("&")
                rest = rest.dropFirst()
            }
        }
        return result + rest
    }

    /// Whitespace runs (also no-break spaces) as one space, trimmed.
    static func collapse(_ text: String) -> String {
        text.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ")
    }

    // MARK: Forms

    struct Option: Hashable, Sendable {
        var value: String
        var label: String
        var isSelected: Bool
    }

    /// An `<input>` or a `<select>` (`type == "select"`).
    struct Control: Hashable, Sendable {
        var name: String
        var type: String
        var value: String
        var isChecked: Bool
        var isMultiple = false
        var isDisabled = false
        var options: [Option] = []
    }

    struct Form: Hashable, Sendable {
        var id: String?
        var method: String
        /// The `action` as written, without a ";jsessionid=…" part (never logged).
        var action = ""
        var controls: [Control] = []

        func select(_ name: String) -> Control? { controls.first { $0.type == "select" && $0.name == name } }

        /// What a browser sends for this form, in document order; `values` replace every control of that name (sent once),
        /// names the form does not have are added at the end.
        func submission(_ values: [String: [String]] = [:]) -> [MAISFormField] {
            var fields: [MAISFormField] = []
            var done: Set<String> = []
            for control in controls where !control.name.isEmpty && !control.isDisabled {
                if let replaced = values[control.name] {
                    if done.insert(control.name).inserted { fields += replaced.map { MAISFormField(name: control.name, value: $0) } }
                    continue
                }
                switch control.type {
                case "select":
                    var chosen = control.options.filter(\.isSelected)
                    if chosen.isEmpty, !control.isMultiple, let first = control.options.first { chosen = [first] }
                    if !control.isMultiple { chosen = Array(chosen.prefix(1)) }
                    fields += chosen.map { MAISFormField(name: control.name, value: $0.value) }
                case "radio", "checkbox":
                    if control.isChecked { fields.append(MAISFormField(name: control.name, value: control.value)) }
                case "button", "submit", "reset", "image", "file":
                    break
                default:
                    fields.append(MAISFormField(name: control.name, value: control.value))
                }
            }
            for (name, list) in values.sorted(by: { $0.key < $1.key }) where !done.contains(name) && !controls.contains(where: { $0.name == name }) {
                fields += list.map { MAISFormField(name: name, value: $0) }
            }
            return fields
        }
    }

    /// The forms of a page. A `<form>` inside an open one is ignored, as browsers do; a form without `</form>` ends with the page.
    static func forms(_ tokens: [Token]) -> [Form] {
        var forms: [Form] = []
        var form: Form?
        var option: Option?
        var optionText = ""
        func closeOption() {
            guard var done = option, let last = form?.controls.indices.last, form?.controls[last].type == "select" else {
                option = nil
                return
            }
            let label = collapse(optionText)
            if done.value == "\u{0}" { done.value = label }
            done.label = label
            form?.controls[last].options.append(done)
            option = nil
        }
        var inSelect = false
        for token in tokens {
            switch token {
            case .text(let text):
                if option != nil { optionText += text }
            case .tag(let tag):
                switch (tag.name, tag.isEnd) {
                case ("form", false) where form == nil:
                    // The action is not kept: MAIS puts ";jsessionid=…" in it, and requests go to the fixed page anyway.
                    form = Form(id: tag.attributes["id"] ?? tag.attributes["name"],
                                method: (tag.attributes["method"] ?? "get").lowercased(),
                                action: String((tag.attributes["action"] ?? "").split(separator: ";", maxSplits: 1, omittingEmptySubsequences: false).first ?? ""))
                case ("form", true):
                    closeOption()
                    inSelect = false
                    if let done = form { forms.append(done) }
                    form = nil
                case ("input", false) where form != nil:
                    form?.controls.append(Control(name: tag.attributes["name"] ?? "", type: (tag.attributes["type"] ?? "text").lowercased(),
                                                  value: tag.attributes["value"] ?? ((tag.attributes["type"] ?? "").lowercased() == "checkbox"
                                                      || (tag.attributes["type"] ?? "").lowercased() == "radio" ? "on" : ""),
                                                  isChecked: tag.attributes["checked"] != nil, isDisabled: tag.attributes["disabled"] != nil))
                case ("select", false) where form != nil:
                    closeOption()
                    inSelect = true
                    form?.controls.append(Control(name: tag.attributes["name"] ?? "", type: "select", value: "", isChecked: false,
                                                  isMultiple: tag.attributes["multiple"] != nil, isDisabled: tag.attributes["disabled"] != nil))
                case ("select", true):
                    closeOption()
                    inSelect = false
                case ("option", false) where inSelect:
                    closeOption()
                    // "\0" = no value attribute: the label is the value.
                    option = Option(value: tag.attributes["value"] ?? "\u{0}", label: "", isSelected: tag.attributes["selected"] != nil)
                    optionText = ""
                case ("option", true), ("optgroup", _):
                    closeOption()
                default:
                    break
                }
            }
        }
        closeOption()
        if let done = form { forms.append(done) }
        return forms
    }

    // MARK: Elements

    /// The text of the first element `match` finds (or of its first `inner` element, e.g. the `strong` in `#loggedIn`), collapsed;
    /// `nil` when there is none or it is empty.
    static func firstText(_ tokens: [Token], inner: String? = nil, where match: (Tag) -> Bool) -> String? {
        guard let start = tokens.firstIndex(where: { if case .tag(let tag) = $0 { !tag.isEnd && match(tag) } else { false } }),
              case .tag(let outer) = tokens[start] else { return nil }
        var index = start + 1, name = outer.name
        if let inner {
            // The inner element must start before the outer one ends.
            guard let found = tokens[index...].firstIndex(where: {
                if case .tag(let tag) = $0 { (tag.name == inner && !tag.isEnd) || (tag.name == outer.name && tag.isEnd) } else { false }
            }), case .tag(let tag) = tokens[found], !tag.isEnd else { return nil }
            index = found + 1
            name = inner
        }
        var text = ""
        while index < tokens.count {
            switch tokens[index] {
            case .text(let part): text += part
            case .tag(let tag) where tag.name == name && tag.isEnd: index = tokens.count
            case .tag: text += " "
            }
            index += 1
        }
        let result = collapse(text)
        return result.isEmpty ? nil : result
    }

    /// The `href` of every link.
    static func links(_ tokens: [Token]) -> [String] {
        tokens.compactMap { if case .tag(let tag) = $0, tag.name == "a", !tag.isEnd { tag.attributes["href"] } else { nil } }
    }

    // MARK: Grids

    struct GridCell: Hashable, Sendable {
        var text: String
        var isHeader: Bool
        /// `src` of the images in it, also in inner tables.
        var images: [String]
        /// Its `colspan` (the columns after it are empty cells).
        var span = 1
    }

    struct GridRow: Hashable, Sendable {
        var cells: [GridCell] = []
        /// Every `onclick` in the row.
        var onclicks: [String] = []

        var isHeader: Bool { !cells.isEmpty && cells.allSatisfy(\.isHeader) }
    }

    /// Every `<table>` with `className` among its classes, as rows. Unlike `tables`, an inner table is part of the cell it is in
    /// (MAIS puts the icon and the subject's name in one), and a `colspan` cell fills that many columns.
    /// `nil` over `maxCells`: a grid read in part is not read at all.
    static func grids(_ tokens: [Token], className: String) -> [[GridRow]]? {
        var grids: [[GridRow]] = [], rows: [GridRow] = []
        var depth = 0, cells = 0, span = 1
        var cell: GridCell?
        var text = ""
        func closeCell() {
            guard let done = cell else { return }
            cell = nil
            cells += span
            if rows.isEmpty { rows.append(GridRow()) }
            var filled = done
            filled.text = collapse(text)
            filled.span = span
            rows[rows.count - 1].cells.append(filled)
            rows[rows.count - 1].cells += Array(repeating: GridCell(text: "", isHeader: done.isHeader, images: []), count: span - 1)
        }
        for token in tokens {
            switch token {
            case .text(let part):
                if depth > 0, cell != nil { text += part }
            case .tag(let tag):
                if depth == 0 {
                    if tag.name == "table", !tag.isEnd, (tag.attributes["class"] ?? "").split(separator: " ").contains(Substring(className)) {
                        depth = 1
                        rows = []
                    }
                    continue
                }
                switch (tag.name, tag.isEnd) {
                case ("table", false):
                    depth += 1
                case ("table", true):
                    depth -= 1
                    if depth == 0 {
                        closeCell()
                        grids.append(rows)
                    }
                case ("tr", false) where depth == 1:
                    closeCell()
                    rows.append(GridRow())
                case ("td", false) where depth == 1, ("th", false) where depth == 1:
                    closeCell()
                    cell = GridCell(text: "", isHeader: tag.name == "th", images: [])
                    text = ""
                    span = min(50, max(1, Int(tag.attributes["colspan"] ?? "") ?? 1))
                case ("td", true) where depth == 1, ("th", true) where depth == 1, ("tr", true) where depth == 1:
                    closeCell()
                case ("img", false):
                    if let src = tag.attributes["src"] { cell?.images.append(src) }
                case ("br", _), ("td", _), ("th", _), ("tr", _):
                    if cell != nil { text += " " }
                default:
                    break
                }
                if let onclick = tag.attributes["onclick"], !tag.isEnd, !rows.isEmpty { rows[rows.count - 1].onclicks.append(onclick) }
                guard cells <= maxCells else { return nil }
            }
        }
        if depth > 0 {
            closeCell()
            grids.append(rows)
        }
        return cells <= maxCells ? grids : nil
    }

    // MARK: Tables

    /// Every table as rows of cell texts; a cell with `colspan` fills that many columns. Inner tables are their own tables.
    /// `nil` when a table has more than `maxCells` cells: a table read in part is not read at all.
    static func tables(_ tokens: [Token]) -> [[[String]]]? {
        struct Open {
            var rows: [[String]] = []
            var cell: String?
            var span = 1
            var cells = 0
        }
        var stack: [Open] = []
        var tables: [[[String]]] = []
        // A class, not a `var`: the compiler folded a local flag set inside `closeCell` to `false` and called the check dead code.
        final class Flag { var isSet = false }
        let isOver = Flag()
        func closeCell() {
            guard let cell = stack.last?.cell else { return }
            // Taken out and put back, so appending does not copy the rows.
            var open = stack.removeLast()
            defer { stack.append(open) }
            open.cell = nil
            open.cells += open.span
            guard open.cells <= maxCells else {
                isOver.isSet = true
                return
            }
            var cells: [String] = Array(repeating: "", count: open.span)
            cells[0] = collapse(cell)
            if open.rows.isEmpty { open.rows.append([]) }
            open.rows[open.rows.count - 1].append(contentsOf: cells)
        }
        for token in tokens {
            switch token {
            case .text(let text):
                if stack.last?.cell != nil { stack[stack.count - 1].cell! += text }
            case .tag(let tag):
                switch (tag.name, tag.isEnd) {
                case ("table", false):
                    stack.append(Open())
                case ("table", true):
                    closeCell()
                    if let done = stack.popLast() { tables.append(done.rows) }
                case ("tr", false) where !stack.isEmpty:
                    closeCell()
                    stack[stack.count - 1].rows.append([])
                case ("td", false), ("th", false):
                    guard !stack.isEmpty else { break }
                    closeCell()
                    stack[stack.count - 1].cell = ""
                    stack[stack.count - 1].span = min(50, max(1, Int(tag.attributes["colspan"] ?? "") ?? 1))
                case ("td", true), ("th", true), ("tr", true):
                    closeCell()
                case ("br", _):
                    if stack.last?.cell != nil { stack[stack.count - 1].cell! += " " }
                default:
                    break
                }
            }
        }
        while !stack.isEmpty {
            closeCell()
            tables.append(stack.removeLast().rows)
        }
        return isOver.isSet ? nil : tables
    }
}
