// Schools whose EduPage runs under their own domain (owner feedback 2027-01-01): the pupil types the school's website
// ("myschool.sk", "www.myschool.sk/timetable"), and the EduPage name is found from it. EduPage serves the timetable on
// `<name>.edupage.org` also for these schools; only its home page redirects to the school's site.
// 1. Guess: the label before the top-level domain (generic second levels such as `edu` skipped), then GET
//    https://<label>.edupage.org/ without following: a redirect to the typed host (www ignored) confirms it.
// 2. Else one GET of the typed site's home page (at most 3 redirects, https, only within the typed domain with or without www;
//    a redirect to `<name>.edupage.org` names the school and is not followed): every `<name>.edupage.org` in it, EduPage's
//    own service names skipped; each is confirmed like 1, or taken (marked as not confirmed) when it is the only one.
// Safety (the one exception to S2/S4, SCHOOL_SYNC §5a): only on the user's tap, https, GET, no cookies or session, 2 MB, 30 s in
// all, public host names only (no IP address, localhost, .local, port or user); the page is only searched for that name and
// nothing is kept. A public name can still point to a private address (RISKS #138).
// Session, password and every timetable request still go only to `<name>.edupage.org`.
import Foundation
import TimetableCore

public enum EduPageSiteLookup {
    /// A school's own website as typed: its host in lower case.
    public struct Site: Hashable, Sendable {
        public let host: String
        /// The host without a leading "www.", for comparing with where EduPage redirects.
        var bare: String { host.hasPrefix("www.") ? String(host.dropFirst(4)) : host }
        var homeURL: URL { URL(string: "https://" + host + "/")! }
    }

    public static let maxBytes = 2 * 1024 * 1024
    static let maxRedirects = 3
    /// The page scan stops after this many `.edupage.org` (a hostile page cannot keep it busy).
    static let maxHits = 200
    /// Second-level labels that are never a school's name (skola.edu.sk, school.co.uk …).
    static let genericLabels: Set<String> = ["www", "edu", "gov", "ac", "co", "com", "org", "net", "sch", "school", "k12", "mil", "edupage"]

    /// What the field holds when it is not an EduPage name or address: a public website, or `nil` (then the usual error).
    /// International (non-ASCII) host names are not looked up: shortcut, the pupil is asked for the EduPage name instead;
    /// add IDNA encoding when a school needs it.
    public static func site(_ input: String) -> Site? {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let scheme = text.range(of: "://") {
            guard text[..<scheme.lowerBound] == "https" || text[..<scheme.lowerBound] == "http" else { return nil }
            text = String(text[scheme.upperBound...])
        }
        if let end = text.firstIndex(where: { "/?#".contains($0) }) { text = String(text[..<end]) }
        if text.hasSuffix(".") { text.removeLast() }
        guard !text.contains("@"), !text.contains(":"), isPublicHost(text), !text.hasSuffix(".edupage.org"), text != "edupage.org" else {
            return nil
        }
        return Site(host: text)
    }

    /// Letters, digits and hyphens in two or more labels, an alphabetic top-level domain (so never an IP address), not a local
    /// name. ASCII only.
    static func isPublicHost(_ host: String) -> Bool {
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard labels.count >= 2, host.utf8.count <= 253, let tld = labels.last, tld.count >= 2, tld.allSatisfy({ $0.isASCII && $0.isLetter }),
              !["local", "localhost", "internal", "lan", "arpa", "home", "test", "invalid"].contains(String(tld)) else { return false }
        return labels.allSatisfy { label in
            (1...63).contains(label.utf8.count) && label.first != "-" && label.last != "-"
                && label.utf8.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
        }
    }

    /// The EduPage names to try from the host alone, closest to the top-level domain first, at most two.
    static func guesses(_ site: Site) -> [String] {
        let labels = site.bare.split(separator: ".").map(String.init).dropLast()
        return Array(labels.reversed().filter { !genericLabels.contains($0) && (try? EduPageSchool(input: $0)) != nil }.prefix(2))
    }

    /// Every `<name>.edupage.org` in a page, in order, without service names and repeats; at most 10, from the first 200 hits.
    /// One linear pass over the bytes (ASCII, case ignored); stops early when the task is cancelled.
    static func names(inPage page: Data) -> [String] {
        let bytes = [UInt8](page.prefix(maxBytes))
        let suffix = Array("edupage.org".utf8)
        func lower(_ byte: UInt8) -> UInt8 { (65...90).contains(byte) ? byte + 32 : byte }
        func isNameByte(_ byte: UInt8) -> Bool { (97...122).contains(byte) || (48...57).contains(byte) || byte == 45 }
        var found: [String] = [], hits = 0, runStart = 0, index = 0, checkAt = 0
        while index < bytes.count, found.count < 10, hits < maxHits {
            if index >= checkAt {
                if Task.isCancelled { break }
                checkAt = index + 65_536
            }
            let byte = lower(bytes[index])
            if isNameByte(byte) {
                index += 1
                continue
            }
            let end = index + 1 + suffix.count
            if byte == 46, end <= bytes.count, zip(bytes[(index + 1)..<end], suffix).allSatisfy({ lower($0) == $1 }) {
                hits += 1
                let name = String(decoding: bytes[runStart..<index].map(lower), as: UTF8.self)
                if !name.isEmpty, name.first != "-", name.last != "-", !EduPageSchool.isServiceName(name), !found.contains(name),
                   (try? EduPageSchool(input: name)) != nil {
                    found.append(name)
                }
                index = end
            } else {
                index += 1
            }
            runStart = index
        }
        return found
    }

    /// `true` when EduPage's home page for a name redirects to the school's own site.
    static func confirms(_ answer: EduPageAnswer, site: Site, from url: URL) -> Bool {
        guard (300..<400).contains(answer.status), let location = answer.location,
              let target = URL(string: location, relativeTo: url)?.absoluteURL.host?.lowercased() else { return false }
        return (target.hasPrefix("www.") ? String(target.dropFirst(4)) : target) == site.bare
    }

    /// Finds the school's EduPage name (on the user's tap). Several = the user chooses; none = ask the school or import a photo.
    /// `confirmed == false`: the only name on the page, which EduPage did not confirm (the row says so). Throws
    /// `EduPageError.unreachable` when the website cannot be read at all or `limit` passes, or `CancellationError`.
    public static func find(_ site: Site, wire: any EduPageWire, limit: Duration = .seconds(30)) async throws
        -> (schools: [EduPageSchool], confirmed: Bool) {
        try await withThrowingTaskGroup(of: (schools: [EduPageSchool], confirmed: Bool)?.self) { group in
            group.addTask { try await search(site, wire: wire) }
            group.addTask {
                try await Task.sleep(for: limit)
                return nil
            }
            defer { group.cancelAll() }
            guard let first = try await group.next(), let found = first else { throw EduPageError.unreachable }
            return found
        }
    }

    static func search(_ site: Site, wire: any EduPageWire) async throws -> (schools: [EduPageSchool], confirmed: Bool) {
        for name in guesses(site) {
            if try await confirmed(name, site: site, wire: wire) { return ([try EduPageSchool(input: name)], true) }
        }
        let names = names(inPage: try await homePage(site, wire: wire))
        try Task.checkCancellation()
        var confirmedNames: [String] = []
        for name in names.prefix(3) {
            if try await confirmed(name, site: site, wire: wire) { confirmedNames.append(name) }
        }
        let onlyOne = confirmedNames.isEmpty && names.count == 1
        return ((onlyOne ? names : confirmedNames).compactMap { try? EduPageSchool(input: $0) }, !onlyOne)
    }

    static func confirmed(_ name: String, site: Site, wire: any EduPageWire) async throws -> Bool {
        let url = URL(string: "https://\(name).edupage.org/")!
        do {
            return confirms(try await wire.send(EduPageWireRequest(url: url, method: "GET", headers: [:], body: nil), maxBytes: maxBytes),
                            site: site, from: url)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            return false
        }
    }

    /// The site's home page: redirects followed only to https within the typed domain (with or without www), at most three. A
    /// redirect to `<name>.edupage.org` is not followed: its host is what is searched (it names the school).
    static func homePage(_ site: Site, wire: any EduPageWire) async throws -> Data {
        var url = site.homeURL
        for _ in 0...maxRedirects {
            let answer: EduPageAnswer
            do {
                answer = try await wire.send(EduPageWireRequest(url: url, method: "GET", headers: [:], body: nil), maxBytes: maxBytes)
            } catch let error as URLError {
                if error.code == .cancelled { throw CancellationError() }
                throw EduPageError.unreachable
            }
            if (300..<400).contains(answer.status) {
                guard let location = answer.location, let next = URL(string: location, relativeTo: url)?.absoluteURL,
                      next.scheme?.lowercased() == "https", let host = next.host?.lowercased(), isPublicHost(host), next.port == nil,
                      next.user == nil else { return Data() }
                if host.hasSuffix(".edupage.org") { return Data(host.utf8) }
                guard (host.hasPrefix("www.") ? String(host.dropFirst(4)) : host) == site.bare else { return Data() }
                url = next
                continue
            }
            return answer.status == 200 ? answer.body : Data()
        }
        return Data()
    }
}
