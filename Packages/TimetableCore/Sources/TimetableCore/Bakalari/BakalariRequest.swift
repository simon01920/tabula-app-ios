import Foundation

// Bakaláři without sign-in (docs/specs/SCHOOL_SYNC_BAKALARI.md): the vendor's public school finder and a school's public timetable
// pages. Everything about it lives in this folder, so it can be repaired or removed alone. Request values only: the app's transport
// sends them, follows no redirect by itself (`BakalariRequest.outcome` says which one it may follow), never weakens TLS and caps time
// and size. Facts come from public pages of real schools saved on 2026-12-31; fixtures are invented.

/// Why reading Bakaláři did not work. `l10nKey` is the catalog key of the message.
public enum BakalariError: String, Error, Hashable, Sendable, CaseIterable {
    /// The text is not a school address (or points to a local network).
    case invalidAddress
    /// The school's address is not https; Tabula does not read it.
    case notSecure
    /// The school's server certificate is expired or not trusted (the app maps the TLS error to this; TLS is never weakened).
    case certificate
    /// Offline, a timeout or a server error. Try again later.
    case unreachable
    /// The school's address sends the app to another server: pick the school again.
    case moved
    /// The school shows its timetable only after sign-in, which Tabula does not support for Bakaláři yet.
    case signInRequired
    /// The school publishes no public class timetable.
    case notPublished
    /// The timetable is empty right now (often in the holidays): try again later. Never a reason to delete lessons.
    case empty
    /// The answer is not what Bakaláři sends (changed format, cut off).
    case unreadable
    /// The answer is larger than allowed.
    case tooLarge
    /// The class is not in the school's list any more.
    case classNotFound
    /// A group the user chose is not in the timetable any more: choose the groups again.
    case groupsChanged

    public var l10nKey: String { "bakalari.error." + rawValue }
}

/// A school's Bakaláři web: https, its host, a port when it is not 443, and the folder of the web app ("/" or "/bakaweb/"), kept
/// whole as the finder gives it. The only place the app reads the school's timetable from.
public struct BakalariSchool: Codable, Hashable, Sendable {
    public let host: String
    public let port: Int?
    /// Starts and ends with "/".
    public let path: String

    /// Reads a finder `schoolUrl` or what the user typed ("skola.example/bakaweb", a copied timetable or login address). http is
    /// `notSecure`; a user, a password, a local or private address, or odd characters are `invalidAddress`.
    public init(address: String) throws(BakalariError) {
        var text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.utf8.count <= 300, text.unicodeScalars.allSatisfy({ $0.isASCII && $0.value > 32 }) else {
            throw .invalidAddress
        }
        if !text.contains("://") { text = "https://" + text }
        guard let parts = URLComponents(string: text), let scheme = parts.scheme?.lowercased() else { throw .invalidAddress }
        guard scheme == "https" else { throw scheme == "http" ? .notSecure : .invalidAddress }
        guard parts.user == nil, parts.password == nil, let host = parts.host?.lowercased(), Self.isPublicHost(host) else {
            throw .invalidAddress
        }
        // Digits that do not parse (too large) are no port at all for URLComponents: refused, never read as "no port".
        if parts.rangeOfPort != nil, parts.port == nil { throw .invalidAddress }
        if let port = parts.port, !(1...65535).contains(port) { throw .invalidAddress }
        var folder = parts.percentEncodedPath
        // A copied page address keeps only the web app's folder (cut at the first page name).
        if let cut = ["/timetable", "/login", "/next/", "/dashboard", "/api/"]
            .compactMap({ folder.range(of: $0, options: .caseInsensitive)?.lowerBound }).min() {
            folder = String(folder[..<cut]) + "/"
        }
        if !folder.hasPrefix("/") { folder = "/" + folder }
        if !folder.hasSuffix("/") { folder += "/" }
        guard folder.utf8.count <= 120, folder.utf8.allSatisfy({ Self.isUnreserved($0) || $0 == 47 }), !folder.contains("//"),
              !folder.split(separator: "/").contains(where: { $0 == "." || $0 == ".." }) else { throw .invalidAddress }
        self.host = host
        self.port = parts.port == 443 ? nil : parts.port
        self.path = folder
    }

    enum CodingKeys: String, CodingKey { case host, port, path }

    /// A stored school is checked again like a typed one (the connection file is outside the core's control).
    public init(from decoder: any Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        let port = try values.decodeIfPresent(Int.self, forKey: .port)
        let address = "https://" + (try values.decode(String.self, forKey: .host)) + (port.map { ":\($0)" } ?? "")
            + (try values.decode(String.self, forKey: .path))
        do { try self.init(address: address) } catch {
            throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "not a school address"))
        }
    }

    /// "host[:port]/path/": the school part of the connection's scope.
    public var key: String { host + (port.map { ":\($0)" } ?? "") + path }

    /// The address of a page of the web app, `relative` without a leading "/".
    public func url(_ relative: String) -> URL { URL(string: "https://" + key + relative)! }

    /// `true` only for an https address on exactly this host and port, inside the web app's folder, without user, password or
    /// fragment: the check before every request and for a redirect target (S2, S3).
    public func owns(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "https" && parts.host?.lowercased() == host && (parts.port == 443 ? nil : parts.port) == port
            && parts.user == nil && parts.password == nil && parts.fragment == nil
            && parts.percentEncodedPath.lowercased().hasPrefix(path.lowercased())
            && !parts.percentEncodedPath.split(separator: "/").contains { segment in
                let lower = segment.lowercased()
                return segment == ".." || segment == "." || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                    || segment.contains("\\")
            }
    }

    /// A DNS name of at least two labels, or a public IPv4 address in plain form; never "localhost", a local-network name (.local,
    /// .lan, .internal, .localdomain, home.arpa and below it), a private, loopback or link-local address, or octets with a leading zero (read as octal by some
    /// resolvers), or a punycode label (`xn--`: international names are not supported yet). A name that *resolves* to a private address cannot be seen here: the transport refuses it (spec §5a).
    /// (A finder answer must not make the phone talk to the user's own network.)
    static func isPublicHost(_ host: String) -> Bool {
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        guard host.utf8.count <= 253, labels.count >= 2, labels.allSatisfy({ label in
            (1...63).contains(label.utf8.count) && label.utf8.allSatisfy { (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }
                && label.first != "-" && label.last != "-" && !label.hasPrefix("xn--")   // no punycode: the same answer on Darwin and Linux
        }) else { return false }
        guard labels.last!.allSatisfy(\.isNumber) else {
            return host != "home.arpa"
                && ![".localhost", ".local", ".lan", ".internal", ".home.arpa", ".localdomain"].contains(where: host.hasSuffix)
        }
        guard !labels.contains(where: { $0.count > 1 && $0.hasPrefix("0") }) else { return false }
        let octets = labels.compactMap { Int($0) }
        guard labels.count == 4, octets.count == 4, octets.allSatisfy({ (0...255).contains($0) }) else { return false }
        let (a, b) = (octets[0], octets[1])
        return !(a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 172 && (16...31).contains(b))
                 || (a == 192 && b == 168) || (a == 100 && (64...127).contains(b)))
    }

    static func isUnreserved(_ byte: UInt8) -> Bool {
        (65...90).contains(byte) || (97...122).contains(byte) || (48...57).contains(byte) || "-._~".utf8.contains(byte)
    }
}

/// The three public views of a class timetable, as Bakaláři names them in the address.
public enum BakalariWeekKind: String, Codable, Hashable, Sendable, CaseIterable {
    /// The permanent timetable ("Stálý").
    case permanent = "Permanent"
    /// This week, with its changes ("Tento týden").
    case actual = "Actual"
    /// Next week ("Příští týden").
    case next = "Next"
}

/// One GET request, without any networking. Only the builders below make one, so the transport can send nothing else (S4).
/// It prints without its query.
public struct BakalariRequest: Hashable, Sendable, CustomStringConvertible {
    public let url: URL
    public let headers: [String: String]
    /// The school it goes to; `nil` = the finder.
    public let school: BakalariSchool?

    public var description: String { "GET " + (url.host ?? "") + url.path }

    /// Czech pages: the day names the decoder reads do not depend on the phone's language.
    static let pageHeaders = ["Accept": "text/html", "Accept-Language": "cs-CZ,cs;q=0.9"]
    static let finderHeaders = ["Accept": "application/json"]

    // MARK: Finder

    /// Every town with schools in the finder.
    public static let towns = BakalariRequest(url: URL(string: "https://" + BakalariFinder.host + "/api/v1/municipality")!,
                                              headers: finderHeaders, school: nil)

    /// The schools of one town, with their addresses. A town with a dot in its name is asked by the part before the dot (the
    /// finder answers nothing for the whole name).
    public static func schools(inTown town: String) -> BakalariRequest {
        let name = town.split(separator: ".", omittingEmptySubsequences: false).first.map(String.init) ?? town
        return BakalariRequest(url: URL(string: "https://" + BakalariFinder.host + "/api/v1/municipality/" + escape(name))!,
                               headers: finderHeaders, school: nil)
    }

    // MARK: A school

    /// The public timetable start page: the class list.
    public static func classList(_ school: BakalariSchool) -> BakalariRequest {
        BakalariRequest(url: school.url("Timetable/Public"), headers: pageHeaders, school: school)
    }

    /// One view of one class. A class ID that is not `isClassID` is refused (`classNotFound`: choose the class again), so no
    /// page or stored value can steer the path.
    public static func timetable(_ school: BakalariSchool, _ week: BakalariWeekKind, classID: String) throws(BakalariError) -> BakalariRequest {
        guard isClassID(classID) else { throw .classNotFound }
        return BakalariRequest(url: school.url("Timetable/Public/\(week.rawValue)/Class/" + classID), headers: pageHeaders, school: school)
    }

    /// Bakaláři's class IDs ("1Q", "ZB"): 1…64 of `A-Z a-z 0-9 _ -`.
    public static func isClassID(_ id: String) -> Bool {
        (1...64).contains(id.utf8.count) && id.utf8.allSatisfy { (65...90).contains($0) || (97...122).contains($0) || (48...57).contains($0) || $0 == 95 || $0 == 45 }
    }

    // MARK: Answers

    public enum Outcome: Hashable, Sendable {
        /// Read the body.
        case answer
        /// A redirect inside the same school (or the finder): the app may follow it as a GET, at most twice.
        case redirect(URL)
        case failure(BakalariError)
    }

    /// What an HTTP status means for this request. The core follows nothing: a redirect to the sign-in page is `signInRequired`,
    /// one inside the same web app is `redirect` (the app decides), one anywhere else is `moved`.
    public func outcome(status: Int, location: String?) -> Outcome {
        switch status {
        case 200..<300: return .answer
        case 300..<400:
            guard let location, let target = URL(string: location, relativeTo: url)?.absoluteURL else { return .failure(.unreadable) }
            if ((target.host ?? "") + target.path).lowercased().contains("login") { return school == nil ? .failure(.moved) : .failure(.signInRequired) }
            return (school?.owns(target) ?? BakalariFinder.owns(target)) ? .redirect(target) : .failure(.moved)
        case 401, 403: return .failure(school == nil ? .unreachable : .signInRequired)
        case 404, 410: return .failure(school == nil ? .unreachable : .notPublished)
        case 408, 429, 500..<600: return .failure(.unreachable)
        default: return .failure(.unreadable)
        }
    }

    /// The largest answer this request may have (the transport stops receiving there): 2 MB from the finder, 4 MB a page.
    public var maxBytes: Int { school == nil ? BakalariFinder.maxBytes : BakalariPage.maxBytes }

    /// The GET to a redirect target that `outcome` allowed (`.redirect`): the same headers, only inside the same school folder or
    /// the finder, else `nil`. The only way a transport gets a second request from an answer (S3, S4).
    public func following(_ target: URL) -> BakalariRequest? {
        guard school?.owns(target) ?? BakalariFinder.owns(target) else { return nil }
        return BakalariRequest(url: target, headers: headers, school: school)
    }

    /// Percent-encoding of a path segment: everything but RFC 3986 unreserved characters.
    static func escape(_ text: String) -> String {
        var out = ""
        for byte in text.utf8 {
            if BakalariSchool.isUnreserved(byte) { out.unicodeScalars.append(Unicode.Scalar(byte)) } else { out += "%" + PaddedNumber.hex(UInt64(byte), width: 2) }
        }
        return out
    }
}
