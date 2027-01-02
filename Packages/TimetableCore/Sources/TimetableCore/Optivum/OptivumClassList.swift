import Foundation

/// The classes of a plan, from `lista.html` (or an `index.html` that carries the list) in any of the three layouts Optivum
/// writes: a plain list of links (`<ul><li><a href="plany/o1.html">1a</a>`), an expandable list (the same links inside `<div>`s
/// or a table, opened by script) and a form (`<select name="oddzialy"><option value="plany/o1.html">1a</option>`; a bare number
/// as the value is read as the same page). Only the class pages (`o`) are kept; teacher (`n`) and room (`s`) pages are not read.
public struct OptivumClassList: Hashable, Sendable {
    static let maxClasses = 2_000

    public struct Entry: Codable, Hashable, Sendable {
        static let numbers = 1...99_999

        /// "2A", "3A/B 3TA/TB": what the connection is known by (class numbers move between plan versions).
        public var name: String
        /// The page `plany/o<number>.html`.
        public var number: Int

        public init(name: String, number: Int) {
            self.name = name
            self.number = number
        }

        enum CodingKeys: String, CodingKey { case name, number }

        /// A stored entry is range-checked again (the number goes into a path).
        public init(from decoder: any Decoder) throws {
            let values = try decoder.container(keyedBy: CodingKeys.self)
            name = try values.decode(String.self, forKey: .name)
            number = try values.decode(Int.self, forKey: .number)
            guard Self.numbers.contains(number), !name.isEmpty, name.utf8.count <= 400 else {
                throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a class entry"))
            }
        }
    }

    /// In the page's order; a number or a name listed twice is kept once per (name, number).
    public var classes: [Entry]

    /// A page that is not Optivum's is `notOptivum`; an Optivum page without classes (a frameset, a list of teachers only) is
    /// `notPublished`.
    public init(answer: Data) throws(OptivumError) {
        let html = try OptivumHTML(answer: answer)
        guard html.isOptivum else { throw .notOptivum }
        var classes: [Entry] = [], seen = Set<Entry>()
        var pending: (number: Int, start: Int)?
        var inSelect = false, index = 0
        func close(at end: Int) throws(OptivumError) {
            guard let open = pending else { return }
            pending = nil
            let entry = Entry(name: html.text(open.start..<end), number: open.number)
            guard !entry.name.isEmpty, seen.insert(entry).inserted else { return }
            guard classes.count < Self.maxClasses else { throw .tooLarge }
            classes.append(entry)
        }
        while let tag = html.tag(from: index) {
            index = tag.range.upperBound
            switch (tag.name, tag.closing) {
            case ("a", false):
                try close(at: tag.range.lowerBound)
                if let page = html.attribute("href", of: tag).flatMap(Self.page), page.kind == "o" {
                    pending = (page.number, tag.range.upperBound)
                }
            case ("select", false):
                try close(at: tag.range.lowerBound)
                inSelect = html.attribute("name", of: tag).map(ImportText.fold) == "oddzialy"
            case ("option", false):
                try close(at: tag.range.lowerBound)
                guard inSelect, let value = html.attribute("value", of: tag) else { continue }
                if let page = Self.page(value), page.kind == "o" {
                    pending = (page.number, tag.range.upperBound)
                } else if let number = Self.number(value[...]) {
                    pending = (number, tag.range.upperBound)
                }
            case ("select", true):
                try close(at: tag.range.lowerBound)
                inSelect = false
            case ("a", true), ("option", true), ("li", _), ("ul", _), ("br", _), ("div", _), ("td", _), ("tr", _), ("table", _):
                try close(at: tag.range.lowerBound)
            default: break
            }
        }
        try close(at: html.bytes.count)
        guard !classes.isEmpty else { throw .notPublished }
        self.classes = classes
    }

    /// The class known by exactly this name. Gone, or two classes with the name: `classNotFound`, so the app asks which class it
    /// is: never a silent switch to another class.
    public func entry(named name: String) throws(OptivumError) -> Entry {
        let name = ICSExpansion.clean(name) // names on pages are read with whitespace collapsed
        let numbers = Set(classes.filter { $0.name == name }.map(\.number))
        guard numbers.count == 1, let number = numbers.first else { throw .classNotFound }
        return Entry(name: name, number: number)
    }

    /// `plany/[ons][0-9]{1,5}.html` exactly (no leading zero, no query, no other folder or host): the only page addresses a
    /// list may give. Anything else is refused, so no page can steer a request.
    static func page(_ href: String) -> (kind: Character, number: Int)? {
        let prefix = "plany/", suffix = ".html"
        guard href.hasPrefix(prefix), href.hasSuffix(suffix), href.utf8.count > prefix.utf8.count + suffix.utf8.count + 1 else { return nil }
        let middle = href.dropFirst(prefix.count).dropLast(suffix.count)
        guard let kind = middle.first, "ons".contains(kind), let number = Self.number(middle.dropFirst()) else { return nil }
        return (kind, number)
    }

    /// 1…99999 written in 1–5 ASCII digits without a leading zero.
    static func number(_ text: Substring) -> Int? {
        guard (1...5).contains(text.utf8.count), text.utf8.allSatisfy({ (48...57).contains($0) }), text.first != "0" else { return nil }
        return Int(text)
    }
}
