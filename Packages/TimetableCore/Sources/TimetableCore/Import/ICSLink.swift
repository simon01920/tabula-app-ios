import Foundation

/// Why pasted text is not a calendar link.
public enum ICSLinkProblem: String, Error, Hashable, Sendable, CaseIterable {
    case notALink
    /// A user name or password inside the address: it would be sent and kept in system logs.
    case hasLogin

    public var l10nKey: String { "import.calendar.link." + rawValue }
}

/// The address of a calendar feed. Such links are often private: never log one. A one-time import does not keep it; a link
/// kept up to date is stored only in the Keychain (docs/specs/CALENDAR_LINKS.md §6).
public enum ICSLink {
    /// The HTTPS address in pasted `text`; `webcal:`, `webcals:`, `http:` and a missing scheme become `https:`.
    public static func url(from text: String) throws(ICSLinkProblem) -> URL {
        let trimmed = text.trimmingCharacters(in: CharacterSet(charactersIn: "<>\"'").union(.whitespacesAndNewlines))
        guard !trimmed.isEmpty, trimmed.utf8.count <= 4096, !trimmed.contains(where: \.isWhitespace) else { throw .notALink }
        let scheme = trimmed.range(of: "://").map { trimmed[..<$0.lowerBound].lowercased() }
        guard scheme.map({ ["https", "http", "webcal", "webcals"].contains($0) }) ?? true,
              var parts = URLComponents(string: scheme == nil ? "https://" + trimmed : trimmed) else { throw .notALink }
        guard parts.user == nil, parts.password == nil else { throw .hasLogin }
        guard let host = parts.host, host.contains("."), !host.hasPrefix("."), !host.hasSuffix(".") else { throw .notALink }
        parts.scheme = "https"
        if parts.port == 80 { parts.port = nil }
        guard let url = parts.url else { throw .notALink }
        return url
    }
}
