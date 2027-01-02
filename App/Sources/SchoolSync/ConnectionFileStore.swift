// Where the Bakaláři, ПС-Розклад and Optivum connections live: a JSON file in Application Support (one folder each), complete file
// protection, excluded from backup, as EduPage's connection file (EduPageStore). A public timetable has no secret, so there is no
// Keychain item. Seed runs keep it in memory. `load()` reads the file every time (ПС-Розклад plans with the snapshot loaded right
// before, SCHOOL_SYNC_ROZKLAD §4). Nothing here logs.
import Foundation
import TimetableUI

typealias BakalariStore = ConnectionFileStore<BakalariConnection>
typealias RozkladStore = ConnectionFileStore<RozkladConnection>
typealias OptivumStore = ConnectionFileStore<OptivumConnection>

final class ConnectionFileStore<Connection: Codable & Sendable>: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (the syncs); the live store has no mutable state.
    private let directory: URL?
    private var memory: Connection?

    init(directory: URL?) {
        self.directory = directory
    }

    /// `folder`: "Bakalari", "Rozklad", "Optivum".
    static func live(_ folder: String) -> ConnectionFileStore {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return ConnectionFileStore(directory: support.appendingPathComponent(folder, isDirectory: true))
    }

    static var inMemory: ConnectionFileStore { ConnectionFileStore(directory: nil) }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    enum Loaded {
        case none
        case connection(Connection)
        /// Locked device or a damaged file: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL), let connection = try? JSONDecoder().decode(Connection.self, from: data) else {
            return .unreadable
        }
        return .connection(connection)
    }

    func save(_ connection: Connection) throws {
        guard let directory, let fileURL else {
            memory = connection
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
            memory = nil
            return
        }
        try? FileManager.default.removeItem(at: directory)
    }
}
