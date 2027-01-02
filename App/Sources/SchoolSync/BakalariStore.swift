// Where the Bakaláři connection lives: a JSON file in Application Support, complete file protection, excluded from backup, as
// EduPage's connection file (EduPageStore). A public timetable has no secret, so there is no Keychain item. Seed runs keep it in
// memory. Nothing here logs.
import Foundation
import TimetableUI

final class BakalariStore: @unchecked Sendable {
    // @unchecked: `memory` is only touched on the main actor (BakalariSync); the live store has no mutable state.
    private let directory: URL?
    private var memory: BakalariConnection?

    init(directory: URL?) {
        self.directory = directory
    }

    static var live: BakalariStore {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return BakalariStore(directory: support.appendingPathComponent("Bakalari", isDirectory: true))
    }

    static var inMemory: BakalariStore { BakalariStore(directory: nil) }

    private var fileURL: URL? { directory?.appendingPathComponent("connection.json") }

    enum Loaded {
        case none
        case connection(BakalariConnection)
        /// Locked device or a damaged file: change nothing.
        case unreadable
    }

    func load() -> Loaded {
        guard let fileURL else { return memory.map(Loaded.connection) ?? .none }
        guard FileManager.default.fileExists(atPath: fileURL.path) else { return .none }
        guard let data = try? Data(contentsOf: fileURL), let connection = try? JSONDecoder().decode(BakalariConnection.self, from: data) else {
            return .unreadable
        }
        return .connection(connection)
    }

    func save(_ connection: BakalariConnection) throws {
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
