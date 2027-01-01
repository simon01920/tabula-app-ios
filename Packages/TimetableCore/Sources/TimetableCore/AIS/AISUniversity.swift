import Foundation

// "AIS" is two unrelated products (docs/specs/SCHOOL_SYNC_AIS.md): AiS2 (made by UPJŠ Košice) and UIS (made by IS4U, Brno). The user
// picks a university, never a product. Neither has a public API: everything about them lives in this folder, so it can be repaired or
// removed alone. Facts come from open-source clients (named at each field) and from the public start pages; no signed-in answer has
// been seen by us, so decoders refuse what could change the data (AISDecoding.swift header) and never write a guess.

/// The product a university runs.
public enum AISProduct: String, Codable, Hashable, Sendable, CaseIterable {
    /// AiS2: JSON under `/ais/rest/`, session cookie `JSESSIONID` plus the `AISAuth` header.
    case ais2
    /// UIS: pages under `/auth/`, session cookie `UISAuth`; the timetable page answers JSON with `format=json`.
    case uis

    /// `SchoolSnapshot.source`, part of every derived ID.
    public var source: String { rawValue }

    /// The cookie that carries the session. Its presence alone does not prove a sign-in (AiS2 sets `JSESSIONID` before it):
    /// signed in = one read request with it is not answered as a dead session (`AiS2.studiesRequest`, `UIS.homeRequest`).
    public var sessionCookie: String {
        switch self {
        case .ais2: "JSESSIONID"
        case .uis: "UISAuth"
        }
    }

    /// Where the web view starts (the university's own page; Tabula never sees the password).
    var signInPath: String {
        switch self {
        case .ais2: "/ais/start.do"
        case .uis: "/system/login.pl?lang=sk"
        }
    }
}

/// A university with a known AiS2 or UIS address.
public struct AISUniversity: Hashable, Sendable, Identifiable {
    /// Stable key ("uniba"), never shown.
    public let id: String
    /// Official name, as the university writes it.
    public let name: String
    public let product: AISProduct
    /// The only host requests go to.
    public let host: String
    /// Other hosts the sign-in web view may show (single sign-on), never sent a request by Tabula.
    public let signInHosts: [String]
    /// `false`: the address is known but did not answer on 2026-12-31; listed, marked as not checked.
    public let isConfirmed: Bool
    /// UIS page language (`lang=`).
    let language: String

    init(_ id: String, _ name: String, _ product: AISProduct, _ host: String, signInHosts: [String] = [], isConfirmed: Bool = true) {
        self.id = id
        self.name = name
        self.product = product
        self.host = host
        self.signInHosts = signInHosts
        self.isConfirmed = isConfirmed
        self.language = "sk"
    }

    /// A university outside `all`: only the app's debug routes and tests use it, with invented names and `.example` hosts.
    public init(id: String, name: String, product: AISProduct, host: String, signInHosts: [String] = [], isConfirmed: Bool = true) {
        self.init(id, name, product, host, signInHosts: signInHosts, isConfirmed: isConfirmed)
    }

    /// The page the sign-in web view opens.
    public var signInURL: URL { URL(string: "https://" + host + product.signInPath)! }

    /// `SchoolSnapshot.scope` for one person: the host plus 8 bytes (hex) of SHA-256 of "tabula.ais.person.v1|<host>|<person>", the
    /// person being the AiS2 study ID or the UIS student number. Never the number itself (the scope is in the connection file and
    /// in every derived ID), and not the AiS2 enrolment sheet, which is new every year and would make every ID new. Android copies
    /// this exactly, so both apps derive the same IDs.
    public func scope(person: String) -> String {
        let digest = TabulaSHA256.digest(Data(("tabula.ais.person.v1|" + host + "|" + person).utf8))
        return host + "|person:" + digest.prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    /// Every known university (SCHOOL_SYNC_AIS.md §1, checked 2026-12-31 by opening each start page once).
    public static let all: [AISUniversity] = [
        // AiS2. Comenius signs in through SAML at its own identity provider; the others use the AiS2 form.
        AISUniversity("uniba", "Univerzita Komenského v Bratislave", .ais2, "ais2.uniba.sk", signInHosts: ["idp.uniba.sk"]),
        AISUniversity("upjs", "Univerzita Pavla Jozefa Šafárika v Košiciach", .ais2, "ais2.upjs.sk"),
        AISUniversity("umb", "Univerzita Mateja Bela v Banskej Bystrici", .ais2, "ais2.umb.sk"),
        AISUniversity("euba", "Ekonomická univerzita v Bratislave", .ais2, "ais2.euba.sk"),
        AISUniversity("ucm", "Univerzita sv. Cyrila a Metoda v Trnave", .ais2, "ais2.ucm.sk"),
        AISUniversity("ukf", "Univerzita Konštantína Filozofa v Nitre", .ais2, "ais2.ukf.sk"),
        AISUniversity("uvlf", "Univerzita veterinárskeho lekárstva a farmácie v Košiciach", .ais2, "ais2.uvlf.sk"),
        AISUniversity("aku", "Akadémia umení v Banskej Bystrici", .ais2, "ais2.aku.sk"),
        AISUniversity("ujs", "Univerzita J. Selyeho", .ais2, "ais2.ujs.sk"),
        AISUniversity("vsvu", "Vysoká škola výtvarných umení v Bratislave", .ais2, "ais2.vsvu.sk"),
        AISUniversity("tnuni", "Trenčianska univerzita Alexandra Dubčeka v Trenčíne", .ais2, "ais2.tnuni.sk", isConfirmed: false),
        AISUniversity("ku", "Katolícka univerzita v Ružomberku", .ais2, "ais2.ku.sk", isConfirmed: false),
        AISUniversity("vsmu", "Vysoká škola múzických umení v Bratislave", .ais2, "ais2.vsmu.sk", isConfirmed: false),
        // UIS (IS4U). The same code serves the Czech UIS universities later.
        AISUniversity("stuba", "Slovenská technická univerzita v Bratislave", .uis, "is.stuba.sk"),
        AISUniversity("uniag", "Slovenská poľnohospodárska univerzita v Nitre", .uis, "is.uniag.sk"),
        AISUniversity("tuzvo", "Technická univerzita vo Zvolene", .uis, "is.tuzvo.sk"),
        AISUniversity("paneurouni", "Paneurópska vysoká škola", .uis, "is.paneurouni.com"),
    ]

    /// The university with this `id`.
    public static func named(_ id: String) -> AISUniversity? { all.first { $0.id == id } }
}

/// Why talking to an AIS did not work. `l10nKey` is the catalog key of the message.
public enum AISError: Error, Hashable, Sendable {
    /// The address, an ID in it or a cookie value is not on the fixed read-only list; nothing was sent.
    case notAllowed
    /// The session is over: "Sign in again". Never answered by an automatic sign-in (accounts lock after 5 wrong passwords).
    case sessionExpired
    /// The system is down or asks to slow down (5xx, 429).
    case unavailable
    /// The answer is not in a form Tabula knows. `fields` are names of fields (never their values) that were unknown, missing or
    /// had an unknown value, e.g. `data[].pravidelnost`, for the user's report.
    case unexpectedAnswer(fields: [String])
    /// Lessons run in odd or even weeks: the user must say which week is odd (`AISWeekAnchor`), again when the term changed.
    case weekParityNeeded
    /// The session belongs to another student (or another study) than the connection: nothing is read into it.
    case wrongPerson

    public var l10nKey: String {
        switch self {
        case .wrongPerson: "ais.error.wrongPerson"
        case .notAllowed: "ais.error.notAllowed"
        case .sessionExpired: "ais.error.sessionExpired"
        case .unavailable: "ais.error.unavailable"
        case .unexpectedAnswer: "ais.error.unexpectedAnswer"
        case .weekParityNeeded: "ais.error.weekParityNeeded"
        }
    }
}
