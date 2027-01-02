import Foundation

/// Address rules shared by the connectors that read a school's own web server without sign-in (Bakaláři, Optivum): https only,
/// a public host, a folder that no page or stored value can steer out of (SCHOOL_SYNC §5a S2, S3).
enum SchoolAddress {
    enum Failure: Error { case invalid, notSecure }

    /// What the user typed or a list gave ("skola.example/plan", a copied page address): `https://` is added when no scheme is
    /// given. http is `notSecure`; a user, a password, a local or private host, a bad port or odd characters are `invalid`.
    /// `path` is the percent-encoded path as given (may be empty); the connector cuts it to its folder and checks it with
    /// `folder(_:)`.
    static func parse(_ address: String) throws(Failure) -> (host: String, port: Int?, path: String) {
        var text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, text.utf8.count <= 300, text.unicodeScalars.allSatisfy({ $0.isASCII && $0.value > 32 }) else {
            throw .invalid
        }
        if !text.contains("://") { text = "https://" + text }
        guard let parts = URLComponents(string: text), let scheme = parts.scheme?.lowercased() else { throw .invalid }
        guard scheme == "https" else { throw scheme == "http" ? .notSecure : .invalid }
        guard parts.user == nil, parts.password == nil, let host = parts.host?.lowercased(), isPublicHost(host) else { throw .invalid }
        // Digits that do not parse (too large) are no port at all for URLComponents: refused, never read as "no port".
        if parts.rangeOfPort != nil, parts.port == nil { throw .invalid }
        if let port = parts.port, !(1...65535).contains(port) { throw .invalid }
        return (host, parts.port == 443 ? nil : parts.port, parts.percentEncodedPath)
    }

    /// `path` as a folder starting and ending with "/", or `nil` when it is too long, has characters other than unreserved
    /// ones and "/", an empty segment or a "." or ".." segment.
    static func folder(_ path: String) -> String? {
        var folder = path
        if !folder.hasPrefix("/") { folder = "/" + folder }
        if !folder.hasSuffix("/") { folder += "/" }
        guard folder.utf8.count <= 120, folder.utf8.allSatisfy({ isUnreserved($0) || $0 == 47 }), !folder.contains("//"),
              !folder.split(separator: "/").contains(where: { $0 == "." || $0 == ".." }) else { return nil }
        return folder
    }

    /// `true` only for an https address on exactly this host and port, inside `folder`, without user, password or fragment, and
    /// without a `.`/`..` segment or a segment with `%2e`, `%2f`, `%5c` or a backslash: the check before every request and for a
    /// redirect target.
    static func owns(_ url: URL, host: String, port: Int?, folder: String) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "https" && parts.host?.lowercased() == host && (parts.port == 443 ? nil : parts.port) == port
            && parts.user == nil && parts.password == nil && parts.fragment == nil
            && parts.percentEncodedPath.lowercased().hasPrefix(folder.lowercased())
            && !parts.percentEncodedPath.split(separator: "/").contains { segment in
                let lower = segment.lowercased()
                return segment == ".." || segment == "." || lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c")
                    || segment.contains("\\")
            }
    }

    /// A DNS name of at least two labels, or a public IPv4 address in plain form; never "localhost", a local-network name (.local,
    /// .lan, .internal, .localdomain, home.arpa and below it), a private, loopback or link-local address, octets with a leading
    /// zero (read as octal by some resolvers), or a punycode label (`xn--`: international names are not supported yet). A name that *resolves* to a private address cannot be seen here: the transport refuses it (SCHOOL_SYNC §5a).
    /// (A list answer must not make the phone talk to the user's own network.)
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
