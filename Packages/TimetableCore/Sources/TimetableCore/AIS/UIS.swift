import Foundation

// UIS (IS4U, Brno; STU students call it AIS): the personal timetable page answers JSON with `format=json` (SCHOOL_SYNC_AIS.md §3).
// Facts, by client:
// - U1 LukasAnda/ais-mobile (Apache-2.0, 2020, STU, data/Schedule.kt): `periodicLessons[]` with `courseId`, `courseCode`, `courseName`,
//   `dayOfWeek`, `startTime`, `endTime`, `room`, `roomStructured{name,id}`, `teachers[]{fullName,shortName,id}`, `typeName`, `isSeminar`,
//   `week`, `periodicity`, `note`, `campus`, `isDefaultCampus`, `facultyCode`; top-level `modificationDate`.
// - U2 bohous04/mendelu-is-extension (MIT, 2026-12, MENDELU, live): `typ_vypisu=konani` gives `blockLessons[]` with `id`, `date`
//   (YYYYMMDD), the same fields plus `isConsultation`, `studyId`, `periodId`; booleans are text; `daysOff[]` (always empty there); an
//   empty range answers an HTML page "nevyhovuje žádná rozvrhová akce" / "No class match"; a dead session answers 403 with the form.
// - U3 rusa95/calendar-from-ais-json (STU, 2025): `dayOfWeek` 1 = Monday … 7 = Sunday.
// - U4 EpicLordSandwich/AISplus (MIT): odd/even weeks are written in words in the note ("párny týždeň").
// - Kpyruy/Takt (read for facts only): a dead session redirects to /system/login.pl or /auth/system/login.pl.

public enum UIS {
    // MARK: Requests

    /// `/auth/`: the sign-in proof (signed in = `checkSignedIn` passes) and a page that may carry the student number link.
    public static func homeRequest(_ university: AISUniversity, cookie: String) throws(AISError) -> AISRequest {
        try AISRequest(.home, .get, uis(university), "/auth/?lang=" + university.language,
                       headers: AISRequest.cookieHeader(AISProduct.uis.sessionCookie, cookie))
    }

    /// The weekly timetable of `student` (U1, U2 address form).
    public static func timetableRequest(_ university: AISUniversity, student: String, cookie: String) throws(AISError) -> AISRequest {
        guard AISAllowList.isStudentNumber(student) else { throw .notAllowed }
        return try AISRequest(.timetable, .get, uis(university),
                              "/auth/katalog/rozvrhy_view.pl?rozvrh_student=\(student);zobraz=1;format=json;lang=\(university.language)",
                              headers: AISRequest.cookieHeader(AISProduct.uis.sessionCookie, cookie))
    }

    /// Dated lessons and days off from `range.start` to `range.end`, at most 366 days (U2).
    public static func datedTimetableRequest(_ university: AISUniversity, student: String, range: LocalDateRange, cookie: String)
        throws(AISError) -> AISRequest {
        guard AISAllowList.isStudentNumber(student), !range.isEmpty, range.dayCount <= 366 else { throw .notAllowed }
        let query = "rozvrh_student=\(student);zobraz=1;format=json;typ_vypisu=konani;konani_od=\(UISDate.format(range.start));"
            + "konani_do=\(UISDate.format(range.end));lang=\(university.language)"
        return try AISRequest(.datedTimetable, .get, uis(university), "/auth/katalog/rozvrhy_view.pl?" + query,
                              headers: AISRequest.cookieHeader(AISProduct.uis.sessionCookie, cookie))
    }

    /// Throws `sessionExpired` when the answer is a dead session (403, a redirect or the sign-in form), else returns.
    public static func checkSignedIn(_ answer: AISAnswer) throws(AISError) {
        _ = try answer.content(.uis)
    }

    /// The student number of the signed-in student from a UIS page's links to the personal timetable (`rozvrh_student=<digits>`).
    /// Several different numbers or none: `unexpectedAnswer`.
    public static func studentID(inPage page: String) throws(AISError) -> String {
        let text = Array(page.utf8), marker = Array("rozvrh_student=".utf8)
        var found = Set<String>()
        var index = 0
        while index + marker.count <= text.count {
            guard text[index..<(index + marker.count)].elementsEqual(marker) else { index += 1; continue }
            index += marker.count
            let start = index
            while index < text.count, (0x30...0x39).contains(text[index]) { index += 1 }
            let digits = String(decoding: text[start..<index], as: UTF8.self)
            if AISAllowList.isStudentNumber(digits) { found.insert(digits) }
        }
        guard found.count == 1, let student = found.first else { throw .unexpectedAnswer(fields: ["rozvrh_student"]) }
        return student
    }

    private static func uis(_ university: AISUniversity) throws(AISError) -> AISUniversity {
        guard university.product == .uis else { throw .notAllowed }
        return university
    }

    // MARK: Decoding

    static let rootKeys: Set<String> = ["modificationDate", "periodicLessons", "blockLessons", "daysOff"]
    static let lessonKeys: Set<String> = ["id", "date", "note", "week", "periodicity", "campus", "isDefaultCampus", "facultyCode", "courseId",
                                          "courseCode", "courseName", "typeName", "isSeminar", "isConsultation", "room", "roomStructured",
                                          "dayOfWeek", "startTime", "endTime", "teachers", "studyId", "periodId"]

    /// The weekly timetable: `periodicLessons` (required) every week or in odd/even weeks, `blockLessons` (block teaching) on their one
    /// date. `weeks` is needed only when lessons run in odd or even weeks; `weekTerm` is the lessons' `periodId` (a new term asks again).
    public static func decodeTimetable(_ answer: AISAnswer, weeks: AISWeekAnchor? = nil) throws(AISError) -> AISRead<SchoolTimetable> {
        var report = AISReport()
        guard let root = try body(answer) else {
            return try AISLessons.timetable(subjects: [:], lessons: [], weeks: weeks, term: nil, report: report)
        }
        var subjects: [String: SchoolSubject] = [:]
        var lessons: [SchoolLesson] = []
        var terms = Set<String>()
        if let object = AISObject(root, path: "(root)", known: rootKeys, report: &report) {
            let periodic = object.requiredList("periodicLessons", report: &report)
            _ = object.list("daysOff", report: &report)
            for (value, dated) in (periodic ?? []).map({ ($0, false) }) + (object.list("blockLessons", report: &report) ?? []).map({ ($0, true) }) {
                guard let lesson = lesson(value, path: dated ? "blockLessons[]" : "periodicLessons[]", dated: dated, report: &report) else { continue }
                subjects[lesson.subject.externalID] = subjects[lesson.subject.externalID] ?? lesson.subject
                lessons.append(lesson.lesson)
                if !dated, let term = lesson.term { terms.insert(term) }
            }
        }
        try report.finish()
        return try AISLessons.timetable(subjects: subjects, lessons: lessons, weeks: weeks, term: terms.count == 1 ? terms.first : nil,
                                        report: report)
    }

    /// The person of this refresh's UIS page (`studentID(inPage:)`), refused when it is not the connection's `stored` student
    /// number (`nil` when connecting).
    public static func person(inPage page: String, at university: AISUniversity, stored: String?) throws(AISError) -> AISPerson {
        guard university.product == .uis else { throw .notAllowed }
        return try AISPerson(university: university, id: studentID(inPage: page), stored: stored)
    }

    /// The dated answer for `range` against the weekly `base`: a dated lesson that is one of the base's own lessons on that date
    /// changes nothing (or its room, building or teacher); any other is an extra lesson; a day off cancels the day. A base lesson
    /// missing from the dated answer is not cancelled: whether UIS lists every lesson there is not known yet (U2 suggests it does).
    /// `blockLessons` must be there: a root without it is not "no changes", it could delete earlier ones.
    public static func decodeDated(_ answer: AISAnswer, range: LocalDateRange, base: SchoolTimetable) throws(AISError)
        -> AISRead<SchoolPart<SchoolChange>> {
        guard let root = try body(answer) else { return AISRead(subjects: [], part: SchoolPart(items: [], range: range)) }
        var report = AISReport()
        var subjects: [String: SchoolSubject] = [:]
        var changes: [SchoolChange] = []
        var used = Set<String>()
        var extra: [String: Int] = [:]
        // Weekly lessons by slot, so a hostile answer with many dated lessons costs one lookup each.
        var weekly: [String: [SchoolLesson]] = [:]
        for lesson in base.lessons { weekly[slotKey(lesson), default: []].append(lesson) }
        if let object = AISObject(root, path: "(root)", known: rootKeys, report: &report) {
            _ = object.list("periodicLessons", report: &report)
            let dated = (object.requiredList("blockLessons", report: &report) ?? [])
                .compactMap { lesson($0, path: "blockLessons[]", dated: true, report: &report) }
            for item in dated.sorted(by: { order($0.lesson) < order($1.lesson) }) {
                let lesson = item.lesson
                guard let date = lesson.validity?.start, range.contains(date) else { report.add("blockLessons[].date"); continue }
                let candidates = weekly[slotKey(lesson)] ?? []
                let match = candidates.first { weekly in
                    !used.contains(weekly.externalID + "|\(date)") && weekly.validity != LocalDateRange(day: date)
                        && AISLessons.occurs(weekly, on: date, cycle: base.weekCycle)
                }
                if let match {
                    used.insert(match.externalID + "|\(date)")
                    let room = lesson.room != match.room ? lesson.room ?? "" : nil
                    let building = lesson.building != match.building ? lesson.building ?? "" : nil
                    let teacher = lesson.teacher != match.teacher ? lesson.teacher ?? "" : nil
                    guard room != nil || building != nil || teacher != nil else { continue }
                    changes.append(SchoolChange(externalID: "modify|\(date)|\(match.externalID)", date: date, kind: .modify,
                                                lessonID: match.externalID, room: room, building: building, teacher: teacher))
                } else if !candidates.contains(where: { $0.validity == LocalDateRange(day: date) }) {
                    // Block teaching already in the base on its own date is not added again.
                    let key = "add|\(date)|\(slotKey(lesson))"
                    extra[key, default: 0] += 1
                    subjects[item.subject.externalID] = subjects[item.subject.externalID] ?? item.subject
                    changes.append(SchoolChange(externalID: key + "#\(extra[key]!)", date: date, kind: .add, subjectID: lesson.subjectID,
                                                start: lesson.start, end: lesson.end, room: lesson.room, building: lesson.building,
                                                teacher: lesson.teacher))
                }
            }
            for (date, note) in daysOff(object, range: range, report: &report) {
                changes.append(SchoolChange(externalID: "dayOff|\(date)", date: date, kind: .cancelDay, note: note))
            }
        }
        try report.finish()
        var seen = Set<String>()
        changes = changes.filter { seen.insert($0.externalID).inserted }.sorted { ($0.date, $0.externalID) < ($1.date, $1.externalID) }
        return AISRead(subjects: subjects.values.sorted(by: AISText.subjectOrder), part: SchoolPart(items: changes, range: range),
                       unknownFields: report.unknownFields, uncertainFields: report.uncertainFields)
    }

    // MARK: Helpers

    /// The JSON root, or `nil` for UIS's "no lessons" page (U2; the Slovak wording is not seen yet).
    private static func body(_ answer: AISAnswer) throws(AISError) -> JSONValue? {
        switch try answer.content(.uis) {
        case .json(let value): return value
        case .page(let text):
            let empty = ["nevyhovuje žádná rozvrhová akce", "nevyhovuje žiadna rozvrhová akcia", "No class match"]
            guard empty.contains(where: { text.localizedCaseInsensitiveContains($0) }) else { throw .unexpectedAnswer(fields: ["(page)"]) }
            return nil
        }
    }

    private static func lesson(_ value: JSONValue, path: String, dated: Bool, report: inout AISReport)
        -> (lesson: SchoolLesson, subject: SchoolSubject, term: String?)? {
        guard let item = AISObject(value, path: path, known: lessonKeys, report: &report) else { return nil }
        let code = item.text("courseCode", report: &report)
        let name = item.text("courseName", report: &report) ?? code
        guard let id = item.text("courseId", report: &report) ?? code ?? name, let name else { report.add(path + ".courseId"); return nil }
        let subject = SchoolSubject(externalID: id, name: name, shortName: code != name ? code : nil)
        guard let start = item.text("startTime", report: &report).flatMap(AISDates.time) else { report.add(path + ".startTime"); return nil }
        guard let end = item.text("endTime", report: &report).flatMap(AISDates.time), start < end else { report.add(path + ".endTime"); return nil }
        var weekday: Weekday?
        if let day = item.text("dayOfWeek", report: &report) {
            guard let number = Int(day), let value = Weekday(rawValue: number) else { report.add(path + ".dayOfWeek"); return nil }
            weekday = value
        }
        var validity: LocalDateRange?
        if dated {
            guard let date = item.text("date", report: &report).flatMap(AISDates.date) else { report.add(path + ".date"); return nil }
            if let weekday, weekday != date.weekday { report.add(path + ".dayOfWeek"); return nil }
            weekday = date.weekday
            validity = LocalDateRange(day: date)
        }
        guard let weekday else { report.add(path + ".dayOfWeek"); return nil }
        var parity: AISWeekParity?
        if let week = item.text("week", report: &report) {
            guard let words = AISWeekParity(week) else { report.add(path + ".week"); return nil }
            parity = words
        } else if let note = item.text("note", report: &report) {
            parity = AISWeekParity(note, needsWeekWord: true)
        }
        // U1 shows `periodicity` without saying what it means: 0 or 1 is read as plain, 2 only with odd/even words.
        if let periodicity = item.number("periodicity", report: &report), !(periodicity == 0 || periodicity == 1 || (periodicity == 2 && parity != nil)) {
            report.add(path + ".periodicity"); return nil
        }
        if dated, parity != nil { parity = nil }
        let room = structuredRoom(item, report: &report) ?? item.text("room", report: &report)
        // U2: the campus is shown only when it is not the default one.
        let building = item.flag("isDefaultCampus", report: &report) == false ? item.text("campus", report: &report) : nil
        let lesson = SchoolLesson(externalID: "", subjectID: id, weekday: weekday, cycleWeeks: parity?.cycleWeeks, start: start, end: end,
                                  validity: validity, room: room, building: building, teacher: teachers(item, report: &report),
                                  lessonType: type(item, report: &report))
        return (lesson, subject, item.text("periodId", report: &report))
    }

    private static func structuredRoom(_ item: AISObject, report: inout AISReport) -> String? {
        guard let value = item.members["roomStructured"], value != .null else { return nil }
        return AISObject(value, path: item.path + ".roomStructured", known: ["name", "id"], report: &report)?.text("name", report: &report)
    }

    private static func teachers(_ item: AISObject, report: inout AISReport) -> String? {
        AISText.join((item.list("teachers", report: &report) ?? []).compactMap { value in
            AISObject(value, path: item.path + ".teachers[]", known: ["fullName", "shortName", "id"], report: &report)?
                .text("fullName", "shortName", report: &report)
        })
    }

    /// `typeName` as a word ("Prednáška", "Cvičenie", "Laboratórne cvičenie"), else U2's flags: consultation none, seminar, lecture.
    private static func type(_ item: AISObject, report: inout AISReport) -> LessonType? {
        if let name = item.text("typeName", report: &report) {
            if let type = ImportVocabulary.lessonType(name, bracketed: false, languages: ["sk", "cs"]) { return type }
            for word in name.split(separator: " ") {
                if let type = ImportVocabulary.lessonType(String(word), bracketed: false, languages: ["sk", "cs"]) { return type }
            }
        }
        if item.flag("isConsultation", report: &report) == true { return nil }
        return item.flag("isSeminar", report: &report).map { $0 ? .seminar : .lecture }
    }

    /// `daysOff[]`: a date as text, or `{date}` / `{from,to}` / `{dateFrom,dateTo}` with an optional `name`/`note`. Never seen
    /// filled (U2), so any other form is refused.
    /// Each entry is clamped to `range` before it is spread over days; each day once (the first note wins). More than
    /// `maxDaysOff` entries is refused: no real term has that many, and a hostile answer must stay cheap.
    static let maxDaysOff = 1000

    private static func daysOff(_ root: AISObject, range: LocalDateRange, report: inout AISReport) -> [(LocalDate, String?)] {
        var days: [LocalDate: String?] = [:]
        let entries = root.list("daysOff", report: &report) ?? []
        guard entries.count <= maxDaysOff else { report.add("(root).daysOff"); return [] }
        for value in entries {
            if case .string(let text) = value {
                guard let date = AISDates.date(AISText.clean(text)) else { report.add("daysOff[]"); continue }
                if range.contains(date), days[date] == nil { days[date] = .some(nil) }
                continue
            }
            guard let item = AISObject(value, path: "daysOff[]", known: ["date", "from", "to", "dateFrom", "dateTo", "name", "note"],
                                       report: &report) else { continue }
            let note = item.text("name", "note", report: &report)
            let start = item.text("date", "from", "dateFrom", report: &report).flatMap(AISDates.date)
            let end = item.has("date") ? start : item.text("to", "dateTo", report: &report).flatMap(AISDates.date)
            guard let start, let end, start <= end else { report.add("daysOff[].date"); continue }
            let clamped = LocalDateRange(start: max(start, range.start), end: min(end, range.end))
            for day in clamped.days where days[day] == nil { days[day] = .some(note) }
        }
        return days.sorted { $0.key < $1.key }.map { ($0.key, $0.value) }
    }

    private static func slotKey(_ l: SchoolLesson) -> String {
        "\(l.subjectID)|\(l.start?.isoString ?? "")|\(l.end?.isoString ?? "")"
    }

    private static func order(_ l: SchoolLesson) -> String {
        [l.validity.map { "\($0.start)" } ?? "", l.start?.isoString ?? "", l.subjectID, l.end?.isoString ?? "", l.room ?? "", l.building ?? "",
         l.teacher ?? ""].joined(separator: "|")
    }
}
