import Foundation

/// One pass over an Optivum page's tags (no regular expressions, no search per tag): the page is decoded once, then read as
/// UTF-8 bytes. Tag and attribute names are ASCII; only text slices are turned back into strings.
struct OptivumHTML {
    /// A real page is 5–15 kB.
    static let maxBytes = 2 * 1024 * 1024

    struct Tag {
        /// Lower-cased ("td", "span"); a closing tag has `closing` set.
        var name: String
        var closing: Bool
        /// The bytes between the name and ">".
        var attributes: Range<Int>
        /// From "<" to after ">".
        var range: Range<Int>
    }

    let bytes: [UInt8]

    /// UTF-8; a page that is not valid UTF-8 is read as ISO-8859-2 or Windows-1250 when its head says so (older exports),
    /// else it is `unreadable`: never guessed into wrong letters.
    init(answer: Data) throws(OptivumError) {
        guard answer.count <= Self.maxBytes else { throw .tooLarge }
        if let text = String(data: answer, encoding: .utf8) {
            bytes = Array(text.utf8)
            return
        }
        let head = String(decoding: answer.prefix(2048), as: UTF8.self).lowercased()
        guard let table = head.contains("iso-8859-2") ? Self.latin2 : head.contains("windows-1250") ? Self.windows1250 : nil else { throw .unreadable }
        var text = String.UnicodeScalarView()
        for byte in answer { text.append(byte < 0x80 ? Unicode.Scalar(byte) : table[Int(byte) - 0x80]) }
        bytes = Array(String(text).utf8)
    }

    /// Bytes 0x80…0xFF of the two older encodings. Own tables, equal to Android's byte for byte, because Foundation's decoders
    /// differ between Linux and Darwin (Windows-1250 leaves 0x81, 0x83, 0x88, 0x90, 0x98 undefined: here U+0081 … U+0098).
    static let latin2: [Unicode.Scalar] = (0x80..<0xA0).map { Unicode.Scalar(UInt8($0)) }
        + Array("\u{00A0}Ą˘Ł¤ĽŚ§¨ŠŞŤŹ\u{00AD}ŽŻ°ą˛ł´ľśˇ¸šşťź˝žżŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙".unicodeScalars)
    static let windows1250: [Unicode.Scalar] = Array(("€\u{0081}‚\u{0083}„…†‡\u{0088}‰Š‹ŚŤŽŹ\u{0090}‘’“”•–—\u{0098}™š›śťžź\u{00A0}ˇ˘Ł¤Ą¦§¨©Ş«¬\u{00AD}®Ż°±˛ł´µ¶·¸ąş»Ľ˝ľż"
        + "ŔÁÂĂÄĹĆÇČÉĘËĚÍÎĎĐŃŇÓÔŐÖ×ŘŮÚŰÜÝŢßŕáâăäĺćçčéęëěíîďđńňóôőö÷řůúűüýţ˙").unicodeScalars)

    /// The first tag at or after `start`, skipping comments; `nil` when there is none or it never closes.
    func tag(from start: Int, to end: Int? = nil) -> Tag? {
        let end = end ?? bytes.count
        var index = start
        while index < end {
            guard let open = bytes[index..<end].firstIndex(of: 60) else { return nil }
            if bytes[open..<end].starts(with: [60, 33, 45, 45]) { // <!-- … -->
                guard let close = Self.find([45, 45, 62], in: bytes, from: open + 4, to: end) else { return nil }
                index = close + 3
                continue
            }
            var cursor = open + 1
            let closing = cursor < end && bytes[cursor] == 47
            if closing { cursor += 1 }
            let nameStart = cursor
            while cursor < end, Self.isLetterOrDigit(bytes[cursor]) { cursor += 1 }
            guard cursor > nameStart, Self.isLetter(bytes[nameStart]) else { index = open + 1; continue }
            guard let close = bytes[cursor..<end].firstIndex(of: 62) else { return nil }
            let name = String(decoding: bytes[nameStart..<cursor].map(Self.lower), as: UTF8.self)
            return Tag(name: name, closing: closing, attributes: cursor..<close, range: open..<(close + 1))
        }
        return nil
    }

    /// The value of attribute `name` (ASCII, any case) in double, single or no quotes.
    func attribute(_ name: String, of tag: Tag) -> String? {
        let wanted = Array(name.utf8)
        var index = tag.attributes.lowerBound, end = tag.attributes.upperBound
        if end > index, bytes[end - 1] == 47 { end -= 1 } // "<br/>"
        func spaces() { while index < end, Self.isSpace(bytes[index]) { index += 1 } }
        while index < end {
            spaces()
            let nameStart = index
            while index < end, !Self.isSpace(bytes[index]), bytes[index] != 61 { index += 1 }
            let found = bytes[nameStart..<index].map(Self.lower).elementsEqual(wanted)
            spaces()
            guard index < end, bytes[index] == 61 else {
                if found { return "" }
                if index == nameStart { index += 1 }
                continue
            }
            index += 1
            spaces()
            var valueStart = index, valueEnd = index
            if index < end, bytes[index] == 34 || bytes[index] == 39 {
                let quote = bytes[index]
                valueStart = index + 1
                valueEnd = bytes[valueStart..<end].firstIndex(of: quote) ?? end
                index = min(valueEnd + 1, end)
            } else {
                while index < end, !Self.isSpace(bytes[index]) { index += 1 }
                valueEnd = index
            }
            if found { return SchoolHTML.text(Substring(String(decoding: bytes[valueStart..<valueEnd], as: UTF8.self))) }
        }
        return nil
    }

    /// The text of `range` with tags removed, character references read and whitespace folded (`ICSExpansion.clean`).
    func text(_ range: Range<Int>) -> String {
        ICSExpansion.clean(SchoolHTML.text(Substring(String(decoding: bytes[range], as: UTF8.self))))
    }

    /// `true` when a `<meta name="description">` or `<meta name="generator">` of the page names Optivum, as every page the program
    /// writes does ("… utworzony za pomocą programu Plan lekcji Optivum firmy VULCAN").
    var isOptivum: Bool {
        var index = 0
        while let tag = tag(from: index) {
            index = tag.range.upperBound
            if tag.name == "body" { break }
            guard tag.name == "meta", !tag.closing,
                  let name = attribute("name", of: tag)?.lowercased(), name == "description" || name == "generator",
                  let content = attribute("content", of: tag) else { continue }
            if content.lowercased().contains("optivum") { return true }
        }
        return false
    }

    static func find(_ needle: [UInt8], in bytes: [UInt8], from start: Int, to end: Int) -> Int? {
        var index = start
        while index + needle.count <= end {
            guard let first = bytes[index..<end].firstIndex(of: needle[0]) else { return nil }
            if first + needle.count <= end, bytes[first..<(first + needle.count)].elementsEqual(needle) { return first }
            index = first + 1
        }
        return nil
    }

    static func lower(_ byte: UInt8) -> UInt8 { (65...90).contains(byte) ? byte + 32 : byte }
    static func isLetter(_ byte: UInt8) -> Bool { (65...90).contains(byte) || (97...122).contains(byte) }
    static func isLetterOrDigit(_ byte: UInt8) -> Bool { isLetter(byte) || (48...57).contains(byte) }
    static func isSpace(_ byte: UInt8) -> Bool { byte == 32 || byte == 9 || byte == 10 || byte == 13 || byte == 12 }
}
