import Foundation

// AiS2 (UPJŠ Košice): the Angular student app's JSON under /ais/rest/ (SCHOOL_SYNC_AIS.md §2–3). Facts, by client:
// - C1 CyberScoper/ais-euba (MIT, 2026-09, server/aisClient.js): token hand-over, the read paths, `?lng=SK`, field names of studies,
//   timetable, grades and exams. Its author mapped the field names without a live answer, so every one is unconfirmed.
// - C2 dsenchyshyn/ais2-exam-watcher (no licence, read for facts, Comenius, 2026-12): `skusky/{zl}/v2` is an array of terms with
//   `id`, `predmetSkratka`, `datumEn`, `datumSk`, `cas`, `datumPrihlasenia` (set = registered), `terminNaplneny`, `mozeSaPrihlasit`.
// - C3 fmfi-svt/votr (Apache-2.0, 2026-11, aisikl/app.py): the fixed header is read from the public main.js; 401 = logged out; a new
//   AISAuth may arrive with any answer. The main.js scan below follows votr's `_access_token_re`.

/// The fixed header the student app sends to get a token, as found in main.js.
public struct AiS2TokenHeader: Hashable, Sendable {
    public let name: String
    public let value: String
}

/// A signed-in AiS2 session: the `JSESSIONID` cookie value and the current `AISAuth` token. Keep it in the Keychain only.
public struct AiS2Session: Hashable, Sendable {
    public var cookie: String
    public var aisAuth: String

    public init(cookie: String, aisAuth: String) {
        self.cookie = cookie
        self.aisAuth = aisAuth
    }

    /// The session with the `AISAuth` this answer carries, if any (C1, C3: replaced whenever an answer has a new one).
    public func updated(by answer: AISAnswer) -> AiS2Session {
        guard let token = answer.header("AISAuth"), AISRequest.isSafeHeaderValue(token) else { return self }
        return AiS2Session(cookie: cookie, aisAuth: token)
    }
}

extension AiS2Session: CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public var description: String { "AiS2Session(…)" }
    public var debugDescription: String { description }
    public var customMirror: Mirror { Mirror(self, children: []) }
}

/// A study, only from `decodeStudies` (no public initialiser), so the person taken from it was read in this refresh.
public struct AiS2Study: Hashable, Sendable {
    public let id: String
    public let name: String?
    public let sheets: [AiS2Sheet]
}

/// An enrolment sheet (zápisný list): one per study and academic year; grades and exams are read per sheet.
public struct AiS2Sheet: Hashable, Sendable {
    public let id: String
    public let studyID: String
    /// Academic year as AiS2 writes it ("2026/2027"), compared as text like C1.
    public let year: String?
    public let name: String?

    /// 1 September of the first year to 31 August of the next ("2026/2027", also "2026/27"); `nil` when `year` is not in that form.
    public var academicYear: LocalDateRange? {
        guard let year, let first = Int(year.prefix(4)), year.count >= 4,
              let start = LocalDate(year: first, month: 9, day: 1), let end = LocalDate(year: first + 1, month: 8, day: 31) else { return nil }
        let rest = year.dropFirst(4)
        guard rest.isEmpty || rest == "/\(first + 1)" || rest == "/\(String(first + 1).suffix(2))" else { return nil }
        return LocalDateRange(start: start, end: end)
    }
}

public enum AiS2 {
    // MARK: Requests

    /// The public student app script that holds the token header.
    public static func mainScriptRequest(_ university: AISUniversity) throws(AISError) -> AISRequest {
        try AISRequest(.mainScript, .get, ais2(university), "/ais/apps/student/sk/main.js", headers: [:])
    }

    /// Finds the fixed header in main.js: `retrieveAccessToken(){…setRequestHeader("<name>","<value>")` with no brace in between
    /// (C3). The value changes on some AiS2 updates, so it is read every sign-in, never built in.
    public static func tokenHeader(inMainScript script: String) throws(AISError) -> AiS2TokenHeader {
        let text = Array(script.utf8)
        let marker = Array("retrieveAccessToken()".utf8), call = Array("setRequestHeader(\"".utf8)
        var from = 0
        while let found = search(marker, in: text, from: from) {
            from = found + marker.count
            var index = from
            while index < text.count, [0x20, 0x09, 0x0A, 0x0D].contains(text[index]) { index += 1 }
            guard index < text.count, text[index] == UInt8(ascii: "{") else { continue }
            let bodyEnd = text[(index + 1)...].firstIndex { $0 == UInt8(ascii: "{") || $0 == UInt8(ascii: "}") } ?? text.count
            guard let callStart = search(call, in: Array(text[(index + 1)..<bodyEnd]), from: 0) else { continue }
            var cursor = index + 1 + callStart + call.count
            func literal() -> String? {
                let start = cursor
                while cursor < bodyEnd, text[cursor] != UInt8(ascii: "\""), text[cursor] != UInt8(ascii: "\\") { cursor += 1 }
                guard cursor < bodyEnd, text[cursor] == UInt8(ascii: "\""), cursor > start else { return nil }
                defer { cursor += 1 }
                return String(decoding: text[start..<cursor], as: UTF8.self)
            }
            guard let name = literal(), cursor < bodyEnd, text[cursor] == UInt8(ascii: ",") else { continue }
            cursor += 1
            while cursor < bodyEnd, [0x20, 0x09, 0x0A, 0x0D].contains(text[cursor]) { cursor += 1 }
            guard cursor < bodyEnd, text[cursor] == UInt8(ascii: "\"") else { continue }
            cursor += 1
            guard let value = literal(), cursor < bodyEnd, text[cursor] == UInt8(ascii: ")") else { continue }
            let reserved: Set<String> = ["cookie", "host", "authorization", "aisauth", "content-length", "content-type", "transfer-encoding"]
            guard (1...64).contains(name.utf8.count), name.utf8.allSatisfy(isTokenCharacter), !reserved.contains(name.lowercased()),
                  AISRequest.isSafeHeaderValue(value) else { throw .unexpectedAnswer(fields: ["main.js"]) }
            return AiS2TokenHeader(name: name, value: value)
        }
        throw .unexpectedAnswer(fields: ["main.js"])
    }

    /// `POST /ais/rest/apps/get-access-token` with the fixed header and the session cookie (C1, C2 send POST; C3 sends GET).
    public static func accessTokenRequest(_ university: AISUniversity, header: AiS2TokenHeader, cookie: String) throws(AISError) -> AISRequest {
        guard header.name.utf8.allSatisfy(isTokenCharacter), AISRequest.isSafeHeaderValue(header.value) else { throw .notAllowed }
        var headers = try AISRequest.cookieHeader(AISProduct.ais2.sessionCookie, cookie)
        headers[header.name] = header.value
        return try AISRequest(.accessToken, .post, ais2(university), "/ais/rest/apps/get-access-token", headers: headers)
    }

    /// The session from the token answer: 200 with an `AISAuth` header; 401 = not signed in (C3).
    public static func session(fromTokenAnswer answer: AISAnswer, cookie: String) throws(AISError) -> AiS2Session {
        try answer.checkStatus()
        guard let token = answer.header("AISAuth"), AISRequest.isSafeHeaderValue(token) else { throw .unexpectedAnswer(fields: ["AISAuth"]) }
        return AiS2Session(cookie: cookie, aisAuth: token)
    }

    /// Studies and enrolment sheets. Also the sign-in proof: a session whose studies read is not a dead session is signed in.
    public static func studiesRequest(_ university: AISUniversity, session: AiS2Session) throws(AISError) -> AISRequest {
        try read(.studies, university, "portal/student-predmety/studia", session)
    }

    public static func timetableRequest(_ university: AISUniversity, session: AiS2Session) throws(AISError) -> AISRequest {
        try read(.timetable, university, "apps/rozvrh/data", session)
    }

    public static func gradesRequest(_ university: AISUniversity, sheet: String, session: AiS2Session) throws(AISError) -> AISRequest {
        try read(.grades, university, "portal/student-predmety/znamky/" + sheet, session)
    }

    public static func examsRequest(_ university: AISUniversity, sheet: String, session: AiS2Session) throws(AISError) -> AISRequest {
        try read(.exams, university, "portal/student-predmety/skusky/" + sheet + "/v2", session)
    }

    public static func termDatesRequest(_ university: AISUniversity, sheet: String, session: AiS2Session) throws(AISError) -> AISRequest {
        try read(.termDates, university, "portal/student-predmety/upozornenia/" + sheet, session)
    }

    private static func read(_ kind: AISRequest.Kind, _ university: AISUniversity, _ path: String, _ session: AiS2Session)
        throws(AISError) -> AISRequest {
        guard AISRequest.isSafeHeaderValue(session.aisAuth) else { throw .notAllowed }
        var headers = try AISRequest.cookieHeader(AISProduct.ais2.sessionCookie, session.cookie)
        headers["AISAuth"] = session.aisAuth
        headers["Accept"] = "application/json"
        return try AISRequest(kind, .get, ais2(university), AISAllowList.ais2Rest + path + "?lng=SK", headers: headers)
    }

    private static func ais2(_ university: AISUniversity) throws(AISError) -> AISUniversity {
        guard university.product == .ais2 else { throw .notAllowed }
        return university
    }

    // MARK: Studies

    /// C1 `normalizeStudies`: `{data:[…]}` or a list; a study has `id`, `name`/`program`, `zapisneListy[]` with `id`, `akRok`, `name`.
    public static func decodeStudies(_ answer: AISAnswer) throws(AISError) -> AISRead<[AiS2Study]> {
        var report = AISReport()
        let studies = list(try answer.json(.ais2), wrapper: "data", report: &report).compactMap { value -> AiS2Study? in
            guard let study = AISObject(value, path: "data[]", known: ["id", "name", "program", "zapisneListy"], report: &report) else { return nil }
            guard let id = study.text("id", report: &report), AISAllowList.isSheetID(id) else { report.add("data[].id"); return nil }
            let sheets = (study.list("zapisneListy", report: &report) ?? []).compactMap { value -> AiS2Sheet? in
                guard let sheet = AISObject(value, path: "data[].zapisneListy[]", known: ["id", "akRok", "name"], report: &report) else { return nil }
                // The sheet ID becomes a path part: anything but letters, digits, "_" and "-" is refused (ais-euba's "znamky/../../" bug).
                guard let sheetID = sheet.text("id", report: &report), AISAllowList.isSheetID(sheetID) else {
                    report.add("data[].zapisneListy[].id"); return nil
                }
                return AiS2Sheet(id: sheetID, studyID: id, year: sheet.text("akRok", report: &report), name: sheet.text("name", report: &report))
            }
            return AiS2Study(id: id, name: study.text("name", "program", report: &report), sheets: sheets)
        }
        try report.finish()
        return AISRead(subjects: [], part: studies, unknownFields: report.unknownFields)
    }

    /// The person of a sheet from this refresh's studies read, refused when it is not the connection's `stored` study (`nil` when
    /// connecting): another account signed in, or a new study (Bc. → Mgr.), which the app connects as a new timetable.
    public static func person(of sheet: AiS2Sheet, at university: AISUniversity, stored: String?) throws(AISError) -> AISPerson {
        guard university.product == .ais2 else { throw .notAllowed }
        return try AISPerson(university: university, id: sheet.studyID, stored: stored)
    }

    /// The sheets of the newest academic year (C1 takes the newest). More than one (two studies at once): the user picks.
    public static func latestSheets(in studies: [AiS2Study]) -> [AiS2Sheet] {
        let sheets = studies.flatMap(\.sheets)
        guard let newest = sheets.map({ $0.year ?? "" }).max() else { return [] }
        return sheets.filter { ($0.year ?? "") == newest }.sorted { ($0.studyID, $0.id) < ($1.studyID, $1.id) }
    }

    // MARK: Timetable

    static let lessonKeys: Set<String> = ["den", "dayOfWeek", "casOd", "od", "casDo", "do", "predmetNazov", "popis", "nazov", "predmetSkratka",
                                          "skratka", "typ", "typRozsahu", "miestnostNazov", "miestnosti", "budovaKod", "vyucujuci", "ucitel",
                                          "pravidelnost", "datumOd", "datumDo"]

    /// `apps/rozvrh/data` (C1 `normalizeSchedule`): `{data:[…]}` or a list of lessons with day, times, subject, type, room, building,
    /// teacher, regularity and dates. `weeks` is needed only when lessons run in odd or even weeks; `weekTerm` is the first date of
    /// those lessons (a new semester asks again).
    public static func decodeTimetable(_ answer: AISAnswer, weeks: AISWeekAnchor? = nil) throws(AISError) -> AISRead<SchoolTimetable> {
        var report = AISReport()
        var subjects: [String: SchoolSubject] = [:]
        var lessons: [SchoolLesson] = []
        for value in list(try answer.json(.ais2), wrapper: "data", report: &report) {
            guard let item = AISObject(value, path: "data[]", known: lessonKeys, report: &report) else { continue }
            let path = item.path
            guard let subject = AISText.subject(code: item.text("predmetSkratka", "skratka", report: &report),
                                                name: item.text("predmetNazov", "popis", "nazov", report: &report)) else {
                report.add(path + ".predmetNazov"); continue
            }
            let weekday = day(item, report: &report)
            guard let start = item.text("casOd", "od", report: &report).flatMap(AISDates.time) else { report.add(path + ".casOd"); continue }
            guard let end = item.text("casDo", "do", report: &report).flatMap(AISDates.time), start < end else { report.add(path + ".casDo"); continue }
            var parity: AISWeekParity?
            // C1: "TYZ" = every week. Other codes are unknown: refused until a real answer shows them; words are read.
            if let regularity = item.text("pravidelnost", report: &report), regularity.uppercased() != "TYZ" {
                guard let words = AISWeekParity(regularity) else { report.add(path + ".pravidelnost"); continue }
                parity = words
            }
            let from = item.text("datumOd", report: &report), to = item.text("datumDo", report: &report)
            var validity: LocalDateRange?
            switch (from.flatMap(AISDates.date), to.flatMap(AISDates.date)) {
            case (nil, nil) where from == nil && to == nil: break
            case let (start?, end?) where start <= end: validity = LocalDateRange(start: start, end: end)
            default: report.add(path + ".datumOd"); continue
            }
            guard let weekday else { report.add(path + ".den"); continue }
            // Block teaching: one date, which must be on the lesson's day.
            if let validity, validity.dayCount < 7, !validity.days.contains(where: { $0.weekday == weekday }) { report.add(path + ".den"); continue }
            subjects[subject.externalID] = subjects[subject.externalID] ?? subject
            lessons.append(SchoolLesson(externalID: "", subjectID: subject.externalID, weekday: weekday, cycleWeeks: parity?.cycleWeeks,
                                        start: start, end: end, validity: validity, room: room(item, report: &report),
                                        building: item.text("budovaKod", report: &report), teacher: teacher(item, report: &report),
                                        lessonType: type(item, report: &report)))
        }
        try report.finish()
        let term = lessons.filter { $0.cycleWeeks != nil }.compactMap(\.validity?.start).min().map { "\($0)" }
        return try AISLessons.timetable(subjects: subjects, lessons: lessons, weeks: weeks, term: term, report: report)
    }

    /// C1 `dayToIndex`: 1 = Monday … (a number, digits, or a Slovak day name).
    private static func day(_ item: AISObject, report: inout AISReport) -> Weekday? {
        guard let (key, value) = item.first(["den", "dayOfWeek"]) else { return nil }
        let names = ["pondelok": 1, "utorok": 2, "streda": 3, "stvrtok": 4, "piatok": 5, "sobota": 6, "nedela": 7]
        let number: Int? = switch value {
        case .integer(let number): Int(exactly: number)
        case .string(let text): Int(AISText.clean(text)) ?? names[ImportText.fold(text)]
        default: nil
        }
        guard let number, let weekday = Weekday(rawValue: number) else { report.add(item.path + "." + key); return nil }
        return weekday
    }

    private static func room(_ item: AISObject, report: inout AISReport) -> String? {
        if let room = item.text("miestnostNazov", report: &report) { return room }
        return AISText.join(strings(item, "miestnosti", report: &report))
    }

    private static func teacher(_ item: AISObject, report: inout AISReport) -> String? {
        AISText.join(strings(item, "vyucujuci", report: &report)) ?? item.text("ucitel", report: &report)
    }

    /// C1 shows lists of plain names; objects are not known yet.
    private static func strings(_ item: AISObject, _ key: String, report: inout AISReport) -> [String] {
        (item.list(key, report: &report) ?? []).compactMap { value in
            switch value {
            case .string(let text): return AISText.clean(text)
            case .null: return nil
            default: report.add(item.path + "." + key + "[]"); return nil
            }
        }
    }

    /// C1 `TYP_LABEL`: RSP lecture, RSC exercise (cvičenie), RSS seminar; else `typRozsahu` as a word or a letter of "2P+2C".
    private static func type(_ item: AISObject, report: inout AISReport) -> LessonType? {
        if let code = item.text("typ", report: &report) {
            guard let type = ["RSP": LessonType.lecture, "RSC": .tutorial, "RSS": .seminar][code.uppercased()] else {
                report.add(item.path + ".typ"); return nil
            }
            return type
        }
        guard let text = item.text("typRozsahu", report: &report) else { return nil }
        guard let type = ImportVocabulary.lessonType(text, bracketed: true, languages: ["sk"]) else { report.add(item.path + ".typRozsahu"); return nil }
        return type
    }

    // MARK: Grades

    static let gradeKeys: Set<String> = ["predmetSkratka", "skratka", "kod", "predmetNazov", "nazov", "name", "kredit", "kredity", "credits",
                                         "kodSemesterSK", "kodSemester", "semester", "hodnotenieKod", "znamka", "grade", "hodnoteniePopis",
                                         "hodnotenieDatum", "popisSposobUkoncenia", "ukoncenie", "rozsah"]

    /// `znamky/{sheet}` (C1 `normalizeSubjects`): `{znamky:[…]}` or a list of subjects with code, name, credits, semester and a letter
    /// (`null` until graded). A letter becomes one grade (AISLetterGrade); a subject without credits cannot weigh it and is counted.
    /// The part covers the academic year of `sheet`, 1 October to 30 September (September resits of the old sheet stay out of the new
    /// one), so a new, still empty year never deletes last year's grades. The year is in each grade's ID: a repeated subject keeps
    /// last year's grade (FX) next to this year's.
    public static func decodeGrades(_ answer: AISAnswer, sheet: AiS2Sheet) throws(AISError) -> AISRead<SchoolPart<SchoolGrade>> {
        guard let academic = sheet.academicYear, let deleteStart = LocalDate(year: academic.start.year, month: 10, day: 1),
              let deleteEnd = LocalDate(year: academic.end.year, month: 9, day: 30) else {
            throw .unexpectedAnswer(fields: ["data[].zapisneListy[].akRok"])
        }
        let year = LocalDateRange(start: deleteStart, end: deleteEnd)
        var report = AISReport()
        var subjects: [String: SchoolSubject] = [:]
        var grades: [SchoolGrade] = [], leftOut = 0
        for value in list(try answer.json(.ais2), wrapper: "znamky", report: &report) {
            guard let item = AISObject(value, path: "znamky[]", known: gradeKeys, report: &report) else { continue }
            guard let subject = AISText.subject(code: item.text("predmetSkratka", "skratka", "kod", report: &report),
                                                name: item.text("predmetNazov", "nazov", "name", report: &report)) else {
                report.add(item.path + ".predmetNazov"); continue
            }
            subjects[subject.externalID] = subjects[subject.externalID] ?? subject
            let semester = item.text("kodSemesterSK", "kodSemester", "semester", report: &report)
            let credits = item.number("kredit", "kredity", "credits", report: &report)
            let text = item.first(["hodnotenieKod", "znamka", "grade"]).flatMap { item.text($0.key, report: &report) }
            let letter = text.flatMap(AISLetterGrade.init(text:))
            let completed = letter == nil && text.map { ["z", "zapocitane", "absolvoval"].contains(ImportText.fold($0)) } == true
            // Credits of every subject, also without a grade (STUDENT_TOOLS §7): earned by A…E or a completion, not by FX or
            // nothing yet; a subject repeated in the same sheet is earned once a row earned it.
            if let hundredths = credits.flatMap({ (0...60).contains($0) ? Int(($0 * 100).rounded()) : nil }) {
                let earned = completed || (letter.map { $0 != .fx } ?? false)
                if subjects[subject.externalID]?.credits.map({ earned && !$0.earned }) ?? true {
                    subjects[subject.externalID]?.credits = SubjectCredits(hundredths: hundredths, earned: earned)
                }
            }
            guard let key = item.first(["hodnotenieKod", "znamka", "grade"])?.key, !completed else { continue }
            guard let letter else { report.add(item.path + "." + key); continue }
            guard let credits, (0...60).contains(credits) else {
                report.add(item.path + ".kredit"); continue
            }
            guard let date = item.text("hodnotenieDatum", report: &report).flatMap(AISDates.date) else { report.add(item.path + ".hodnotenieDatum"); continue }
            let weight = Int((credits * 100).rounded())
            guard weight >= 1 else { leftOut += 1; continue }
            grades.append(SchoolGrade(externalID: subject.externalID + "|" + (semester ?? "") + "|\(academic.start.year)", subjectID: subject.externalID,
                                      title: letter.rawValue, valueHundredths: letter.valueHundredths, weightHundredths: weight, date: date))
        }
        try report.finish()
        grades.sort { $0.externalID < $1.externalID }
        return AISRead(subjects: subjects.values.sorted(by: AISText.subjectOrder), part: SchoolPart(items: grades, range: year),
                       leftOut: leftOut, unknownFields: report.unknownFields, uncertainFields: report.uncertainFields)
    }

    // MARK: Exams

    static let examKeys: Set<String> = ["id", "terminId", "idPredmetZl", "predmetSkratka", "skratka", "predmetNazov", "nazovPredmetu", "predmet",
                                        "datumEn", "datumSk", "datum", "terminDatum", "datumKonania", "cas", "casOd", "miestnost", "miestnostNazov",
                                        "hodnotiaci", "ucitel", "vyucujuci", "terminPopis", "typ", "prihlaseny", "jePrihlaseny", "datumPrihlasenia",
                                        "datumPrihlasDoSk", "terminNaplneny", "mozeSaPrihlasit", "kapacita", "maxPocet", "pocetPrihlasenych", "obsadene"]

    /// `skusky/{sheet}/v2`: a list of exam terms (C2; C1 names other spellings). Only terms the student is registered for become
    /// exams: `datumPrihlasenia` set (C2) or `prihlaseny`/`jePrihlaseny` true (C1). Open terms are offers, not the student's exams.
    /// The part covers tomorrow on: past exams, those of earlier sheets and one AiS2 drops on its own day are never deleted by a list
    /// that no longer shows them.
    public static func decodeExams(_ answer: AISAnswer, today: LocalDate) throws(AISError) -> AISRead<SchoolPart<SchoolExam>> {
        var report = AISReport()
        var subjects: [String: SchoolSubject] = [:]
        var exams: [SchoolExam] = []
        for value in list(try answer.json(.ais2), wrapper: nil, report: &report) {
            guard let item = AISObject(value, path: "[]", known: examKeys, report: &report) else { continue }
            let registered: Bool
            if item.has("datumPrihlasenia") {
                registered = item.text("datumPrihlasenia", report: &report) != nil
            } else if let flag = item.flag("prihlaseny", "jePrihlaseny", report: &report) {
                registered = flag
            } else {
                report.add(item.path + ".datumPrihlasenia"); continue
            }
            guard let id = item.text("id", "terminId", report: &report) else { report.add(item.path + ".id"); continue }
            guard let date = item.text("datumEn", "datumSk", "datum", "terminDatum", "datumKonania", report: &report).flatMap(AISDates.date)
            else { report.add(item.path + ".datumEn"); continue }
            guard let subject = AISText.subject(code: item.text("predmetSkratka", "skratka", report: &report),
                                                name: item.text("predmetNazov", "nazovPredmetu", "predmet", report: &report)) else {
                report.add(item.path + ".predmetSkratka"); continue
            }
            let time = item.text("cas", "casOd", report: &report).flatMap(AISDates.time)
            let room = item.text("miestnost", "miestnostNazov", report: &report)
            guard registered else { continue }
            subjects[subject.externalID] = subjects[subject.externalID] ?? subject
            let notes = [time?.isoString, room].compactMap { $0 }.joined(separator: " · ")
            exams.append(SchoolExam(externalID: id, subjectID: subject.externalID, title: subject.name, kind: .final, date: date,
                                    notes: notes.isEmpty ? nil : notes))
        }
        try report.finish()
        exams.sort { $0.externalID < $1.externalID }
        let tomorrow = today.adding(days: 1)
        let ahead = LocalDateRange(start: tomorrow, end: LocalDate(year: today.year + 20, month: 12, day: 31) ?? tomorrow)
        return AISRead(subjects: subjects.values.sorted(by: AISText.subjectOrder), part: SchoolPart(items: exams, range: ahead),
                       unknownFields: report.unknownFields, uncertainFields: report.uncertainFields)
    }

    // MARK: Helpers

    /// The items of a list answer, or of `{<wrapper>: […]}` (that key only).
    static func list(_ root: JSONValue, wrapper: String?, report: inout AISReport) -> [JSONValue] {
        if case .array(let items) = root { return items }
        if let wrapper, let object = AISObject(root, path: "(root)", known: [wrapper], report: &report),
           let items = object.list(wrapper, report: &report) { return items }
        report.add("(root)")
        return []
    }


    private static func search(_ needle: [UInt8], in haystack: [UInt8], from: Int) -> Int? {
        guard !needle.isEmpty, haystack.count >= needle.count, from <= haystack.count - needle.count else { return nil }
        var index = from
        while index <= haystack.count - needle.count {
            if haystack[index] == needle[0], haystack[index..<(index + needle.count)].elementsEqual(needle) { return index }
            index += 1
        }
        return nil
    }

    /// RFC 9110 token characters.
    private static func isTokenCharacter(_ byte: UInt8) -> Bool {
        (0x30...0x39).contains(byte) || (0x41...0x5A).contains(byte) || (0x61...0x7A).contains(byte) || "!#$%&'*+-.^_`|~".utf8.contains(byte)
    }
}
