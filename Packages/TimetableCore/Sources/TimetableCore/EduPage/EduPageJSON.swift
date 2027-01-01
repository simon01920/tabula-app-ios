import Foundation

/// Lenient reading of EduPage answers: every value may be missing, of another type, or a number written as text. Nothing here
/// traps; what cannot be read becomes `nil` or an empty list and is left out by the callers.
enum EduPageJSON {
    /// Largest answer accepted, in bytes (the transport caps downloads the same way).
    static let maxBytes = 8 * 1024 * 1024

    /// The JSON object of an answer; also accepts the `eqz:` + base64 form.
    static func object(_ data: Data) throws(EduPageError) -> [String: Any] {
        guard data.count <= maxBytes else { throw .tooLarge }
        var data = data
        if data.starts(with: Array("eqz:".utf8)) {
            guard let decoded = Data(base64Encoded: Data(data.dropFirst(4)), options: .ignoreUnknownCharacters) else { throw .unreadable }
            data = decoded
        }
        guard (try? TabulaJSON.checkNestingDepth(data)) != nil,
              let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { throw .unreadable }
        return object
    }

    static func object(_ value: Any?) -> [String: Any]? { value as? [String: Any] }

    static func array(_ value: Any?) -> [Any] { value as? [Any] ?? [] }

    static func objects(_ value: Any?) -> [[String: Any]] { array(value).compactMap { $0 as? [String: Any] } }

    /// Text, or an integer written as a number. (No `is Bool` checks: on Apple platforms every JSON number also casts to Bool.)
    static func string(_ value: Any?) -> String? {
        if let text = value as? String { return text }
        if let number = value as? Int { return String(number) }
        if let number = value as? Double, number.isFinite, number == number.rounded(), abs(number) < 1e15 { return String(Int(number)) }
        return nil
    }

    /// Text that is not empty after trimming.
    static func text(_ value: Any?) -> String? {
        string(value).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.flatMap { $0.isEmpty ? nil : $0 }
    }

    static func int(_ value: Any?) -> Int? {
        if let number = value as? Int { return number }
        if let number = value as? Double, number.isFinite, abs(number) < 1e9 { return Int(number) }
        if let text = value as? String { return Int(text.trimmingCharacters(in: .whitespaces)) }
        return nil
    }

    static func double(_ value: Any?) -> Double? {
        if let number = value as? Double, number.isFinite { return number }
        if let number = value as? Int { return Double(number) }
        if let text = value as? String { return SchoolNumber.double(text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")) }
        return nil
    }

    /// `true`, 1, "1" and "true" are true.
    static func bool(_ value: Any?) -> Bool {
        if let flag = value as? Bool { return flag }
        if let number = int(value) { return number != 0 }
        return (value as? String).map { $0.lowercased() == "true" } ?? false
    }

    /// A list of IDs (texts or numbers); a single value counts as a list of one.
    static func strings(_ value: Any?) -> [String] {
        if let list = value as? [Any] { return list.compactMap(string) }
        return string(value).map { [$0] } ?? []
    }

    static func date(_ value: Any?) -> LocalDate? { string(value).flatMap { LocalDate(String($0.prefix(10))) } }

    static func time(_ value: Any?) -> LocalTime? {
        guard let text = text(value) else { return nil }
        // "7:50" as well as "07:50"
        return LocalTime(text.count == 4 ? "0" + text : text)
    }

    // MARK: JSON inside pages

    /// The JSON argument of the first call of `function(` in a page (e.g. `znamkyStudentViewer(` or `homeworklist(`), or the value
    /// after `var props =`. Cut by balanced brackets outside strings, never by searching for `);`, which may be in a value.
    static func embedded(_ page: Data, after marker: String) -> Data? {
        guard page.count <= maxBytes else { return nil }
        let bytes = [UInt8](page), needle = [UInt8](marker.utf8)
        var from = 0, tries = 0
        // A page that names the call many times (in strings, scripts) costs a few cuts, never one per occurrence.
        while tries < 64, let found = find(needle, in: bytes, from: from) {
            tries += 1
            from = found + needle.count
            func skipSpaces(_ index: Int) -> Int {
                var index = index
                while index < bytes.count, bytes[index] == 32 || bytes[index] == 9 || bytes[index] == 10 || bytes[index] == 13 { index += 1 }
                return index
            }
            var start = skipSpaces(from)
            if start < bytes.count, bytes[start] == 40 { start = skipSpaces(start + 1) } // "call (" as well as "call("
            guard start < bytes.count, bytes[start] == 123 || bytes[start] == 91 else { continue }
            if let end = balancedEnd(bytes, from: start) { return Data(bytes[start...end]) }
        }
        return nil
    }

    static func find(_ needle: [UInt8], in bytes: [UInt8], from: Int) -> Int? {
        guard !needle.isEmpty, bytes.count >= needle.count, from <= bytes.count - needle.count else { return nil }
        for index in from...(bytes.count - needle.count) where bytes[index] == needle[0] {
            if bytes[index..<(index + needle.count)].elementsEqual(needle) { return index }
        }
        return nil
    }

    /// Index of the bracket that closes the one at `start`, skipping strings (with escapes); `nil` when it never closes or nests
    /// deeper than `TabulaJSON.maxNestingDepth`.
    static func balancedEnd(_ bytes: [UInt8], from start: Int) -> Int? {
        var stack: [UInt8] = []
        var index = start, inString = false, escaped = false
        while index < bytes.count {
            let byte = bytes[index]
            if inString {
                if escaped { escaped = false } else if byte == 92 { escaped = true } else if byte == 34 { inString = false }
            } else {
                switch byte {
                case 34: inString = true
                case 123: stack.append(125)
                case 91: stack.append(93)
                case 125, 93:
                    guard stack.last == byte else { return nil }
                    stack.removeLast()
                    if stack.isEmpty { return index }
                default: break
                }
                if stack.count > TabulaJSON.maxNestingDepth { return nil }
            }
            index += 1
        }
        return nil
    }

    /// The object of a page call, e.g. `embeddedObject(page, call: "homeworklist")`.
    static func embeddedObject(_ page: Data, call: String) throws(EduPageError) -> [String: Any] {
        guard let data = embedded(page, after: call) else { throw .unreadable }
        return try object(data)
    }

    /// A clean single-line name (`ICSExpansion.clean`: share text rules, spaces joined, 100 scalars).
    static func name(_ value: Any?) -> String? { text(value).map(ICSExpansion.clean).flatMap { $0.isEmpty ? nil : $0 } }

    /// Clean multi-line notes (share text rules, 4000 scalars).
    static func notes(_ value: Any?) -> String? {
        text(value).map { ShareText.sanitize($0, limit: ShareLimits.maxNotesLength, kind: .multiLine).text }
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.flatMap { $0.isEmpty ? nil : $0 }
    }
}
