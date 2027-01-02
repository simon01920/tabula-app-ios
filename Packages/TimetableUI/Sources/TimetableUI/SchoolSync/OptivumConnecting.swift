// Which Optivum request follows which answer (SCHOOL_SYNC_OPTIVUM §4, §4a): the connect steps plan address → class (searchable)
// → one group question per divided subject → preview, and the reads a refresh shares, on top of the core and `OptivumClient`.
// Pure and Linux-tested with fake answers; the app copies the value out, awaits a step and copies it back. A public plan needs no
// sign-in: there is no password anywhere here.
import Foundation
import TimetableCore

public struct OptivumConnecting: Sendable {
    public enum Step: Hashable, Sendable {
        case address, chooseClass, chooseGroups, preview
        /// The address is an EduPage school's (`eduPageHost`), whatever its scheme: the EduPage connection reads it (with its changes).
        case eduPage
        /// The address cannot be read this way (not Optivum, http only, no plan, too large): say why and offer an import.
        case problem(OptivumError)
    }

    /// Errors that end the way through Optivum for this address: a page of their own instead of an alert.
    public static let closing: Set<OptivumError> = [.notOptivum, .notSecure, .notPublished, .tooLarge]

    /// The heading of the page of a `closing` error.
    public static func problemTitleKey(_ error: OptivumError) -> String { "optivum.problem.title." + error.rawValue }

    public private(set) var step: Step
    /// The error of the last step (shown as an alert; `closing` ones also as the `problem` page).
    public private(set) var error: OptivumError?
    private let wire: any OptivumWire

    /// What the user typed or pasted.
    public var address = ""
    public private(set) var school: OptivumSchool?
    /// The EduPage host the address named (`eduPage` step): the EduPage sheet starts with it.
    public private(set) var eduPageHost: String?
    /// The class list last read.
    public private(set) var list: OptivumClassList?
    public var classes: [OptivumClassList.Entry] { list?.classes ?? [] }
    public var classSearch = ""
    public private(set) var timetable: OptivumTimetable?
    /// The class by name and the answers given so far (a subject without an answer is absent).
    public private(set) var selection: OptivumTimetable.Selection?

    public init(wire: any OptivumWire) {
        self.wire = wire
        step = .address
    }

    /// Change Class (`selection == nil`, the class list) or Choose Groups (the class stays, its groups are asked again).
    public init(wire: any OptivumWire, school: OptivumSchool, selection: OptivumTimetable.Selection?) {
        self.wire = wire
        self.school = school
        self.selection = selection
        address = school.key
        step = .chooseClass
    }

    public var shownClasses: [OptivumClassList.Entry] { BakalariFinder.search(classSearch, in: classes, text: \.name) }

    /// The typed address → the class list. An EduPage address goes to the EduPage connection without a request.
    public mutating func openAddress() async throws {
        error = nil
        // Before the https check: `http://x.edupage.org` is an EduPage school too. Nothing is sent either way.
        let text = address.trimmingCharacters(in: .whitespacesAndNewlines)
        if let host = URLComponents(string: text.contains("://") ? text : "https://" + text)?.host?.lowercased(),
           host == "edupage.org" || host.hasSuffix(".edupage.org") {
            eduPageHost = host
            step = .eduPage
            return
        }
        do {
            let school = try OptivumSchool(address: address)
            if school != self.school {
                selection = nil
                timetable = nil
            }
            try await loadClasses(school)
        } catch let failure as OptivumError {
            note(failure)
        }
    }

    /// Change Class / Choose Groups: the class list again; with a selection, on to that class (by name) at once.
    public mutating func resume() async throws {
        guard let school else { return }
        error = nil
        let kept = selection
        do {
            try await loadClasses(school)
            guard let kept, let list else { return }
            selection = kept
            try await open(try list.entry(named: kept.className))
        } catch let failure as OptivumError {
            note(failure)
        }
    }

    private mutating func loadClasses(_ school: OptivumSchool) async throws {
        list = try await Self.readList(school, wire: wire)
        self.school = school
        classSearch = ""
        step = .chooseClass
    }

    /// Reads the class's page. Groups chosen before stay for the subjects still divided with that mark.
    public mutating func chooseClass(_ entry: OptivumClassList.Entry) async throws {
        error = nil
        do { try await open(entry) } catch let failure as OptivumError { note(failure) }
    }

    private mutating func open(_ entry: OptivumClassList.Entry) async throws {
        guard let school else { return }
        let read = try await Self.readClass(school, entry, wire: wire)
        var chosen = OptivumTimetable.Selection(className: entry.name)
        if let before = selection, before.className == entry.name {
            chosen.groups = before.groups.filter { choice in
                read.divisions.first { $0.key == choice.key }.map { choice.value.isEmpty || $0.groups.contains(choice.value) } ?? false
            }
        }
        timetable = read
        selection = chosen
        step = read.divisions.isEmpty ? .preview : .chooseGroups
    }

    /// The answer for `division`: a mark, "" (none of them) or `nil` (not answered yet).
    public func group(in division: OptivumTimetable.Division) -> String? { selection?.groups[division.key] }

    public mutating func setGroup(_ mark: String?, in division: OptivumTimetable.Division) {
        selection?.groups[division.key] = mark.flatMap { $0.isEmpty || division.groups.contains($0) ? $0 : nil }
    }

    /// Every divided subject has an answer ("" counts): the groups' Continue.
    public var hasAllGroups: Bool {
        guard let timetable, let selection else { return false }
        return timetable.divisions.allSatisfy { selection.groups[$0.key] != nil }
    }

    public mutating func confirmGroups() {
        error = nil
        guard let timetable, let selection else { return }
        do throws(OptivumError) { try timetable.check(selection) } catch {
            note(error)
            return
        }
        step = .preview
    }

    // MARK: Preview

    public struct Preview: Sendable {
        public var snapshot: SchoolSnapshot
        public var leftOut: OptivumTimetable.LeftOut
        public var plan: OptivumConnection.Plan
        /// Weekly lessons per school day, Monday first (days without any are absent).
        public var lessonsPerDay: [(day: Weekday, count: Int)] {
            let lessons = snapshot.timetable?.lessons ?? []
            return Weekday.allCases.map { day in (day, lessons.filter { $0.weekday == day }.count) }.filter { $0.count > 0 }
        }
    }

    /// What the connection brings now (from the page already read: no request).
    public func preview() throws(OptivumError) -> Preview {
        guard let school, let timetable, let selection else { throw .unreadable }
        let (snapshot, leftOut) = try timetable.snapshot(school: school, selection: selection)
        return Preview(snapshot: snapshot, leftOut: leftOut, plan: .init(timetable.page))
    }

    // MARK: Reading (connect and refresh)

    /// The class list from `lista.html`; when that is not there or lists no class, from the start page (an export with the list
    /// on it, §4). Any other answer of the start page keeps the list's error.
    static func readList(_ school: OptivumSchool, wire: any OptivumWire) async throws -> OptivumClassList {
        do {
            return try OptivumClassList(answer: try await OptivumClient.send(.list(school), wire: wire))
        } catch OptivumError.notPublished {
            do {
                return try OptivumClassList(answer: try await OptivumClient.send(.index(school), wire: wire))
            } catch let error as OptivumError where error != .notOptivum {
                throw error
            } catch is OptivumError {
                throw OptivumError.notPublished
            }
        }
    }

    /// The plan of `entry`. A page naming another class is `classNotFound` (look it up by name again; never a silent switch).
    static func readClass(_ school: OptivumSchool, _ entry: OptivumClassList.Entry, wire: any OptivumWire) async throws -> OptivumTimetable {
        let page = try OptivumClassPage(answer: try await OptivumClient.send(try OptivumRequest.classPage(school, entry), wire: wire))
        guard page.className == entry.name else { throw OptivumError.classNotFound }
        return try OptivumTimetable(page: page)
    }

    // MARK: Helpers

    private mutating func note(_ failure: OptivumError) {
        error = failure
        if Self.closing.contains(failure) { step = .problem(failure) }
    }
}
