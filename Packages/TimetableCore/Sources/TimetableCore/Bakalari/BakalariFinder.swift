import Foundation

/// The vendor's public school finder (`sluzby.bakalari.cz/api/v1/municipality`): towns, then the schools of a town with the
/// address of each school's Bakaláři web. The app caches both answers; `search` filters the cache.
public enum BakalariFinder {
    public static let host = "sluzby.bakalari.cz"
    /// The whole town list is about 80 kB; a town's schools a few kB.
    static let maxBytes = 2 * 1024 * 1024
    static let maxRows = 20_000

    public struct Town: Codable, Hashable, Sendable {
        public var name: String
        public var schoolCount: Int
    }

    public struct School: Codable, Hashable, Sendable {
        /// The finder's ID of the school.
        public var id: String
        public var name: String
        public var town: String
        /// `schoolUrl` as the finder gives it (may have a port and a folder); `school()` checks it.
        public var address: String

        public func school() throws(BakalariError) -> BakalariSchool { try BakalariSchool(address: address) }
    }

    /// Numeric order ("2.A" before "10.A"), and names that compare equal that way ("1" and "01") by plain `<`, so the order never
    /// depends on the order of a Set (random per process): split keys, cycle weeks and lesson IDs stay the same between starts.
    /// Android's `byName` is the same rule.
    public static func byName(_ a: String, _ b: String) -> Bool {
        let order = a.compare(b, options: .numeric)
        return order == .orderedSame ? a < b : order == .orderedAscending
    }

    /// `true` only for an https address on the finder's host, without user, port or fragment.
    public static func owns(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "https" && parts.host?.lowercased() == host && parts.port == nil && parts.user == nil
            && parts.password == nil && parts.fragment == nil
    }

    struct RawTown: Decodable { var name: String?; var schoolCount: Int? }
    struct RawTownSchools: Decodable { var name: String?; var schools: [RawSchool]? }
    struct RawSchool: Decodable { var id: String?; var name: String?; var schoolUrl: String? }

    /// The towns, by name. The nameless entry (schools without a town) cannot be asked for and is left out.
    public static func towns(answer: Data) throws(BakalariError) -> [Town] {
        let rows: [RawTown] = try decode(answer)
        return rows.compactMap { row in
            guard let name = row.name.map(ICSExpansion.clean), !name.isEmpty else { return nil }
            return Town(name: name, schoolCount: max(row.schoolCount ?? 0, 0))
        }.sorted { byName($0.name, $1.name) }
    }

    /// The schools of the answer to `BakalariRequest.schools(inTown:)`, by name; rows without a name or address are left out.
    public static func schools(answer: Data) throws(BakalariError) -> [School] {
        let list: RawTownSchools = try decode(answer)
        guard let rows = list.schools else { throw .unreadable }
        guard rows.count <= maxRows else { throw .tooLarge }
        let town = list.name.map(ICSExpansion.clean) ?? ""
        return rows.compactMap { row in
            guard let name = row.name.map(ICSExpansion.clean), !name.isEmpty,
                  let address = row.schoolUrl?.trimmingCharacters(in: .whitespacesAndNewlines), !address.isEmpty, address.utf8.count <= 300
            else { return nil }
            return School(id: ICSExpansion.clean(row.id ?? ""), name: name, town: town, address: address)
        }.sorted { byName($0.name, $1.name) }
    }

    /// The items whose text contains every word of `query`, ignoring case and diacritics ("plzen zs" finds "ZŠ Plzeň"); texts that
    /// start with the first word come first. An empty query keeps everything.
    public static func search<Item>(_ query: String, in items: [Item], text: (Item) -> String) -> [Item] {
        let words = ImportText.fold(query).split(whereSeparator: \.isWhitespace).map(String.init)
        guard let first = words.first else { return items }
        var starting: [Item] = [], containing: [Item] = []
        for item in items {
            let folded = ImportText.fold(text(item))
            guard words.allSatisfy(folded.contains) else { continue }
            if folded.hasPrefix(first) { starting.append(item) } else { containing.append(item) }
        }
        return starting + containing
    }

    static func decode<T: Decodable>(_ answer: Data) throws(BakalariError) -> T {
        guard answer.count <= maxBytes else { throw .tooLarge }
        guard let value = try? TabulaJSON.decodeUntrusted(T.self, from: answer) else { throw .unreadable }
        if let rows = value as? [Any], rows.count > maxRows { throw .tooLarge }
        return value
    }
}
