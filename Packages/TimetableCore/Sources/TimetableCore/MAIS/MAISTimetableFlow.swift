import Foundation

// The public timetable of a MAIS portal as pure state (SCHOOL_SYNC_MAIS §1): faculty → term → programme → year → groups → export.
// Each picker is the server's own `<select>`; choosing posts the form back with the picker's `akcia`, and the next page brings
// the next picker's options. Options are read, never guessed (term IDs change every term). A saved `MAISChoice` walks the same
// steps without asking and stops with `choiceGone` when the university no longer offers one of its values.

public enum MAISStep: String, CaseIterable, Codable, Hashable, Sendable {
    case faculty, term, programme, year, groups

    var field: String {
        switch self {
        case .faculty: "zvolenaFakultaId"
        case .term: "zvoleneObdobieId"
        case .programme: "zvolenyStudijnyProgramStudiaId"
        case .year: "zvolenyRokStudiaPoradie"
        case .groups: "zvoleneSkupinyRozvrhovychJednotiekIds"
        }
    }

    /// The `akcia` the page's own `onchange` sends; groups have none.
    var action: String? {
        switch self {
        case .faculty: "zmen_fakultu"
        case .term: "zmen_obdobie"
        case .programme: "zmen_sps"
        case .year: "zmen_rok_studia"
        case .groups: nil
        }
    }

    public var l10nKey: String { "mais.step." + rawValue }
}

public struct MAISOption: Hashable, Sendable, Codable {
    public var value: String
    public var label: String

    public init(value: String, label: String) {
        self.value = value
        self.label = label
    }
}

/// The values picked so far; kept with the connection to refresh without asking.
public struct MAISChoice: Codable, Hashable, Sendable {
    public var faculty: String?
    public var term: String?
    public var programme: String?
    public var year: String?
    /// `nil` = not chosen yet; empty = no group (the timetable of the recommended study plan).
    public var groups: [String]?
    /// Groups chosen in the exported file (`MAISCalendar.groups`), one or more per level.
    public var fileGroups: [String]?

    public init(faculty: String? = nil, term: String? = nil, programme: String? = nil, year: String? = nil, groups: [String]? = nil,
                fileGroups: [String]? = nil) {
        self.faculty = faculty
        self.term = term
        self.programme = programme
        self.year = year
        self.groups = groups
        self.fileGroups = fileGroups
    }

    subscript(step: MAISStep) -> String? {
        get {
            switch step {
            case .faculty: faculty
            case .term: term
            case .programme: programme
            case .year: year
            case .groups: nil
            }
        }
        set {
            switch step {
            case .faculty: faculty = newValue
            case .term: term = newValue
            case .programme: programme = newValue
            case .year: year = newValue
            case .groups: break
            }
        }
    }

    /// `SchoolSnapshot.scope` of this choice. `connection` is the app's stable key of the connection (a UUID made when it was
    /// added), not a number of the school's. A term is its own timetable (an export holds one term), so the last term stays as it
    /// was; another group or programme of the same connection updates the same timetable.
    public func scope(university: MAISUniversity, connection: String) -> String {
        "\(university.id)|\(connection)|term:\(term ?? "")"
    }
}

public enum MAISFlowState: Hashable, Sendable {
    /// Send this and give the answer to `read`.
    case send(MAISRequest)
    /// Ask the user (one value; several for `.groups`), then call `choose`. `selected` is what the page has selected.
    case ask(MAISStep, options: [MAISOption], selected: [String])
    /// The exported calendar (iCalendar; MAIS sends it as `application/plain`): `MAISCalendar.read`.
    case calendar(Data)
}

public struct MAISTimetableFlow: Sendable, CustomStringConvertible, CustomReflectable {
    public let university: MAISUniversity
    public private(set) var choice: MAISChoice
    /// The step `choose` answers, or the one whose saved value is gone after `choiceGone`.
    public private(set) var step: MAISStep?
    private var form: HTML.Form?
    private var options: [MAISOption] = []
    private var isExporting = false
    private var lastPosted: MAISFormField?
    private var sent = 0, redirects = 0

    /// A whole run (every picker, the export and its redirects) needs about 9 requests; more means the page loops.
    static let maxRequests = 12
    static let maxRedirects = 3

    public init(university: MAISUniversity, choice: MAISChoice = MAISChoice()) {
        self.university = university
        self.choice = choice
    }

    // The last page's hidden fields stay out of logs and dumps.
    public var description: String { "MAISTimetableFlow(\(university.id), step: \(step?.rawValue ?? "-"))" }
    public var customMirror: Mirror { Mirror(self, children: ["university": university.id, "choice": choice, "step": step as Any]) }

    var page: URL { (university.portal ?? URL(string: "https://invalid.invalid/")!).appendingPathComponent("rozvrhy.mais") }

    /// The first request: the timetable page (it also starts the session).
    public mutating func start() throws(MAISError) -> MAISRequest {
        guard university.portal != nil, university.hasPublicTimetable else { throw .noTimetable }
        return try counted(.get(page))
    }

    private mutating func counted(_ request: MAISRequest) throws(MAISError) -> MAISRequest {
        sent += 1
        guard sent <= Self.maxRequests else { throw .pageChanged }
        return request
    }

    /// The export's redirect: exactly the portal's "report.htm" (SCHOOL_SYNC_MAIS §1), HTTPS, no query, fragment or escapes.
    func allowsRedirect(to url: URL) -> Bool {
        guard let portal = university.portal, MAISUniversity.isOnHost(url, of: portal),
              let components = URLComponents(url: url, resolvingAgainstBaseURL: false), components.fragment == nil,
              components.percentEncodedQuery == nil else { return false }
        let path = components.percentEncodedPath
        return !path.contains("%") && path == (portal.path.hasSuffix("/") ? portal.path : portal.path + "/") + "report.htm"
    }

    /// Reads the answer to the last request.
    public mutating func read(_ response: MAISResponse) throws(MAISError) -> MAISFlowState {
        guard MAISUniversity.isOnHost(response.url, of: university.portal) else { throw .notAllowed }
        guard response.body.count <= HTML.maxBytes else { throw .tooLarge }
        if isExporting {
            if (300..<400).contains(response.status) {
                guard let location = response.location, let next = URL(string: location, relativeTo: response.url)?.absoluteURL,
                      allowsRedirect(to: next) else { throw .notAllowed }
                redirects += 1
                guard redirects <= Self.maxRedirects else { throw .pageChanged }
                return .send(try counted(.get(next, referer: page)))
            }
            try Self.check(response.status)
            guard !response.body.isEmpty else { throw .emptyAnswer }
            guard MAISCalendar.isCalendar(response.body) else { throw .notACalendar }
            isExporting = false
            return .calendar(response.body)
        }
        if [404, 410].contains(response.status) { throw .noTimetable }
        try Self.check(response.status)
        guard !response.body.isEmpty else { throw .emptyAnswer }
        // Trnava and DTI answer the timetable address with their home page.
        guard response.url.absoluteString.contains("/rozvrhy.mais") else { throw .noTimetable }
        guard let tokens = HTML.tokens(response.body) else { throw .tooLarge }
        let forms = HTML.forms(tokens)
        guard let form = forms.first(where: { form in MAISStep.allCases.allSatisfy { form.select($0.field) != nil } }) else {
            // No timetable form at all (a home page at the same address) is no timetable; part of one is a changed page.
            let isPartial = forms.contains { form in form.id == "mainForm" || MAISStep.allCases.contains { form.select($0.field) != nil } }
            throw isPartial ? .pageChanged : .noTimetable
        }
        self.form = form
        return try next()
    }

    /// Answers the step `read` asked.
    public mutating func choose(_ values: [String]) throws(MAISError) -> MAISRequest {
        guard let step, isAsking, Set(values).isSubset(of: options.map(\.value)), step == .groups || values.count == 1 else {
            throw .notAllowed
        }
        isAsking = false
        if step == .groups {
            choice.groups = values
            return try export()
        }
        choice[step] = values[0]
        for later in MAISStep.allCases.drop(while: { $0 != step }).dropFirst() { choice[later] = nil }
        choice.groups = nil
        return try post(step, values[0])
    }

    private var isAsking = false

    private static func check(_ status: Int) throws(MAISError) {
        guard (200..<300).contains(status) else { throw .unavailable }
    }

    private mutating func next() throws(MAISError) -> MAISFlowState {
        guard let form else { throw .pageChanged }
        for step in MAISStep.allCases {
            let select = form.select(step.field)!
            let offered = select.options.filter { !$0.value.trimmingCharacters(in: .whitespaces).isEmpty }
                .map { MAISOption(value: $0.value, label: $0.label) }
            let selected = select.options.filter { $0.isSelected && !$0.value.isEmpty }.map(\.value)
            self.step = step
            options = offered
            if step == .groups {
                if let wanted = choice.groups {
                    guard Set(wanted).isSubset(of: offered.map(\.value)) else { throw .choiceGone }
                    return .send(try export())
                }
                if offered.isEmpty {
                    choice.groups = []
                    return .send(try export())
                }
                isAsking = true
                return .ask(.groups, options: offered, selected: selected)
            }
            var wanted = choice[step]
            if wanted == nil, offered.count == 1 { wanted = offered[0].value }
            if let wanted {
                guard offered.contains(where: { $0.value == wanted }) else { throw .choiceGone }
                choice[step] = wanted
                if selected == [wanted] { continue }
                return .send(try post(step, wanted))
            }
            guard !offered.isEmpty else { throw .nothingOffered }
            isAsking = true
            return .ask(step, options: offered, selected: selected)
        }
        throw .pageChanged
    }

    private mutating func post(_ step: MAISStep, _ value: String) throws(MAISError) -> MAISRequest {
        // The page still showing the old value after the post means the server ignored it: stop instead of posting forever.
        let field = MAISFormField(name: step.field, value: value)
        guard lastPosted != field else { throw .pageChanged }
        lastPosted = field
        return try counted(.post(page, form: form!.submission([step.field: [value], "akcia": [step.action!]]), referer: page))
    }

    private mutating func export() throws(MAISError) -> MAISRequest {
        isExporting = true
        var values: [String: [String]] = ["akcia": ["vytlac_kalendar"], "searchRadio": ["S"], "typRadio": ["typ_tyzdenny"],
                                          MAISStep.groups.field: choice.groups ?? []]
        for step in MAISStep.allCases where step != .groups { values[step.field] = [choice[step] ?? ""] }
        return try counted(.post(page, form: form!.submission(values), referer: page))
    }
}
