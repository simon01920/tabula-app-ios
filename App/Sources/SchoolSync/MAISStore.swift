// Where the MAIS connection lives (SCHOOL_SYNC_MAIS, SECURITY_REQUIREMENTS S9–S13): the session only with "Stay signed in" in the
// Keychain (`WhenUnlockedThisDeviceOnly`, not synchronised, no access group); MAIS has no stored password. Everything else
// (`MAISConnection`) in a JSON file in Application Support, complete file protection, excluded from backup. Seed runs keep both in
// memory. Same pattern as EduPageStore (same Security APIs, checked there).
import Foundation
import Security
import TimetableCore
import TimetableUI

final class MAISStore: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (MAISSync); the live store has no mutable state.
    static let service = "tabula.mais"
    private static let account = "session"

    private let directory: URL?
    private var memory: (connection: MAISConnection?, session: String?) = (nil, nil)

    init(directory: URL?) {
        self.directory = directory
    }

    static var live: MAISStore {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return MAISStore(directory: support.appendingPathComponent("MAIS", isDirectory: true))
    }

    static var inMemory: MAISStore { MAISStore(directory: nil) }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    enum Loaded {
        case none
        case connection(MAISConnection)
        /// Locked device or a damaged file: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.connection.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL), let connection = try? JSONDecoder().decode(MAISConnection.self, from: data) else {
            return .unreadable
        }
        return .connection(connection)
    }

    func save(_ connection: MAISConnection) throws {
        guard let directory, let fileURL else {
            memory.connection = connection
            return
        }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try JSONEncoder().encode(connection).write(to: fileURL, options: [.atomic, .completeFileProtection])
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

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: Self.service,
         kSecAttrAccount as String: Self.account, kSecAttrSynchronizable as String: false]
    }

    /// `false` when the Keychain refused.
    @discardableResult
    func saveSession(_ value: EduPageSecret) -> Bool {
        guard directory != nil else {
            memory.session = value.value
            return true
        }
        SecItemDelete(query as CFDictionary)
        var item = query
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        item[kSecValueData as String] = Data(value.value.utf8)
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    /// `nil` when there is none or the device is locked.
    func session() -> EduPageSecret? {
        guard directory != nil else { return memory.session.map(EduPageSecret.init) }
        var match = query
        match[kSecReturnData as String] = true
        match[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(match as CFDictionary, &result) == errSecSuccess, let data = result as? Data,
              let text = String(data: data, encoding: .utf8) else { return nil }
        return EduPageSecret(text)
    }

    func deleteSession() {
        guard directory != nil else {
            memory.session = nil
            return
        }
        SecItemDelete(query as CFDictionary)
    }
}
