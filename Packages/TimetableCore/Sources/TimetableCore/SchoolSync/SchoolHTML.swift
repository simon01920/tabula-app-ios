import Foundation

/// HTML helpers shared by the connectors that read a school's public web pages (Bakaláři, Optivum).
enum SchoolHTML {
    /// Text with its tags removed and character references ("&#225;", "&amp;") turned into characters.
    static func text(_ html: Substring) -> String {
        var out = "", index = html.startIndex
        while index < html.endIndex {
            let character = html[index]
            if character == "<" {
                // A "<" that never closes ends the text: one pass, never a search per "<".
                guard let end = html[index...].firstIndex(of: ">") else { break }
                out += " "
                index = html.index(after: end)
                continue
            }
            if character == "&", let end = html[index...].prefix(12).firstIndex(of: ";") {
                let name = html[html.index(after: index)..<end]
                let named: [Substring: String] = ["amp": "&", "lt": "<", "gt": ">", "quot": "\"", "apos": "'", "nbsp": " "]
                var scalar: Unicode.Scalar?
                if name.hasPrefix("#x") || name.hasPrefix("#X") { scalar = UInt32(name.dropFirst(2), radix: 16).flatMap(Unicode.Scalar.init) }
                else if name.hasPrefix("#") { scalar = UInt32(name.dropFirst()).flatMap(Unicode.Scalar.init) }
                if let text = scalar.map({ String(Character($0)) }) ?? named[name] {
                    out += text
                    index = html.index(after: end)
                    continue
                }
            }
            out.append(character)
            index = html.index(after: index)
        }
        return out
    }
}
