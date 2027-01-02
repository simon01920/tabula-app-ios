// Which Bakaláři request follows which answer (SCHOOL_SYNC_BAKALARI §2–§4): the connect steps town → school → class → groups →
// alternating weeks → preview, and the refresh, on top of the core (`BakalariFinder`, `BakalariPage`, `BakalariTimetable`) and
// `BakalariClient` (the transport rules). Pure and Linux-tested with fake answers; the app copies the value out, awaits a step and
// copies it back. A public page needs no sign-in: there is no password anywhere here.
import Foundation
import TimetableCore

/// A refresh found that the stored class is not what it was (another name under its ID, or its ID gone). Nothing is applied until the
/// user answers "Which class are you in now?"; `suggestions` may be empty ("Choose Another Class" only).
public struct BakalariClassChanged: Error, Sendable {
    public var suggestions: [BakalariPage.SchoolClass]
}

public struct BakalariConnecting: Sendable {
    public enum Step: Hashable, Sendable {
        case town, school, chooseClass, chooseGroups, chooseWeek, preview
        /// The school typed by the address of its Bakaláři page (a school without a town, or not in the finder).
        case address
        /// The school or class cannot be read this way (not published, sign-in, empty, too large): say why and offer an import.
        case problem(BakalariError)
    }

    /// Errors that end the way through Bakaláři for this school: a page of their own instead of an alert.
    public static let closing: Set<BakalariError> = [.notPublished, .signInRequired, .empty, .tooLarge]

    /// The heading of the page of a `closing` error.
    public static func problemTitleKey(_ error: BakalariError) -> String { "bakalari.problem.title." + error.rawValue }

    public private(set) var step: Step
    /// The error of the last step (shown as an alert; `closing` ones also as the `problem` page).
    public private(set) var error: BakalariError?
    private let wire: any BakalariWire

    public private(set) var towns: [BakalariFinder.Town] = []
    public var townSearch = ""
    public private(set) var town: String?
    public private(set) var schools: [BakalariFinder.School] = []
    public var schoolSearch = ""
    /// A school typed by the address of its Bakaláři page (schools without a town in the finder, or not found by name).
    public var address = ""
    public private(set) var school: BakalariSchool?
    /// The finder's name of the school, or its host when it was typed.
    public private(set) var schoolName: String?
    public private(set) var classes: [BakalariPage.SchoolClass] = []
    public var classSearch = ""
    public private(set) var offeredWeeks: Set<BakalariWeekKind>?
    public private(set) var timetable: BakalariTimetable?
    /// This week and next week, when the school offers them and they could be read (else the changes are left out this time).
    public private(set) var dated: [BakalariPage] = []
    public private(set) var selection: BakalariTimetable.Selection?

    public init(wire: any BakalariWire) {
        self.wire = wire
        step = .town
    }

    /// Change Class (`selection == nil`, starts at the class list) or Choose Groups (the class stays, its groups are asked again).
    public init(wire: any BakalariWire, school: BakalariSchool, name: String, selection: BakalariTimetable.Selection?) {
        self.wire = wire
        self.school = school
        schoolName = name
        self.selection = selection
        step = .chooseClass
    }

    // MARK: Finder

    public var shownTowns: [BakalariFinder.Town] { BakalariFinder.search(townSearch, in: towns, text: \.name) }
    public var shownSchools: [BakalariFinder.School] { BakalariFinder.search(schoolSearch, in: schools, text: \.name) }
    public var shownClasses: [BakalariPage.SchoolClass] { BakalariFinder.search(classSearch, in: classes, text: \.name) }

    /// The town list, once per sheet.
    public mutating func loadTowns() async throws {
        error = nil
        guard towns.isEmpty else { return }
        let failure = try await Self.catching { towns = try BakalariFinder.towns(answer: try await send(.towns)) }
        note(failure)
    }

    public mutating func chooseTown(_ name: String) async throws {
        error = nil
        let failure = try await Self.catching {
            schools = try BakalariFinder.schools(answer: try await send(.schools(inTown: name)))
            town = name
            schoolSearch = ""
            step = .school
        }
        note(failure)
    }

    /// A school from the finder: its address is checked first (one bad row never hides the others).
    public mutating func chooseSchool(_ found: BakalariFinder.School, today: LocalDate) async throws {
        error = nil
        do {
            let school = try found.school()
            try await open(school, name: found.name, today: today)
        } catch let failure as BakalariError {
            note(failure)
        }
    }

    /// "Type the Address": the address page.
    public mutating func startAddress() {
        error = nil
        step = .address
    }

    /// The typed address.
    public mutating func openAddress(today: LocalDate) async throws {
        error = nil
        do {
            let school = try BakalariSchool(address: address)
            try await open(school, name: school.host, today: today)
        } catch let failure as BakalariError {
            note(failure)
        }
    }

    /// The class list of `school`. Another school than before forgets the class and groups.
    mutating func open(_ school: BakalariSchool, name: String, today: LocalDate) async throws {
        if school != self.school {
            selection = nil
            timetable = nil
            dated = []
        }
        let failure = try await Self.catching {
            let page = try BakalariPage(answer: try await send(.classList(school)), today: today)
            self.school = school
            schoolName = name
            classes = page.classes
            offeredWeeks = page.offeredWeeks
            classSearch = ""
            step = .chooseClass
        }
        note(failure)
    }

    /// Change Class / Choose Groups / the answer to "Which class are you in now?": the class list of the connection's school; with
    /// a selection (its class, by ID) or `classID` (the answer), on to that class's groups at once.
    public mutating func resume(today: LocalDate, classID: String? = nil) async throws {
        guard let school, let name = schoolName else { return }
        let kept = selection
        try await open(school, name: name, today: today)
        guard error == nil, let id = classID ?? kept?.classID else { return }
        selection = kept
        try await chooseClass(id, today: today)
    }

    // MARK: Class, groups, week

    /// Reads the class's permanent week, this week and next week. Groups chosen before stay when they still exist.
    public mutating func chooseClass(_ id: String, today: LocalDate) async throws {
        error = nil
        guard let school else { return }
        let before = selection
        let failure = try await Self.catching {
            let name = classes.first { $0.id == id }?.name ?? before?.className ?? ""
            let read: ReadClass
            do {
                read = try await Self.readClass(school, id: id, name: name, wire: wire, offered: offeredWeeks, today: today)
            } catch is BakalariClassChanged {
                throw BakalariError.classNotFound   // the list just read is out of date: choose again
            }
            timetable = read.timetable
            dated = read.dated
            var chosen = BakalariTimetable.Selection(classID: id, className: name)
            if let before, before.className == name || before.classID == id {
                let keys = Set(read.timetable.divisions.map(\.key))
                chosen.groups = before.groups.filter { keys.contains($0.key) }
            }
            // The same class ID under a new name (the class question's answer) keeps the groups; the scope is the class ID, so the
            // timetable and every derived ID stay by themselves. Another ID is another class, another timetable.
            selection = chosen
            if read.timetable.divisions.isEmpty { afterGroups() } else { step = .chooseGroups }
        }
        note(failure)
    }

    public func group(in division: BakalariTimetable.Division) -> String? { selection?.groups[division.key] }

    public mutating func setGroup(_ name: String?, in division: BakalariTimetable.Division) {
        selection?.groups[division.key] = name.flatMap { division.groups.contains($0) ? $0 : nil }
    }

    /// The groups' Continue.
    public mutating func confirmGroups() {
        error = nil
        afterGroups()
    }

    /// The week question when the user's lessons alternate and this and next week do not say which week is which.
    mutating func afterGroups() {
        guard let timetable, var chosen = selection else { return }
        do throws(BakalariError) { try timetable.check(chosen) } catch {
            note(error)
            return
        }
        guard timetable.needsWeekCycle(chosen) else {
            step = .preview
            return
        }
        switch timetable.detectWeek(dated, selection: chosen) {
        case .found(let anchor):
            chosen.weekAnchor = anchor
            selection = chosen
            step = .preview
        case .unclear: step = .chooseWeek
        case .notNeeded: step = .preview
        }
    }

    /// Names of the cycle weeks, in order ("L", "S").
    public var weekNames: [String] { timetable?.cycleLabels ?? [] }

    /// "This week is …": the week containing `today` is cycle week `week` (1…n).
    public mutating func chooseWeek(_ week: Int, containing today: LocalDate) {
        selection?.weekAnchor = BakalariTimetable.WeekAnchor(date: today, week: week)
        step = .preview
    }

    // MARK: Preview

    public struct Preview: Sendable {
        public var snapshot: SchoolSnapshot
        public var leftOut: BakalariTimetable.LeftOut
        /// Weekly lessons per school day, Monday first (days without any are absent).
        public var lessonsPerDay: [(day: Weekday, count: Int)] {
            let lessons = snapshot.timetable?.lessons ?? []
            return Weekday.allCases.map { day in (day, lessons.filter { $0.weekday == day }.count) }.filter { $0.count > 0 }
        }
    }

    /// What the connection brings now (from the pages already read: no request).
    public func preview(today: LocalDate) throws(BakalariError) -> Preview {
        guard let school, let timetable, let selection else { throw .unreadable }
        let (snapshot, leftOut) = try timetable.snapshot(school: school, selection: selection, dated: dated, today: today)
        return Preview(snapshot: snapshot, leftOut: leftOut)
    }

    // MARK: Reading a class (connect and refresh)

    struct ReadClass {
        var timetable: BakalariTimetable
        var dated: [BakalariPage]
    }

    /// The permanent week of the class `name`, asked by `id`. Tabula never switches the class by itself: when the page of `id` shows
    /// another class (a), or `id` is gone from a school that still publishes its class list (b), this throws `BakalariClassChanged`
    /// with the classes to offer: the one `id` now shows (a) and the one that now carries `name`, when exactly one does. This week
    /// and next week follow when offered; one that cannot be read leaves the changes out this time (a cancellation still cancels).
    static func readClass(_ school: BakalariSchool, id: String, name: String, wire: any BakalariWire,
                          offered: Set<BakalariWeekKind>?, today: LocalDate) async throws -> ReadClass {
        let page: BakalariPage
        do {
            page = try BakalariPage(answer: try await BakalariClient.send(try BakalariRequest.timetable(school, .permanent, classID: id), wire: wire),
                                    kind: .permanent, today: today)
        } catch BakalariError.notPublished {
            // (b) or a school that publishes nothing any more: the class list tells them apart.
            let list = try BakalariPage(answer: try await BakalariClient.send(.classList(school), wire: wire), today: today).classes
            guard !list.contains(where: { $0.id == id }) else { throw BakalariError.notPublished }
            let named = list.filter { $0.name == name }
            throw BakalariClassChanged(suggestions: named.count == 1 ? named : [])
        }
        guard page.selectedClassName == name else {
            let named = page.classes.filter { $0.name == name && $0.id != id }
            throw BakalariClassChanged(suggestions: page.classes.filter { $0.id == id } + (named.count == 1 ? named : []))
        }
        let timetable = try BakalariTimetable(permanent: page)
        var dated: [BakalariPage] = []
        for kind in [BakalariWeekKind.actual, .next] where offered?.contains(kind) ?? true {
            do {
                let answer = try await BakalariClient.send(try BakalariRequest.timetable(school, kind, classID: id), wire: wire)
                let week = try BakalariPage(answer: answer, kind: kind, today: today)
                if week.selectedClassName == name { dated.append(week) }
            } catch is BakalariError {
                continue
            }
        }
        return ReadClass(timetable: timetable, dated: dated)
    }

    // MARK: Helpers

    private func send(_ request: BakalariRequest) async throws -> Data { try await BakalariClient.send(request, wire: wire) }

    /// Bakaláři errors become `error`; cancellation goes on. Static, so the step may change `self` inside.
    private static func catching(_ body: () async throws -> Void) async throws -> BakalariError? {
        do {
            try await body()
            return nil
        } catch let error as BakalariError {
            return error
        }
    }

    private mutating func note(_ failure: BakalariError?) {
        guard let failure else { return }
        error = failure
        if Self.closing.contains(failure) { step = .problem(failure) }
    }
}
