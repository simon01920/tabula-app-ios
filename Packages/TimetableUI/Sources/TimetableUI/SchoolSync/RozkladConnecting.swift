// Which ПС-Розклад request follows which answer (SCHOOL_SYNC_ROZKLAD §4, §4a): the connect steps university address → group
// (searchable, up to 20 000) → subgroups to hide (only when the answer has any) → preview, on top of the core and `RozkladClient`.
// Pure and Linux-tested with fake answers; the app copies the value out, awaits a step and copies it back. A public export needs
// no sign-in: there is no password anywhere here.
import Foundation
import TimetableCore

public struct RozkladConnecting: Sendable {
    public enum Step: Hashable, Sendable {
        case address, chooseGroup, chooseSubgroups, preview
        /// The server cannot be read this way (no public export, http only, too large): say why and offer an import.
        case problem(RozkladError)
    }

    /// Errors that end the way through ПС-Розклад for this address: a page of their own instead of an alert.
    public static let closing: Set<RozkladError> = [.notPublished, .notSecure, .tooLarge]

    /// The heading of the page of a `closing` error.
    public static func problemTitleKey(_ error: RozkladError) -> String { "rozklad.problem.title." + error.rawValue }

    /// Most groups the list shows at once (a server may list 20 000): the search narrows it.
    public static let shownLimit = 100

    public private(set) var step: Step
    /// The error of the last step (shown as an alert; `closing` ones also as the `problem` page).
    public private(set) var error: RozkladError?
    private let wire: any RozkladWire

    /// What the user typed or pasted.
    public var address = ""
    public private(set) var university: RozkladUniversity?
    public private(set) var groups: [RozkladGroup] = [] {
        didSet { foldedNames = RozkladGroup.folded(groups) }   // once per list, not per keystroke or redraw
    }
    private var foldedNames: [String] = []
    public var groupSearch = ""
    public private(set) var selection: RozkladTimetable.Selection?
    /// The lessons answer for the chosen group, and the request it answers.
    public private(set) var fetched: RozkladRefresh.Fetched?
    /// The subgroup, stream and elective texts of the answer (what may be hidden).
    public private(set) var subgroups: [String] = []

    public init(wire: any RozkladWire) {
        self.wire = wire
        step = .address
    }

    /// Choose Group / the answer to a group question: the connection's server, its group list; the hidden subgroups stay when
    /// the same group is chosen again.
    public init(wire: any RozkladWire, university: RozkladUniversity, selection: RozkladTimetable.Selection?) {
        self.wire = wire
        self.university = university
        self.selection = selection
        address = university.key
        step = .chooseGroup
    }

    /// The groups matching the search, at most `shownLimit`, and how many match in all.
    public var shownGroups: (groups: [RozkladGroup], total: Int) {
        let found = RozkladGroup.search(groups, folded: foldedNames, text: groupSearch)
        return (Array(found.prefix(Self.shownLimit)), found.count)
    }

    /// The typed address → the group list.
    public mutating func openAddress() async throws {
        error = nil
        do {
            let university = try RozkladUniversity(address: address)
            if university != self.university {
                selection = nil
                fetched = nil
            }
            try await loadGroups(university)
        } catch let failure as RozkladError {
            note(failure)
        }
    }

    /// Choose Group: the group list of the connection's server again.
    public mutating func resume() async throws {
        guard let university else { return }
        error = nil
        do { try await loadGroups(university) } catch let failure as RozkladError { note(failure) }
    }

    private mutating func loadGroups(_ university: RozkladUniversity) async throws {
        groups = try RozkladGroup.list(answer: try await RozkladClient.send(.groupList(university), wire: wire))
        self.university = university
        groupSearch = ""
        step = .chooseGroup
    }

    /// Reads the group's lessons for last week and the next five. Subgroups hidden before stay when they still occur.
    public mutating func chooseGroup(_ group: RozkladGroup, now: Date) async throws {
        error = nil
        guard let university else { return }
        do {
            let read = try await RozkladRefresh.fetch(university, groupID: group.id, wire: wire, now: now)
            var chosen = RozkladTimetable.Selection(group)
            let texts = RozkladTimetable.groupTexts(read.lessons)
            if let before = selection, before.groupID == group.id { chosen.hiddenGroups = before.hiddenGroups.intersection(texts) }
            selection = chosen
            fetched = read
            subgroups = texts
            step = texts.isEmpty ? .preview : .chooseSubgroups
        } catch let problem as RozkladConnection.Problem {
            note(RozkladError(rawValue: problem.rawValue) ?? .unreadable)
        }
    }

    public func isHidden(_ text: String) -> Bool { selection?.hiddenGroups.contains(text) ?? false }

    public mutating func setHidden(_ text: String, _ hidden: Bool) {
        guard subgroups.contains(text) else { return }
        if hidden { selection?.hiddenGroups.insert(text) } else { selection?.hiddenGroups.remove(text) }
    }

    /// The subgroups' Continue.
    public mutating func confirmSubgroups() {
        error = nil
        step = .preview
    }

    // MARK: Preview

    public struct Preview: Sendable {
        public var sync: RozkladTimetable.Sync
        /// The answer has no lesson at all (`noLessons` on a first connect): Add applies it anyway, after saying so.
        public var hasNoLessons: Bool

        public var snapshot: SchoolSnapshot { sync.snapshot }
        /// Lessons from today on per date, in date order (past days of the answer are not counted).
        public var lessonsPerDay: [(day: LocalDate, count: Int)] {
            let days = (snapshot.timetable?.lessons ?? []).compactMap(\.validity?.start).filter { $0 >= sync.today }
            return Dictionary(grouping: days, by: { $0 }).map { ($0.key, $0.value.count) }.sorted { $0.day < $1.day }
        }
        /// Lessons the university cancelled, still shown (as cancelled).
        public var cancelled: Int { sync.leftOut.cancelled }
    }

    /// What the connection brings now (from the answer already read: no request). `stored`: the snapshot the connection file
    /// holds for this group, or `RozkladConnecting.stored(forConnecting:…)`; `database`: the one Add is applied to.
    public func preview(stored: SchoolSnapshot?, database: TabulaDatabase, now: Date) throws -> Preview {
        guard let fetched, let selection, let university else { throw RozkladError.unreadable }
        let id = SchoolSyncPlanner.timetableID(source: RozkladConnection.source, scope: RozkladConnection.scope(university, groupID: selection.groupID))
        func plan(_ confirmed: Bool) throws -> RozkladTimetable.Sync {
            try RozkladTimetable.plan(stored: stored, answer: fetched.lessons, request: fetched.request, selection: selection, now: now,
                                      database: database, timetableID: id, confirmed: confirmed)
        }
        do {
            return Preview(sync: try plan(false), hasNoLessons: false)
        } catch SchoolSyncError.noLessons {
            return Preview(sync: try plan(true), hasNoLessons: true)
        } catch SchoolSyncError.suspiciousAnswer {
            return Preview(sync: try plan(true), hasNoLessons: false)   // the user sees the counts: Add is their confirmation
        }
    }

    /// The `stored` of a connect: `connection` is the one the connection file holds (§4a). Its snapshot when it is this group's
    /// and the timetable still exists, else the shared rule (`SchoolSnapshot.previousForConnecting(stored:…)`): a deleted
    /// timetable is made afresh, a Delete is connected again as new.
    public static func stored(forConnecting fetched: RozkladRefresh.Fetched, selection: RozkladTimetable.Selection, connection: RozkladConnection?,
                              database: TabulaDatabase, now: Date) -> SchoolSnapshot? {
        let scope = RozkladConnection.scope(fetched.request.university, groupID: selection.groupID)
        let id = SchoolSyncPlanner.timetableID(source: RozkladConnection.source, scope: scope)
        guard let current = try? RozkladTimetable.plan(stored: nil, answer: fetched.lessons, request: fetched.request, selection: selection,
                                                       now: now, database: database, timetableID: id, confirmed: true) else { return nil }
        return SchoolSnapshot.previousForConnecting(stored: connection?.scope == scope ? connection?.previous : nil, current: current.snapshot,
                                                    database: database, today: current.today)
    }

    // MARK: Helpers

    private mutating func note(_ failure: RozkladError) {
        error = failure
        if Self.closing.contains(failure) { step = .problem(failure) }
    }
}
