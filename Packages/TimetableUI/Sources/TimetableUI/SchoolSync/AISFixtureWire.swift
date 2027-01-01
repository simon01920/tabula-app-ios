// DEBUG (screenshot routes, seed runs, tests): two made-up AIS universities with no network, one AiS2 and one UIS. Every answer
// is built here in the shapes the core reads (SCHOOL_SYNC_AIS §3, from the open-source clients). No real university, person or
// address (the repository is public): hosts end in `.example`, students and teachers are invented.
#if DEBUG
import Foundation
import TimetableCore

public struct AISFixtureWire: EduPageWire {
    public enum Mode: Sendable {
        case normal
        /// Every signed-in read answers as a dead session.
        case sessionEnded
        case offline
        /// The timetable has a key at its root nobody knows: refused.
        case unknownField
        /// A lesson carries a group field: imported, the preview warns.
        case uncertain
        /// One lesson runs in odd weeks.
        case oddWeeks
        /// Two studies in the newest year.
        case twoStudies
        /// The student's study ended; a new one (Mgr.) has another ID.
        case newStudy
        /// Every answer is 503 (the system is down).
        case unavailable
    }

    public static let ais2 = AISUniversity(id: "demo-ais2", name: "Univerzita Ukážková v Demove", product: .ais2,
                                           host: "ais2.demo-univerzita.example")
    public static let uis = AISUniversity(id: "demo-uis", name: "Technická univerzita Príkladová", product: .uis,
                                          host: "is.demo-technika.example")
    public static let universities = [ais2, uis]
    public static let study = "S4711", secondStudy = "S4712", newStudy = "S5800", student = "104711"
    public static let ais2Session = "fixture-ais2", uisSession = "fixture-uis", token = "fixture-token"

    /// The cookie the made-up sign-in page leaves (the web view's store hands it over like this).
    public static func cookie(_ university: AISUniversity) -> MAISSignInPolicy.Cookie {
        MAISSignInPolicy.Cookie(name: university.product.sessionCookie, value: university.product == .ais2 ? ais2Session : uisSession,
                                domain: university.host, path: "/", isSecure: true)
    }

    public var mode: Mode
    public var today: LocalDate
    public var delay: Duration

    public init(mode: Mode = .normal, today: LocalDate, delay: Duration = .milliseconds(120)) {
        self.mode = mode
        self.today = today
        self.delay = delay
    }

    public func send(_ request: EduPageWireRequest, maxBytes: Int) async throws -> EduPageAnswer {
        if delay > .zero { try await Task.sleep(for: delay) }
        if mode == .offline { throw URLError(.notConnectedToInternet) }
        if mode == .unavailable { return EduPageAnswer(status: 503) }
        let parts = URLComponents(url: request.url, resolvingAgainstBaseURL: false)
        let path = parts?.percentEncodedPath ?? "", query = parts?.percentEncodedQuery ?? ""
        let cookie = request.headers["Cookie"] ?? ""
        func json(_ text: String, headers: [String: String] = [:]) -> EduPageAnswer {
            EduPageAnswer(status: 200, headers: headers.merging(["Content-Type": "application/json"]) { first, _ in first }, body: Data(text.utf8))
        }
        switch request.url.host {
        case Self.ais2.host?:
            if path == "/ais/apps/student/sk/main.js" {
                return EduPageAnswer(status: 200, body: Data(#"x.retrieveAccessToken(){var r=new XMLHttpRequest;r.setRequestHeader("X-Demo-Key","demo-42")}"#.utf8))
            }
            guard cookie == "JSESSIONID=" + Self.ais2Session, mode != .sessionEnded else { return EduPageAnswer(status: 401) }
            if path == "/ais/rest/apps/get-access-token" {
                guard request.headers["X-Demo-Key"] == "demo-42" else { return EduPageAnswer(status: 401) }
                return EduPageAnswer(status: 200, headers: ["AISAuth": Self.token])
            }
            guard request.headers["AISAuth"] == Self.token else { return EduPageAnswer(status: 401) }
            switch path {
            case "/ais/rest/portal/student-predmety/studia": return json(studies)
            case "/ais/rest/apps/rozvrh/data": return json(ais2Timetable)
            case "/ais/rest/portal/student-predmety/znamky/ZL2026": return json(grades)
            case "/ais/rest/portal/student-predmety/skusky/ZL2026/v2": return json(exams)
            default: return EduPageAnswer(status: 404)
            }
        case Self.uis.host?:
            guard cookie == "UISAuth=" + Self.uisSession, mode != .sessionEnded else {
                return EduPageAnswer(status: 302, location: "https://" + Self.uis.host + "/system/login.pl")
            }
            if path == "/auth/" {
                return EduPageAnswer(status: 200, body: Data(("<html><body><a href=\"/auth/katalog/rozvrhy_view.pl?rozvrh_student=" + Self.student
                    + ";zobraz=1;lang=sk\">Môj rozvrh</a> <a href=\"/system/logout.pl\">Odhlásiť</a></body></html>").utf8))
            }
            guard path == "/auth/katalog/rozvrhy_view.pl", query.contains("rozvrh_student=" + Self.student + ";") else {
                return EduPageAnswer(status: 404)
            }
            return json(query.contains("typ_vypisu=konani") ? uisDated : uisTimetable)
        default:
            return EduPageAnswer(status: 404)
        }
    }

    private var studies: String {
        func study(_ id: String, _ name: String, sheet: String) -> String {
            #"{"id":"\#(id)","name":"\#(name)","zapisneListy":[{"id":"\#(sheet)","akRok":"2026/2027","name":"1. ročník"}]}"#
        }
        switch mode {
        case .twoStudies:
            return #"{"data":[\#(study(Self.study, "Aplikovaná informatika", sheet: "ZL2026")),\#(study(Self.secondStudy, "Učiteľstvo matematiky", sheet: "ZL2027"))]}"#
        case .newStudy: return #"{"data":[\#(study(Self.newStudy, "Aplikovaná informatika (Mgr.)", sheet: "ZL2026"))]}"#
        default: return #"{"data":[\#(study(Self.study, "Aplikovaná informatika", sheet: "ZL2026"))]}"#
        }
    }

    private var ais2Timetable: String {
        func lesson(_ day: Int, _ from: String, _ to: String, _ code: String, _ name: String, _ type: String, _ room: String,
                    _ teacher: String, extra: String = "") -> String {
            #"{"den":\#(day),"casOd":"\#(from)","casDo":"\#(to)","predmetSkratka":"\#(code)","predmetNazov":"\#(name)","typ":"\#(type)","miestnostNazov":"\#(room)","vyucujuci":["\#(teacher)"],"pravidelnost":"TYZ"\#(extra)}"#
        }
        var lessons = [
            lesson(1, "08:00", "09:40", "KI/PROG1", "Programovanie 1", "RSP", "A-101", "doc. Eva Ukážková"),
            lesson(1, "10:00", "11:40", "KI/PROG1", "Programovanie 1", "RSC", "L-204", "Mgr. Peter Vzorník"),
            lesson(2, "09:00", "10:40", "KM/MAT1", "Matematika 1", "RSP", "B-12", "prof. Ivan Príkladný"),
            lesson(3, "12:00", "13:30", "JA/ANG1", "Angličtina 1", "RSS", "C-3", "Mgr. Jana Demová",
                   extra: mode == .uncertain ? #","skupina":"B2""# : ""),
        ]
        if mode == .oddWeeks {
            lessons.append(lesson(4, "14:00", "15:40", "KF/FYZ1", "Fyzika 1", "RSC", "F-1", "Mgr. Jana Demová")
                .replacingOccurrences(of: #""pravidelnost":"TYZ""#, with: #""pravidelnost":"nepárny týždeň""#))
        }
        let root = mode == .unknownField ? #","novyZoznam":[1]"# : ""
        return #"{"data":[\#(lessons.joined(separator: ","))]\#(root)}"#
    }

    private var grades: String {
        #"{"znamky":[{"predmetSkratka":"KI/PROG1","predmetNazov":"Programovanie 1","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":"B","hodnotenieDatum":"\#(today.adding(days: -5))"},"#
            + #"{"predmetSkratka":"KM/MAT1","predmetNazov":"Matematika 1","kredit":6,"kodSemesterSK":"Z","hodnotenieKod":null}]}"#
    }

    private var exams: String {
        #"[{"id":"T901","predmetSkratka":"KM/MAT1","predmetNazov":"Matematika 1","datumEn":"\#(today.adding(days: 7))","cas":"09:00","miestnost":"B-12","datumPrihlasenia":"\#(today.adding(days: -10))"},"#
            + #"{"id":"T902","predmetSkratka":"KI/PROG1","predmetNazov":"Programovanie 1","datumEn":"\#(today.adding(days: 9))","cas":"10:00","miestnost":"A-101","datumPrihlasenia":null}]"#
    }

    private var uisTimetable: String {
        func lesson(_ day: Int, _ from: String, _ to: String, _ id: String, _ code: String, _ name: String, _ type: String, _ room: String,
                    _ teacher: String) -> String {
            #"{"courseId":"\#(id)","courseCode":"\#(code)","courseName":"\#(name)","dayOfWeek":"\#(day)","startTime":"\#(from)","endTime":"\#(to)","room":"\#(room)","teachers":[{"fullName":"\#(teacher)"}],"typeName":"\#(type)","periodicity":1}"#
        }
        let lessons = [
            lesson(1, "08:00", "09:50", "501", "B-ALG", "Algoritmy", "Prednáška", "AB-150", "doc. Eva Ukážková"),
            lesson(2, "11:00", "12:50", "502", "B-DBS", "Databázové systémy", "Cvičenie", "PC-7", "Ing. Tomáš Vzorník"),
            lesson(4, "13:00", "14:50", "503", "B-FYZ", "Fyzika", "Laboratórne cvičenie", "LAB-2", "Ing. Tomáš Vzorník"),
        ]
        return #"{"modificationDate":"\#(today)","periodicLessons":[\#(lessons.joined(separator: ","))]}"#
    }

    private var uisDated: String {
        #"{"blockLessons":[],"daysOff":[{"date":"\#(today.adding(days: 8))","name":"Dekanské voľno"}]}"#
    }
}
#endif
