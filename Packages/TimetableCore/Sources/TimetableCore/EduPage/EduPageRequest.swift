import Foundation

// EduPage has no public official API (docs/specs/SCHOOL_SYNC.md §3, §4): everything about it lives in this folder, so it can be
// repaired or removed alone. Request values only: the app's transport sends them, follows no redirect to another host and
// caps time and size. Facts come from public answers of real schools and from open-source clients; no code is copied from GPL ones.

/// Why talking to EduPage did not work. `l10nKey` is the catalog key of the message.
public enum EduPageError: String, Error, Hashable, Sendable, CaseIterable {
    /// The school field is not an EduPage school name or address.
    case invalidSchool
    /// No EduPage school answers at that name.
    case schoolNotFound
    /// The answer is not what EduPage sends (changed format, a login page, cut off).
    case unreadable
    /// The answer is larger than allowed.
    case tooLarge
    /// The class is not in this timetable any more.
    case classNotFound
    /// A group the user chose is not in this timetable any more: choose the groups again.
    case groupsChanged
    /// Sign-in: no account with this name at this school.
    case wrongName
    /// Sign-in: the password is wrong.
    case wrongPassword
    /// Sign-in: EduPage asks for a picture check that only its own page can show.
    case captcha
    /// Sign-in: the second factor was not confirmed in time.
    case secondFactorExpired
    /// The sign-in is no longer valid.
    case sessionExpired
    /// The answer belongs to another pupil than the one asked for.
    case wrongChild
    /// The school did not answer: offline, a timeout or a server error. Try again later.
    case unreachable

    public var l10nKey: String { "edupage.error." + rawValue }
}

/// An EduPage school: its subdomain of edupage.org.
public struct EduPageSchool: Codable, Hashable, Sendable {
    public let subdomain: String

    /// Names that are EduPage's own pages or services, not schools.
    static let reserved: Set<String> = ["www", "portal", "help", "login", "login1", "static", "cdn", "img", "m", "api", "mail", "support",
                                        "blog", "forum", "edupage", "cloud", "demo", "test"]

    /// `true` for one of EduPage's own names (also `cloud-…`, `login…`, `static…`), which a school page may link to without being
    /// a school: the lookup from a school's own website skips them.
    public static func isServiceName(_ name: String) -> Bool {
        let name = name.lowercased()
        return reserved.contains(name) || name.hasPrefix("cloud-") || name.hasPrefix("login") || name.hasPrefix("static")
    }

    /// Reads what the user typed: "school", "school.edupage.org" or any address on that host. Anything else is refused before
    /// a request is made.
    public init(input: String) throws(EduPageError) {
        var text = input.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if let scheme = text.range(of: "://") { text = String(text[scheme.upperBound...]) }
        if let end = text.firstIndex(where: { "/?#".contains($0) }) { text = String(text[..<end]) }
        if let at = text.lastIndex(of: "@") { text = String(text[text.index(after: at)...]) }
        if let colon = text.firstIndex(of: ":") { text = String(text[..<colon]) }
        if text.hasSuffix(".") { text.removeLast() }
        if text.hasSuffix(".edupage.org") { text.removeLast(".edupage.org".count) }
        guard (1...63).contains(text.utf8.count), text.utf8.allSatisfy({ (97...122).contains($0) || (48...57).contains($0) || $0 == 45 }),
              !Self.isServiceName(text) else { throw .invalidSchool }
        subdomain = text
    }

    /// The only host the app talks to for this school.
    public var host: String { subdomain + ".edupage.org" }

    public var baseURL: URL { URL(string: "https://" + host)! }

    /// `true` only for an https address on exactly this host, without user, password, port or fragment: the check before every
    /// request, and for the target of a redirect (S2, S3).
    public func owns(_ url: URL) -> Bool {
        guard let parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return false }
        return parts.scheme?.lowercased() == "https" && parts.host?.lowercased() == host && parts.user == nil && parts.password == nil
            && parts.port == nil && parts.fragment == nil
    }
}

/// One HTTP request, without any networking. `path` starts with "/" and may carry a query. Only the builders below make one,
/// so the transport can send nothing else (SECURITY_REQUIREMENTS S4). It prints without its body, which may hold a password.
public struct EduPageRequest: Hashable, Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public enum Method: String, Hashable, Sendable { case get = "GET", post = "POST" }

    public var method: Method
    public var path: String
    public var headers: [String: String]
    public var body: Data?

    public var description: String { "\(method.rawValue) \(path.split(separator: "?").first ?? "")" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: ["method": method, "path": description]) }

    /// The full address on the school's host.
    public func url(for school: EduPageSchool) -> URL { URL(string: "https://" + school.host + path)! }

    static let jsonHeaders = ["Content-Type": "application/json; charset=utf-8", "X-Requested-With": "XMLHttpRequest"]
    static let formHeaders = ["Content-Type": "application/x-www-form-urlencoded; charset=utf-8", "X-Requested-With": "XMLHttpRequest",
                              "Accept": "application/json, text/javascript, */*"]

    static func rpc(_ path: String, args: String) -> EduPageRequest {
        EduPageRequest(method: .post, path: path, headers: jsonHeaders, body: Data("{\"__args\":[null,\(args)],\"__gsh\":\"00000000\"}".utf8))
    }

    static func form(_ path: String, _ fields: [(String, String)]) -> EduPageRequest {
        EduPageRequest(method: .post, path: path, headers: formHeaders, body: Data(fields.map { escape($0.0) + "=" + escape($0.1) }
            .joined(separator: "&").utf8))
    }

    // MARK: Without sign-in (§3)

    /// The public timetable page; its answer sets the `PHPSESSID` cookie the next calls need.
    public static let timetablePage = EduPageRequest(method: .get, path: "/timetable/", headers: [:], body: nil)

    /// The list of published timetables of a school year (the year it starts in, e.g. 2026 for 2026/27).
    public static func timetableList(year: Int) -> EduPageRequest {
        rpc("/timetable/server/ttviewer.js?__func=getTTViewerData", args: String(year))
    }

    /// One timetable with all its tables.
    public static func timetable(number: String) -> EduPageRequest {
        rpc("/timetable/server/regulartt.js?__func=regularttGetData", args: json(number))
    }

    /// The dated lessons and events of a class between two dates (one week per call).
    public static func dated(year: Int, from: LocalDate, to: LocalDate, classID: String) -> EduPageRequest {
        rpc("/timetable/server/currenttt.js?__func=curentttGetData", args: "{\"year\":\(year),\"datefrom\":\(json(from.isoString)),"
            + "\"dateto\":\(json(to.isoString)),\"table\":\"classes\",\"id\":\(json(classID)),\"showColors\":true,"
            + "\"showIgroupsInClasses\":false,\"showOrig\":true}")
    }

    // MARK: Sign-in (§4)

    /// The login of the mobile app; the answer lists one session per school and pupil.
    public static func mobileLogin(school: EduPageSchool, name: String, password: EduPageSecret) -> EduPageRequest {
        var fields = [("m", name), ("h", password.value), ("edupage", school.subdomain), ("fromEdupage", school.subdomain)]
        fields += [("plgc", ""), ("ajheslo", "1"), ("hasujheslo", "1"), ("ajportal", "1"), ("ajportallogin", "1"), ("mobileLogin", "1"),
                   ("version", "2020.0.18"), ("device_name", ""), ("device_id", ""), ("device_key", ""), ("os", ""), ("murl", ""),
                   ("edid", "")]
        return form("/login/mauth", fields)
    }

    static func webRPC(_ action: String, _ params: String) -> EduPageRequest {
        form("/login/?cmd=MainLogin&akcia=" + action, [("rpcparams", params)])
    }

    /// Web login, step 1 (needed for the second factor).
    public static func webLoginToken(school: EduPageSchool, name: String) -> EduPageRequest {
        webRPC("getToken", "{\"username\":\(json(name)),\"edupage\":\(json(school.subdomain))}")
    }

    /// Web login, step 2, with the token of step 1.
    public static func webLogin(school: EduPageSchool, name: String, password: EduPageSecret, token: EduPageSecret) -> EduPageRequest {
        webRPC("login", "{\"username\":\(json(name)),\"password\":\(json(password.value)),\"userToken\":\(json(token.value)),"
            + "\"edupage\":\(json(school.subdomain)),\"ctxt\":\"\",\"tu\":null,\"gu\":null,\"au\":null}")
    }

    /// The second-factor page: which devices can confirm, and the masked e-mail.
    public static let twoFactorPage = EduPageRequest(method: .get, path: "/login/twofactor", headers: [:], body: nil)
    /// Asked every 3 s while the user confirms in the EduPage app.
    public static let twoFactorPoll = form("/login/twofactor?akcia=checkIfConfirmed", [("rpcparams", "{}")])
    /// Sends the code by e-mail instead.
    public static let twoFactorSendEmail = form("/login/twofactor?akcia=sendEmail", [])

    /// Finishes the login with the confirmed secret or the typed e-mail code.
    public static func twoFactorComplete(secret: EduPageSecret) -> EduPageRequest {
        webRPC("login", "{\"t2fasec\":\(json(secret.value)),\"2fNoSave\":\"y\",\"2fform\":\"1\",\"tu\":null,\"gu\":null,\"au\":null}")
    }

    /// A parent account picks the child before every read.
    public static func switchChild(studentID: String) -> EduPageRequest {
        EduPageRequest(method: .get, path: "/login/switchchild?studentid=" + escape(studentID), headers: [:], body: nil)
    }

    /// Grades of one half-year ("P1", "P2").
    public static func grades(halfYear: String) -> EduPageRequest {
        EduPageRequest(method: .get, path: "/znamky/?barNoSkin=1&nadobdobie=" + escape(halfYear), headers: [:], body: nil)
    }

    /// Homework, tests and projects between two dates.
    public static func homework(from: LocalDate, to: LocalDate) -> EduPageRequest {
        EduPageRequest(method: .get, path: "/exam/?datefrom=\(from.isoString)&dateto=\(to.isoString)", headers: [:], body: nil)
    }

    // MARK: Encoding

    /// A JSON string literal.
    static func json(_ text: String) -> String {
        var out = "\""
        for scalar in text.unicodeScalars {
            switch scalar {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\n": out += "\\n"
            case "\r": out += "\\r"
            case "\t": out += "\\t"
            default:
                if scalar.value < 0x20 || (0x2028...0x2029).contains(scalar.value) {
                    out += "\\u" + PaddedNumber.hex(UInt64(scalar.value), width: 4)
                } else {
                    out.unicodeScalars.append(scalar)
                }
            }
        }
        return out + "\""
    }

    /// Percent-encoding of a form or query value: everything but RFC 3986 unreserved characters.
    static func escape(_ text: String) -> String {
        var out = ""
        for byte in text.utf8 {
            if (65...90).contains(byte) || (97...122).contains(byte) || (48...57).contains(byte) || "-._~".utf8.contains(byte) {
                out.unicodeScalars.append(Unicode.Scalar(byte))
            } else {
                out += "%" + PaddedNumber.hex(UInt64(byte), width: 2)
            }
        }
        return out
    }
}
