// The EduPage connection flow (docs/specs/SCHOOL_SYNC.md §3, §4, §6) as pure state. The screens show `step`, the app's transport
// sends the requests the methods return and hands the answers back. Nothing is sent or stored here; Linux-tested.
//
// Without sign-in: school → published / private / nothing → class → groups → week → preview.
// With sign-in:    sign in → second factor → school/child → what to get → (the steps above, with the session cookie).
import Foundation
import TimetableCore

/// Holds the session of the chosen account as an `EduPageSecret` (never encoded or printed); the password only passes through
/// `signIn(name:password:)` into the request.
public struct EduPageFlow: Sendable {
    public enum Step: Hashable, Sendable {
        case school
        /// "Your school shows its timetable only to signed-in users." Sign In / Import a Photo Instead.
        case signInRequired
        /// Nothing published: Import a Photo Instead (Sign In as a second choice).
        case nothingPublished
        case chooseClass
        /// One picker per division ("None" allowed).
        case chooseGroups
        /// Which week of the cycle this week is: the dated view did not say clearly.
        case chooseWeek
        case preview
        case signIn
        case secondFactor(EduPageSignIn.SecondFactor)
        /// Several schools or children.
        case chooseAccount
        /// Timetable, Changes, Grades, Homework, Tests and exams.
        case chooseParts
    }

    public enum Part: String, Codable, Hashable, Sendable, CaseIterable {
        case timetable, changes, grades, homework, exams
        public var l10nKey: String { "edupage.part." + rawValue }
    }

    public private(set) var step: Step = .school
    /// The school field. Typing another school forgets the one opened before, so every page (and the sign-in) shows and uses
    /// exactly what was typed last.
    public var schoolInput = "" {
        didSet { if let school, (try? EduPageSchool(input: schoolInput)) != school { self.school = nil } }
    }
    public private(set) var school: EduPageSchool?
    public private(set) var list: EduPageTimetableList?
    public private(set) var timetable: EduPageTimetableList.Entry?
    public private(set) var base: EduPageBase?
    public var classSearch = ""
    public private(set) var selection: EduPageBase.Selection?
    private var signedIn: [EduPageSignedIn] = []
    private var chosen: EduPageSignedIn?
    /// The accounts of the login, for the school/child picker.
    public var accounts: [EduPageAccount] { signedIn.map(\.account) }
    public var account: EduPageAccount? { chosen?.account }
    /// For the Keychain and the transport's cookie only.
    public var session: EduPageSecret? { chosen?.session }
    /// What to get; without sign-in only the timetable and its changes can be read.
    public var parts: Set<Part> = [.timetable, .changes]
    /// The last error, for an alert or an inline message (`l10nKey`).
    public private(set) var error: EduPageError?

    public init() {}

    /// A connection read again (refresh, Change Class, groups gone): school, the saved choice (`nil` = choose the class again)
    /// and parts. After `received(timetable:)` the step is `chooseGroups` or `preview`; gone groups set `groupsChanged`.
    public init(resuming school: EduPageSchool, selection: EduPageBase.Selection?, parts: Set<Part>) {
        schoolInput = school.subdomain
        self.school = school
        self.selection = selection
        self.parts = parts
    }

    /// Every refresh with the dated view: the week of the cycle checked again (`EduPageBase.refreshed`, SCHOOL_SYNC §2).
    public mutating func refreshWeek(dated answers: [Data], today: LocalDate) {
        guard let base, let selection else { return }
        self.selection = base.refreshed(selection, dated: answers.compactMap { try? EduPageDated(answer: $0) }, today: today)
    }

    // MARK: School

    /// Checks the field; the request to send first (it also gets the session cookie), or `nil` with `error` set.
    public mutating func submitSchool() -> EduPageRequest? {
        do {
            school = try EduPageSchool(input: schoolInput)
            error = nil
            return .timetablePage
        } catch {
            self.error = error
            return nil
        }
    }

    /// After the timetable page: the list of the school year containing `today`.
    public func listRequest(today: LocalDate) -> EduPageRequest { .timetableList(year: EduPageTimetableList.schoolYear(of: today)) }

    /// The list answer: the timetable request when one is published, else the private or nothing-published step.
    public mutating func received(list answer: Data, today: LocalDate) -> EduPageRequest? {
        guard let list = record({ try EduPageTimetableList(answer: answer) }) else { return nil }
        self.list = list
        switch list.availability(today: today) {
        case .published(let entry):
            timetable = entry
            return .timetable(number: entry.number)
        case .signInRequired:
            step = .signInRequired
        case .nothingPublished:
            step = .nothingPublished
        }
        return nil
    }

    public mutating func received(timetable answer: Data) {
        guard let base = record({ try EduPageBase(answer: answer) }) else { return }
        self.base = base
        if let id = classID, base.classes.contains(where: { $0.id == id }), let selection {
            // A refresh whose groups are gone asks again instead of reading fewer lessons.
            if (try? base.check(selection)) == nil {
                error = .groupsChanged
                self.selection?.groups = [:]
                step = .chooseGroups
                return
            }
            step = base.divisions(ofClass: id).isEmpty ? .preview : .chooseGroups
        } else {
            selection = nil
            step = .chooseClass
        }
    }

    // MARK: Class and groups

    /// Classes matching the search (name contains it, ignoring case and accents).
    public var classes: [EduPageBase.Named] {
        let search = classSearch.trimmingCharacters(in: .whitespaces)
        return (base?.classes ?? []).filter { search.isEmpty || $0.name.range(of: search, options: [.caseInsensitive, .diacriticInsensitive]) != nil }
    }

    /// The chosen class's ID in the timetable read last (the selection keeps names: EduPage renumbers between versions).
    var classID: String? { selection.flatMap { selection in base?.classes.first { $0.name == selection.className }?.id } }

    public var divisions: [EduPageBase.Division] { classID.flatMap { base?.divisions(ofClass: $0) } ?? [] }

    /// The subjects a division's groups are taught, for the groups page's section titles.
    public func subjects(of division: EduPageBase.Division) -> [String] { base?.subjectNames(of: division) ?? [] }

    public mutating func chooseClass(_ id: String) {
        guard let base, let chosen = base.classes.first(where: { $0.id == id }) else { error = .classNotFound; return }
        selection = EduPageBase.Selection(className: chosen.name)
        step = base.divisions(ofClass: id).isEmpty ? .preview : .chooseGroups
    }

    func key(of division: EduPageBase.Division) -> String? {
        classID.flatMap { base?.divisionKeys(ofClass: $0).first { $0.division == division }?.key }
    }

    /// The group chosen in a division; `nil` = "None".
    public func group(in division: EduPageBase.Division) -> String? {
        guard let key = key(of: division), let name = selection?.groups[key] else { return nil }
        return division.groups.first { $0.name == name }?.id
    }

    public mutating func setGroup(_ groupID: String?, in division: EduPageBase.Division) {
        guard let key = key(of: division) else { return }
        selection?.groups[key] = division.groups.first { $0.id == groupID }?.name
    }

    /// Picks the term when the timetable has several (index into `base.terms`); without a pick it follows the date.
    public mutating func setTerm(_ term: Int) {
        guard let count = base?.terms.count, (0..<count).contains(term) else { return }
        selection?.term = term
    }

    /// After the groups: preview, unless the week cycle is unknown. Then the dated weeks are asked (when the school allows it),
    /// else the user is.
    public mutating func confirmGroups(today: LocalDate) -> [EduPageRequest] {
        guard let base, let selection else { return [] }
        guard base.needsWeekCycle(selection, today: today), selection.weekAnchor == nil else {
            step = .preview
            return []
        }
        guard list?.datedAllowed == true else { step = .chooseWeek; return [] }
        return datedRequests(today: today)
    }

    /// The days whose changes are read: today and the next 13.
    public static func changeRange(today: LocalDate) -> LocalDateRange { LocalDateRange(start: today, end: today.adding(days: 13)) }

    /// One request per week of `changeRange` (EduPage answers one week per call).
    public func datedRequests(today: LocalDate) -> [EduPageRequest] {
        guard let classID, list?.datedAllowed == true else { return [] }
        let range = Self.changeRange(today: today)
        var monday = RotationResolver(scheme: .none, firstWeekday: .monday).startOfWeek(containing: range.start)
        var requests: [EduPageRequest] = []
        while monday <= range.end {
            let from = max(monday, range.start), to = min(monday.adding(days: 6), range.end)
            requests.append(.dated(year: EduPageTimetableList.schoolYear(of: from), from: from, to: to, classID: classID))
            monday = monday.adding(days: 7)
        }
        return requests
    }

    /// The dated answers asked by `confirmGroups`: week A found → preview, unclear → ask.
    public mutating func received(dated answers: [Data], today: LocalDate) {
        guard let base, let selection else { return }
        let dated = answers.compactMap { try? EduPageDated(answer: $0) }
        switch base.detectWeek(dated, selection: selection, today: today) {
        case .found(let anchor):
            self.selection?.weekAnchor = anchor
            step = .preview
        case .notNeeded:
            step = .preview
        case .unclear:
            step = .chooseWeek
        }
    }

    /// The user's answer: the week containing `date` is cycle week `week` (1 = A).
    public mutating func chooseWeek(_ week: Int, containing date: LocalDate) {
        selection?.weekAnchor = EduPageBase.WeekAnchor(date: date, week: week)
        step = .preview
    }

    /// Names of the cycle weeks for the question ("A", "B" or the school's names).
    public var weekNames: [String] { base?.weeks.map { $0.short ?? $0.name } ?? [] }

    // MARK: Preview

    /// The snapshot to preview and apply, with what was left out; `dated` (from `datedRequests`) adds the changes when they are
    /// asked for. When one week could not be read, no changes are applied this time (`changes == nil` changes nothing).
    public func snapshot(today: LocalDate, dated: [Data] = []) throws(EduPageError) -> (SchoolSnapshot, EduPageBase.LeftOut) {
        guard let base, let school, let selection else { throw .unreadable }
        var (snapshot, leftOut) = try base.snapshot(school: school, selection: selection, today: today)
        if parts.contains(.changes), !dated.isEmpty {
            let decoded = dated.compactMap { try? EduPageDated(answer: $0) }
            guard decoded.count == dated.count else {
                leftOut.unreadableChanges = dated.count - decoded.count
                return (snapshot, leftOut)
            }
            let result = base.addingChanges(decoded, to: snapshot, selection: selection, range: Self.changeRange(today: today))
            snapshot = result.0
            leftOut.unreadableChanges = result.unreadable
        }
        return (snapshot, leftOut)
    }

    /// The counts the preview shows: what applying would add, change and remove in `database`. `today`: the same day the apply
    /// passes (`applySchoolSync(…, today:)`), so the frozen past is left out here as there.
    public static func preview(_ snapshot: SchoolSnapshot, previous: SchoolSnapshot? = nil,
                               database: TabulaDatabase, today: LocalDate) -> Result<[SchoolSyncKind: SchoolSyncCount], SchoolSyncError> {
        Result { () throws(SchoolSyncError) in
            try SchoolSyncPlanner.plan(previous: previous, current: snapshot, database: database,
                                       timetableID: SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope),
                                       confirmed: true, today: today).counts
        }
    }

    // MARK: Sign-in

    /// "Sign In" from the private step, the preview's "Also get grades and homework?", or the start.
    public mutating func startSignIn() {
        error = nil
        step = .signIn
    }

    /// The login request; `nil` (with `error`) when the school field is not valid yet.
    public mutating func signIn(name: String, password: EduPageSecret) -> EduPageRequest? {
        if school == nil { _ = submitSchool() }
        guard let school else { return nil }
        return .mobileLogin(school: school, name: name, password: password)
    }

    /// The login answer: one account → its second factor or the parts; several → the user picks.
    public mutating func received(login answer: Data) {
        guard let accounts = record({ try EduPageSignIn.accounts(answer: answer) }) else { return }
        signedIn = accounts
        // One account at the school typed goes on by itself; another school is only used after the user picked it, so a
        // second-factor sign-in never sends the password to a school the user did not choose.
        if accounts.count == 1, accounts[0].account.school == school { chooseAccount(accounts[0].account) } else { step = .chooseAccount }
    }

    public mutating func chooseAccount(_ account: EduPageAccount) {
        guard let found = signedIn.first(where: { $0.account == account }) else { return }
        chosen = found
        school = account.school
        if account.needsSecondFactor { step = .secondFactor(EduPageSignIn.SecondFactor(deviceNames: [], email: nil)) } else { showParts() }
    }

    /// The second-factor page (devices, masked e-mail).
    public mutating func received(secondFactorPage page: Data) {
        guard let factor = record({ try EduPageSignIn.secondFactor(page: page) }) else { return }
        step = .secondFactor(factor)
    }

    /// A poll answer: the request that finishes the login once confirmed; `expired` sets the error.
    public mutating func received(poll answer: Data) -> EduPageRequest? {
        switch EduPageSignIn.confirmation(answer: answer) {
        case .waiting: return nil
        case .expired: error = .secondFactorExpired; return nil
        case .confirmed(let secret): return .twoFactorComplete(secret: secret)
        }
    }

    /// The answer of finishing the login (after the app's confirmation or the typed e-mail code).
    public mutating func received(secondFactorDone answer: Data) {
        guard let result = record({ try EduPageSignIn.webLogin(answer: answer) }) else { return }
        if case .signedIn(let session) = result {
            if let session { chosen?.session = session }
            chosen?.account.needsSecondFactor = false
            showParts()
        }
    }

    private mutating func showParts() {
        parts = Set(Part.allCases)
        step = .chooseParts
    }

    /// After "what to get": the requests that read the chosen parts, in order (timetable first, through the public calls with
    /// the session cookie).
    public mutating func confirmParts(today: LocalDate) -> [EduPageRequest] {
        var requests: [EduPageRequest] = []
        if parts.contains(.timetable) || parts.contains(.changes) { requests += [.timetablePage, listRequest(today: today)] }
        if parts.contains(.grades) { requests += [.grades(halfYear: "P1"), .grades(halfYear: "P2")] }
        if parts.contains(.homework) || parts.contains(.exams) {
            let range = Self.homeworkRange(today: today)
            requests.append(.homework(from: range.start, to: range.end))
        }
        return requests
    }

    /// The dates homework and tests are read for.
    public static func homeworkRange(today: LocalDate) -> LocalDateRange { LocalDateRange(start: today.adding(days: -30), end: today.adding(days: 120)) }

    /// `snapshot` with the signed-in parts: the grade pages (P1, P2) and the homework page, as far as `parts` asks for them.
    /// `studentID`: the child a parent account switched to; a page of another pupil is refused (`wrongChild`). Returns the
    /// number of grades and items left out.
    public func adding(gradePages: [Data], homeworkPage: Data?, to snapshot: SchoolSnapshot, today: LocalDate,
                       studentID: String? = nil) throws(EduPageError) -> (SchoolSnapshot, leftOut: Int) {
        var result = snapshot, leftOut = 0
        if parts.contains(.grades), !gradePages.isEmpty {
            var grades: [SchoolGrade] = []
            for page in gradePages {
                let read = try EduPageGrades.result(page: page, studentID: studentID)
                result.addSubjects(read.subjects)
                grades += read.grades
                leftOut += read.leftOut
            }
            result.grades = SchoolPart(items: grades)
        }
        if let homeworkPage, parts.contains(.homework) || parts.contains(.exams) {
            let read = try EduPageHomework.result(page: homeworkPage, studentID: studentID)
            result.addSubjects(read.subjects)
            leftOut += read.leftOut
            let range = Self.homeworkRange(today: today)
            if parts.contains(.homework) { result.tasks = SchoolPart(items: read.tasks, range: range) }
            if parts.contains(.exams) { result.exams = SchoolPart(items: read.exams, range: range) }
        }
        return (result, leftOut)
    }

    // MARK: Errors

    private mutating func record<T>(_ decode: () throws -> T) -> T? {
        do {
            let value = try decode()
            error = nil
            return value
        } catch {
            self.error = error as? EduPageError ?? .unreadable
            return nil
        }
    }
}
