// Where the MAIS and AIS connections live (SCHOOL_SYNC_MAIS, SCHOOL_SYNC_AIS, SECURITY_REQUIREMENTS S9–S13): the session only with
// "Stay signed in" in the Keychain (`WhenUnlockedThisDeviceOnly`, not synchronised, no access group, one service per system);
// neither has a stored password. Everything else (the connection) in a JSON file in Application Support, complete file
// protection, excluded from backup. Seed runs keep both in memory. Same pattern as EduPageStore (same Security APIs, checked there).
import Foundation
import Security
import TimetableCore
import TimetableUI

typealias MAISStore = SchoolConnectionStore<MAISConnection>
typealias AISStore = SchoolConnectionStore<AISConnection>

extension SchoolConnectionStore where Connection == MAISConnection {
    static var live: MAISStore { MAISStore(service: "tabula.mais", folder: "MAIS") }
    static var inMemory: MAISStore { MAISStore(service: "tabula.mais", directory: nil) }
}

extension SchoolConnectionStore where Connection == AISConnection {
    static var live: AISStore { AISStore(service: "tabula.ais", folder: "AIS") }
    static var inMemory: AISStore { AISStore(service: "tabula.ais", directory: nil) }
}

final class SchoolConnectionStore<Connection: Codable & Sendable>: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (MAISSync, AISSync); the live store has no mutable state.
    let service: String
    private static var account: String { "session" }

    private let directory: URL?
    private var memory: (connection: Connection?, session: String?) = (nil, nil)

    init(service: String, directory: URL?) {
        self.service = service
        self.directory = directory
    }

    convenience init(service: String, folder: String) {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        self.init(service: service, directory: support.appendingPathComponent(folder, isDirectory: true))
    }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    enum Loaded {
        case none
        case connection(Connection)
        /// Locked device or a damaged file: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.connection.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL), let connection = try? JSONDecoder().decode(Connection.self, from: data) else {
            return .unreadable
        }
        return .connection(connection)
    }

    func save(_ connection: Connection) throws {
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
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service,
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
