import Foundation

// MAIS (ITernal, version 26.1215.1): universities, request and response values, errors (docs/specs/SCHOOL_SYNC_MAIS.md).
// No networking here: the app's transport sends `MAISRequest`s one after another (never in parallel, the server keeps page
// state), keeps the JSESSIONID cookie, refuses redirects to another host and hands back `MAISResponse`s.

/// A university that runs MAIS. Addresses were seen on the universities' own pages on 2026-12-31.
public struct MAISUniversity: Codable, Hashable, Sendable, Identifiable {
    public var id: String
    public var name: String
    /// The public portal ("…/maisportal/"), `nil` when none is known.
    public var portal: URL?
    /// The portal's timetable page offers "Export do iCal" without sign-in.
    public var hasPublicTimetable: Bool
    /// The student pages ("…/student/") for sign-in, `nil` when not known.
    public var student: URL?

    public init(id: String, name: String, portal: URL?, hasPublicTimetable: Bool, student: URL?) {
        self.id = id
        self.name = name
        self.portal = portal
        self.hasPublicTimetable = hasPublicTimetable
        self.student = student
    }

    /// The sign-in page for the web view (the student signs in there; Tabula never sees the password).
    public var signInPage: URL? { student.map { $0.appendingPathComponent("login.mais") } }

    /// Only HTTPS addresses on the host of `base` are ever requested or followed.
    static func isOnHost(_ url: URL, of base: URL?) -> Bool {
        guard let host = base?.host?.lowercased() else { return false }
        return url.scheme?.lowercased() == "https" && url.host?.lowercased() == host && url.user == nil && url.password == nil && url.port == nil
    }

    private static func url(_ text: String) -> URL { URL(string: text)! }

    /// The universities on https://www.mais.sk/sk/skoly. Trnava and DTI switched the public timetable off; VŠBM's portal was not found.
    public static let all: [MAISUniversity] = [
        MAISUniversity(id: "tuke", name: "Technická univerzita v Košiciach", portal: url("https://maisportal.tuke.sk/portal/"),
                       hasPublicTimetable: true, student: url("https://student.tuke.sk/student/")),
        MAISUniversity(id: "unipo", name: "Prešovská univerzita v Prešove", portal: url("https://student.unipo.sk/maisportal/"),
                       hasPublicTimetable: true, student: url("https://student.unipo.sk/student/")),
        MAISUniversity(id: "szu", name: "Slovenská zdravotnícka univerzita v Bratislave", portal: url("https://www.szumais.sk/maisportal/"),
                       hasPublicTimetable: true, student: url("https://www.szumais.sk/student/")),
        MAISUniversity(id: "aos", name: "Akadémia ozbrojených síl generála M. R. Štefánika", portal: url("https://mais.aos.sk/maisportal/"),
                       hasPublicTimetable: true, student: nil),
        MAISUniversity(id: "apz", name: "Akadémia Policajného zboru v Bratislave", portal: url("https://mais.akademiapz.sk/maisportal/"),
                       hasPublicTimetable: true, student: url("https://mais.akademiapz.sk/student/")),
        MAISUniversity(id: "bisla", name: "Bratislavská medzinárodná škola liberálnych štúdií", portal: url("https://mais.bisla.sk/maisportal/"),
                       hasPublicTimetable: true, student: url("https://mais.bisla.sk/student/")),
        MAISUniversity(id: "truni", name: "Trnavská univerzita v Trnave", portal: url("https://student.truni.sk/maisportal/"),
                       hasPublicTimetable: false, student: url("https://student.truni.sk/student/")),
        // shortcut: the university page links http://mais.dti.sk/student/; HTTPS there is not checked yet, check it with a DTI student.
        MAISUniversity(id: "dti", name: "Vysoká škola DTI", portal: url("https://mais.dti.sk/maisportal/"),
                       hasPublicTimetable: false, student: url("https://mais.dti.sk/student/")),
        MAISUniversity(id: "vsbm", name: "Vysoká škola bezpečnostného manažérstva v Košiciach", portal: nil, hasPublicTimetable: false,
                       student: nil),
    ]
}

public struct MAISFormField: Hashable, Sendable, Codable {
    public var name: String
    public var value: String

    public init(name: String, value: String) {
        self.name = name
        self.value = value
    }
}

/// One request for the app's transport. Its description and mirror show method, host and path only (no query, headers or form).
public struct MAISRequest: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var method: String
    public var url: URL
    public var headers: [String: String]
    /// Sent as `application/x-www-form-urlencoded` (POST only).
    public var form: [MAISFormField]

    public init(method: String, url: URL, headers: [String: String] = [:], form: [MAISFormField] = []) {
        self.method = method
        self.url = url
        self.headers = headers
        self.form = form
    }

    public var description: String { "MAISRequest(\(method) \(url.host ?? "-")\(Self.path(url)), \(form.count) fields)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["summary": description]) }

    /// The path without a ";jsessionid=…" part.
    static func path(_ url: URL) -> String {
        let path = URLComponents(url: url, resolvingAgainstBaseURL: false)?.percentEncodedPath ?? ""
        return path.split(separator: ";", maxSplits: 1).first.map(String.init) ?? ""
    }

    /// The body of a POST (UTF-8, "+" for spaces), `nil` for GET.
    public var body: Data? {
        guard method == "POST" else { return nil }
        func encoded(_ text: String) -> String {
            var result = ""
            for byte in text.utf8 {
                switch byte {
                case UInt8(ascii: "a")...UInt8(ascii: "z"), UInt8(ascii: "A")...UInt8(ascii: "Z"), UInt8(ascii: "0")...UInt8(ascii: "9"),
                     UInt8(ascii: "-"), UInt8(ascii: "."), UInt8(ascii: "_"), UInt8(ascii: "*"):
                    result.append(Character(Unicode.Scalar(byte)))
                case UInt8(ascii: " "): result.append("+")
                default: result += String(format: "%%%02X", byte)
                }
            }
            return result
        }
        return Data(form.map { encoded($0.name) + "=" + encoded($0.value) }.joined(separator: "&").utf8)
    }

    static func get(_ url: URL, referer: URL? = nil) -> MAISRequest {
        MAISRequest(method: "GET", url: url, headers: headers(referer: referer))
    }

    static func post(_ url: URL, form: [MAISFormField], referer: URL?) -> MAISRequest {
        var headers = headers(referer: referer)
        headers["Content-Type"] = "application/x-www-form-urlencoded; charset=UTF-8"
        return MAISRequest(method: "POST", url: url, headers: headers, form: form)
    }

    private static func headers(referer: URL?) -> [String: String] {
        var headers = ["Accept": "text/html,text/calendar,*/*;q=0.8", "Accept-Language": "sk,en;q=0.8"]
        if let referer { headers["Referer"] = referer.absoluteString }
        return headers
    }
}

/// What the transport got back: the final address (after redirects it followed), the status, a `Location` it did not follow.
/// Its description and mirror show status, host, path and size only: pages hold names, student numbers and session IDs.
public struct MAISResponse: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var status: Int
    public var url: URL
    public var location: String?
    public var body: Data

    public init(status: Int, url: URL, location: String? = nil, body: Data) {
        self.status = status
        self.url = url
        self.location = location
        self.body = body
    }

    public var description: String { "MAISResponse(\(status) \(url.host ?? "-")\(MAISRequest.path(url)), \(body.count) bytes)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["summary": description]) }
}

/// Why a MAIS step stopped.
public enum MAISError: String, Error, Hashable, Sendable, CaseIterable {
    /// The university does not publish its timetable (the page is missing or leads home).
    case noTimetable
    /// The server answered with nothing.
    case emptyAnswer
    /// The page is not the one MAIS used to send; an update may have changed it.
    case pageChanged
    /// A picker has nothing to choose from.
    case nothingOffered
    /// A saved choice (faculty, term, programme, year or group) is no longer offered.
    case choiceGone
    /// The export has groups: choose one first (per level).
    case groupNeeded
    /// The export has no lessons.
    case emptyTimetable
    /// The export is a web page or something else, not a calendar.
    case notACalendar
    /// The calendar is cut off or wrongly nested.
    case damaged
    /// Over a size limit.
    case tooLarge
    /// The server answered with an error; try later.
    case unavailable
    /// An address outside the allowed ones; nothing was requested.
    case notAllowed
    /// The sign-in has ended; sign in again.
    case sessionExpired
    /// MAIS shows a maintenance page (or 503); try later.
    case maintenance
    /// The page does not show that it is the connected student's, or shows somebody else's: nothing is read from it.
    case notYourData
    /// This page cannot be read yet.
    case notSupportedYet

    public var l10nKey: String { "mais.error." + rawValue }
}

public enum MAISL10n {
    /// Every catalog key MAIS code can emit.
    public static var allKeys: [String] {
        MAISError.allCases.map(\.l10nKey) + MAISStep.allCases.map(\.l10nKey) + [MAISStudentReader.leftOutKey, MAISStudentReader.withoutLetterKey,
                                                                          MAISStudentReader.waitingKey]
            + ICSSchoolCalendar.allL10nKeys
    }
}
