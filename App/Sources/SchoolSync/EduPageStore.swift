// Where the EduPage connection lives (SCHOOL_SYNC §5, SECURITY_REQUIREMENTS S9–S13): the session, and with "Stay signed in" the
// name and password, only in the Keychain (`WhenUnlockedThisDeviceOnly`, not synchronised, no access group); everything else
// (`EduPageConnection`) in a JSON file in Application Support, complete file protection, excluded from backup. Seed runs keep
// both in memory. Nothing here prints or logs a secret. Same pattern as CalendarLinkStore (same Security APIs, checked there).
import Foundation
import Security
import TimetableCore
import TimetableUI

final class EduPageStore: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (EduPageSync); the live store has no mutable state.
    static let service = "tabula.edupage"

    enum Secret: String, CaseIterable { case session, name, password }

    private let directory: URL?
    private var memory: (connection: EduPageConnection?, secrets: [Secret: String]) = (nil, [:])

    init(directory: URL?) {
        self.directory = directory
    }

    static var live: EduPageStore {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return EduPageStore(directory: support.appendingPathComponent("EduPage", isDirectory: true))
    }

    static var inMemory: EduPageStore { EduPageStore(directory: nil) }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    // MARK: Connection file

    enum Loaded {
        case none
        case connection(EduPageConnection)
        /// Locked device or a damaged file: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.connection.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL), let connection = try? JSONDecoder().decode(EduPageConnection.self, from: data) else {
            return .unreadable
        }
        return .connection(connection)
    }

    func save(_ connection: EduPageConnection) throws {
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

    private func query(_ secret: Secret?) -> [String: Any] {
        var query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: Self.service,
                                    kSecAttrSynchronizable as String: false]
        if let secret { query[kSecAttrAccount as String] = secret.rawValue }
        return query
    }

    /// `false` when the Keychain refused.
    @discardableResult
    func save(_ value: EduPageSecret, as secret: Secret) -> Bool {
        guard directory != nil else {
            memory.secrets[secret] = value.value
            return true
        }
        SecItemDelete(query(secret) as CFDictionary)
        var item = query(secret)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        item[kSecValueData as String] = Data(value.value.utf8)
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    /// `nil` when there is none or the device is locked.
    func secret(_ secret: Secret) -> EduPageSecret? {
        guard directory != nil else { return memory.secrets[secret].map(EduPageSecret.init) }
        var match = query(secret)
        match[kSecReturnData as String] = true
        match[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(match as CFDictionary, &result) == errSecSuccess, let data = result as? Data,
              let text = String(data: data, encoding: .utf8) else { return nil }
        return EduPageSecret(text)
    }

    /// Deletes one secret, or all of them (`nil`).
    func delete(_ secret: Secret? = nil) {
        guard directory != nil else {
            if let secret { memory.secrets[secret] = nil } else { memory.secrets = [:] }
            return
        }
        SecItemDelete(query(secret) as CFDictionary)
    }

    /// The saved name and password ("Stay signed in"), both or none.
    var savedLogin: (name: String, password: EduPageSecret)? {
        guard let name = secret(.name), let password = secret(.password) else { return nil }
        return (name.value, password)
    }
}
