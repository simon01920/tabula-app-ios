// Where a calendar link connection lives (docs/specs/CALENDAR_LINKS.md §6). The link is a secret (SECURITY_REQUIREMENTS S9, S14):
// Keychain only, `WhenUnlockedThisDeviceOnly`, not synchronised, no access group. Everything else is a JSON file in Application
// Support, written with complete file protection and excluded from backup. Seed runs (`-TabulaSeed`) keep both in memory.
// Nothing here prints or logs a link.
// APIs (Security, unchanged since iOS 4; checked against developer.apple.com "Keychain services" 2026-12-31): SecItemAdd,
//   SecItemCopyMatching, SecItemDelete, kSecClassGenericPassword, kSecAttrService, kSecAttrAccount, kSecAttrAccessible,
//   kSecAttrAccessibleWhenUnlockedThisDeviceOnly, kSecAttrSynchronizable, kSecValueData, kSecReturnData, kSecMatchLimitOne.
//   Data.WritingOptions.completeFileProtection, URLResourceValues.isExcludedFromBackup.
import Foundation
import Security
import TimetableCore

/// The device-local store of the one calendar link connection.
final class CalendarLinkStore: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (CalendarLinkSync); the live store has no mutable state.
    static let service = "tabula.calendar-link"

    /// `nil` = seed run: nothing leaves memory.
    private let directory: URL?
    private var memory: (connection: CalendarLinkConnection?, links: [String: URL]) = (nil, [:])

    init(directory: URL?) {
        self.directory = directory
    }

    static var live: CalendarLinkStore {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return CalendarLinkStore(directory: support.appendingPathComponent("CalendarLink", isDirectory: true))
    }

    static var inMemory: CalendarLinkStore { CalendarLinkStore(directory: nil) }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    // MARK: Connection file

    enum Loaded {
        case none
        case connection(CalendarLinkConnection)
        /// The file exists but cannot be read now (device locked) or is damaged: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.connection.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL),
              let connection = try? JSONDecoder().decode(CalendarLinkConnection.self, from: data) else { return .unreadable }
        return .connection(connection)
    }

    func save(_ connection: CalendarLinkConnection) throws {
        guard let directory, let fileURL else {
            memory.connection = connection
            return
        }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try JSONEncoder().encode(connection).write(to: fileURL, options: [.atomic, .completeFileProtection])
        // The atomic write replaced the file, so its flag is set again each time (the folder's too, for safety).
        var excluded = URLResourceValues()
        excluded.isExcludedFromBackup = true
        var folder = directory, file = fileURL
        try? folder.setResourceValues(excluded)
        try file.setResourceValues(excluded)
    }

    func deleteFile() {
        guard let directory else {
            memory.connection = nil
            return
        }
        try? FileManager.default.removeItem(at: directory)
    }

    // MARK: Keychain

    private func query(account: String?) -> [String: Any] {
        var query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: Self.service,
                                    kSecAttrSynchronizable as String: false]
        if let account { query[kSecAttrAccount as String] = account }
        return query
    }

    /// Stores `link` for `account`, replacing an older one. `false` when the Keychain refused.
    func saveLink(_ link: URL, account: String) -> Bool {
        guard directory != nil else {
            memory.links[account] = link
            return true
        }
        SecItemDelete(query(account: account) as CFDictionary)
        var item = query(account: account)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        item[kSecValueData as String] = Data(link.absoluteString.utf8)
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    /// The link, or `nil` when there is none or the device is locked.
    func link(account: String) -> URL? {
        guard directory != nil else { return memory.links[account] }
        var match = query(account: account)
        match[kSecReturnData as String] = true
        match[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(match as CFDictionary, &result) == errSecSuccess, let data = result as? Data,
              let text = String(data: data, encoding: .utf8) else { return nil }
        return URL(string: text)
    }

    /// Deletes the link of `account`, or every link of this service (`nil`).
    func deleteLinks(account: String? = nil) {
        guard directory != nil else {
            if let account { memory.links[account] = nil } else { memory.links = [:] }
            return
        }
        SecItemDelete(query(account: account) as CFDictionary)
    }
}
