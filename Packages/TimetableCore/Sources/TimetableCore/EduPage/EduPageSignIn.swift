import Foundation

/// A password, session cookie, login token or second-factor secret. Not `Codable` and not `Hashable`, and it prints as "•••", so
/// it cannot land in a JSON file, a log or a crash text by accident (SECURITY_REQUIREMENTS S12). Only `value` gives it out: to the
/// Keychain and to a request body.
public struct EduPageSecret: Sendable, CustomStringConvertible, CustomDebugStringConvertible, CustomReflectable {
    public let value: String

    public init(_ value: String) { self.value = value }

    public var description: String { "•••" }
    public var debugDescription: String { "•••" }
    public var customMirror: Mirror { Mirror(self, children: []) }
}

/// One school and pupil an EduPage account reaches (`/login/mauth`), without its session (that is `EduPageSignedIn.session`).
public struct EduPageAccount: Codable, Hashable, Sendable {
    public var userID: String
    public var school: EduPageSchool
    /// "Student", "Rodic" (parent), … as EduPage names it.
    public var role: String
    public var firstName: String
    public var lastName: String
    public var needsSecondFactor: Bool
}

/// An account with its session (`PHPSESSID` for that school): the session goes to the Keychain only.
public struct EduPageSignedIn: Sendable {
    public var account: EduPageAccount
    public var session: EduPageSecret
}

/// Answers of the sign-in steps (docs/specs/SCHOOL_SYNC.md §4). Only reading: the app sends `EduPageRequest`s.
public enum EduPageSignIn {
    /// The accounts of a mobile login. No account: `wrongName` when EduPage says the name is unknown (`needEdupage`), else
    /// `wrongPassword`; a picture check: `captcha`.
    public static func accounts(answer: Data) throws(EduPageError) -> [EduPageSignedIn] {
        let root = try EduPageJSON.object(answer)
        if EduPageJSON.bool(root["captcha"]) || EduPageJSON.bool(root["needCaptcha"]) || EduPageJSON.bool(root["cap"]) { throw .captcha }
        let accounts = EduPageJSON.objects(root["users"]).compactMap { row -> EduPageSignedIn? in
            guard let user = EduPageJSON.text(row["userid"]), let session = EduPageJSON.text(row["esid"]),
                  let school = EduPageJSON.text(row["edupage"]).flatMap({ try? EduPageSchool(input: $0) }) else { return nil }
            let account = EduPageAccount(userID: user, school: school, role: EduPageJSON.text(row["typ"]) ?? "",
                                         firstName: EduPageJSON.name(row["firstname"] ?? row["first_name"]) ?? "",
                                         lastName: EduPageJSON.name(row["lastname"] ?? row["last_name"]) ?? "",
                                         needsSecondFactor: EduPageJSON.bool(row["need2fa"]))
            return EduPageSignedIn(account: account, session: EduPageSecret(session))
        }
        if accounts.isEmpty { throw EduPageJSON.bool(root["needEdupage"]) ? .wrongName : .wrongPassword }
        return accounts
    }

    /// The token of web login step 1.
    public static func token(answer: Data) throws(EduPageError) -> EduPageSecret {
        guard let token = EduPageJSON.text(try EduPageJSON.object(answer)["token"]) else { throw .unreadable }
        return EduPageSecret(token)
    }

    public enum WebLogin: Sendable {
        case signedIn(session: EduPageSecret?)
        /// Go on with `secondFactorPage`.
        case secondFactor(session: EduPageSecret?)
    }

    /// The answer of web login step 2 or of finishing the second factor (both may come as `eqz:` + base64).
    public static func webLogin(answer: Data) throws(EduPageError) -> WebLogin {
        let root = try EduPageJSON.object(answer)
        guard EduPageJSON.string(root["status"])?.lowercased() == "ok" else {
            let error = [EduPageJSON.string(EduPageJSON.object(root["err"])?["error_id"]), EduPageJSON.string(root["error"])]
                .compactMap { $0?.lowercased() }.joined(separator: " ")
            if error.contains("captcha") { throw .captcha }
            if error.contains("password") || error.contains("heslo") { throw .wrongPassword }
            if error.contains("user") || error.contains("meno") || error.contains("name") || error.contains("login") { throw .wrongName }
            throw .unreadable
        }
        let session = EduPageJSON.text(root["session"]).map(EduPageSecret.init)
        return EduPageJSON.bool(root["need2fa"]) ? .secondFactor(session: session) : .signedIn(session: session)
    }

    public struct SecondFactor: Hashable, Sendable {
        /// Devices with the EduPage app that can confirm; empty = only the e-mail code.
        public var deviceNames: [String]
        /// The masked address the code goes to.
        public var email: String?

        public init(deviceNames: [String], email: String?) {
            self.deviceNames = deviceNames
            self.email = email
        }
    }

    /// The `var props = {…};` of the second-factor page.
    public static func secondFactor(page: Data) throws(EduPageError) -> SecondFactor {
        guard let data = EduPageJSON.embedded(page, after: "var props ="), let props = try? EduPageJSON.object(data) else {
            throw .unreadable
        }
        return SecondFactor(deviceNames: EduPageJSON.strings(props["deviceNames"]).compactMap { EduPageJSON.name($0) },
                            email: EduPageJSON.name(props["email"]))
    }

    public enum Confirmation: Sendable {
        case waiting
        case expired
        /// Finish with `EduPageRequest.twoFactorComplete(secret:)`; never stored.
        case confirmed(secret: EduPageSecret)
    }

    /// One poll answer (every 3 s, at most 5 minutes; the caller counts the time).
    public static func confirmation(answer: Data) -> Confirmation {
        guard let root = try? EduPageJSON.object(answer) else { return .waiting }
        if EduPageJSON.string(root["status"])?.lowercased() == "ok", let secret = EduPageJSON.text(root["data"]) {
            return .confirmed(secret: EduPageSecret(secret))
        }
        return EduPageJSON.bool(EduPageJSON.object(root["data"])?["requestexpired"]) ? .expired : .waiting
    }

    /// The e-mail code was sent (`nil`), or EduPage wants the user to wait this many seconds first.
    public static func emailCode(answer: Data) throws(EduPageError) -> Int? {
        let root = try EduPageJSON.object(answer)
        if EduPageJSON.string(root["status"])?.lowercased() == "ok" { return nil }
        guard let seconds = EduPageJSON.int(EduPageJSON.object(root["data"])?["retryInSeconds"]) else { throw .unreadable }
        return max(seconds, 1)
    }

    /// `true` when a parent account switched to the child (the answer starts with "OK").
    public static func switchedChild(answer: Data) -> Bool {
        String(decoding: answer.prefix(16), as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("OK")
    }

    /// A dead session: a redirect to the login page, or the body `notlogged`.
    public static func isSignedOut(status: Int, location: String?, body: Data) -> Bool {
        if (300..<400).contains(status), location?.contains("/login") == true { return true }
        return body.count < 64 && String(decoding: body, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines) == "notlogged"
    }

    /// Throws `wrongChild` when a page of pupil data names another pupil than `studentID`, or none at all.
    static func check(_ data: [String: Any], studentID: String?) throws(EduPageError) {
        guard let studentID else { return }
        if EduPageJSON.text(data["studentid"]) != studentID { throw .wrongChild }
    }
}

/// Grades (`/znamky/`, the JSON argument of `znamkyStudentViewer(`).
public enum EduPageGrades {
    public struct Result: Hashable, Sendable {
        public var grades: [SchoolGrade]
        public var subjects: [SchoolSubject]
        /// Grades not imported: words, symbols, "2-", points in a subject that also has marks, damaged values.
        public var leftOut: Int
    }

    /// Marks (type 1) as they are ("1", "1,5", also with a comment after a space or in brackets); points and percent (types 2, 3)
    /// as percent, from the value and the maximum (`p_vaha_body`), and only in subjects without marks, because one average
    /// cannot mix scales. Weight = `p_vaha` / 20. `studentID` (parent accounts): another pupil's page is refused.
    public static func result(page: Data, studentID: String? = nil) throws(EduPageError) -> Result {
        let data = try EduPageJSON.embeddedObject(page, call: "znamkyStudentViewer")
        try EduPageSignIn.check(data, studentID: studentID)
        var events: [String: [String: [String: Any]]] = [:]
        for (provider, value) in EduPageJSON.object(data["vsetkyUdalosti"]) ?? [:] {
            var rows: [String: [String: Any]] = [:]
            if let byID = value as? [String: Any] {
                for (id, row) in byID { if let row = row as? [String: Any] { rows[EduPageJSON.text(row["UdalostID"]) ?? id] = row } }
            } else {
                for row in EduPageJSON.objects(value) { if let id = EduPageJSON.text(row["UdalostID"]) { rows[id] = row } }
            }
            events[provider] = rows
        }
        var names: [String: SchoolSubject] = [:]
        let predmety = data["predmety"]
        for (key, value) in (predmety as? [String: Any] ?? [:]).map({ ($0.key, $0.value) })
            + EduPageJSON.objects(predmety).map({ (EduPageJSON.text($0["PredmetID"]) ?? "", $0 as Any) }) {
            guard let row = value as? [String: Any], let name = EduPageJSON.name(row["p_meno"]) ?? EduPageJSON.name(row["p_skratka"]) else { continue }
            let id = EduPageJSON.text(row["PredmetID"]) ?? key
            names[id] = SchoolSubject(externalID: id, name: name, shortName: EduPageJSON.name(row["p_skratka"]))
        }
        var marks: [SchoolGrade] = [], points: [SchoolGrade] = [], leftOut = 0, seen = Set<String>()
        for row in EduPageJSON.objects(data["vsetkyZnamky"]) {
            guard let id = EduPageJSON.text(row["znamkaid"]), seen.insert(id).inserted else { continue }
            let event = EduPageJSON.text(row["udalostid"]).flatMap { events[EduPageJSON.text(row["provider"]) ?? "edupage"]?[$0] } ?? [:]
            let subjectID = [EduPageJSON.text(row["predmetid"]), EduPageJSON.text(event["PredmetID"])].compactMap { $0 }.first { $0 != "vsetky" }
            // Without its event the grade's type is unknown: a 3 could be a mark or points.
            guard let subjectID, let subject = names[subjectID]?.name, let date = EduPageJSON.date(row["datum"]),
                  let raw = EduPageJSON.text(row["data"]), let type = EduPageJSON.string(event["p_typ_udalosti"]) else { leftOut += 1; continue }
            let weight = EduPageJSON.double(event["p_vaha"]).map { SchoolNumber.rounded($0 * 5) } ?? 100
            var value: Int?
            if type == "1" {
                value = mark(raw)
            } else if let number = mark(raw).map({ Double($0) / 100 }) {
                if let maximum = EduPageJSON.double(event["p_vaha_body"]), maximum > 0 {
                    value = number <= maximum ? SchoolNumber.rounded(number / maximum * 10_000) : nil
                } else if (0...100).contains(number) {
                    value = SchoolNumber.rounded(number * 100)
                }
            }
            let grade = value.flatMap { value in weight.map { SchoolGrade(externalID: id, subjectID: subject, title: EduPageJSON.name(event["p_meno"]) ?? "", valueHundredths: value,
                                                weightHundredths: $0, date: date) } }
            guard let grade, Grade.valueRange.contains(grade.valueHundredths), Grade.weightRange.contains(grade.weightHundredths) else {
                leftOut += 1; continue
            }
            if type == "1" { marks.append(grade) } else { points.append(grade) }
        }
        let markSubjects = Set(marks.map(\.subjectID))
        let kept = points.filter { !markSubjects.contains($0.subjectID) }
        leftOut += points.count - kept.count
        let grades = marks + kept
        let usedNames = Set(grades.map(\.subjectID))
        // A subject's external ID is its name, as in the timetable (EduPage's numbers change between versions).
        var seenNames = Set<String>()
        let subjects = names.sorted { $0.key < $1.key }.map(\.value).filter { usedNames.contains($0.name) && seenNames.insert($0.name).inserted }
            .map { SchoolSubject(externalID: $0.name, name: $0.name, shortName: $0.shortName) }
        return Result(grades: grades, subjects: subjects, leftOut: leftOut)
    }

    /// A plain number in hundredths ("1", "1,5", "1.5", "2 (better)"); `nil` for "2-", words and symbols.
    static func mark(_ raw: String) -> Int? {
        let text = raw.replacingOccurrences(of: "\u{00A0}", with: " ").trimmingCharacters(in: .whitespaces)
        let head = text.prefix { $0 != " " && $0 != "(" }.replacingOccurrences(of: ",", with: ".")
        guard !head.isEmpty, head.allSatisfy({ $0.isASCII && ($0.isNumber || $0 == ".") }), head.filter({ $0 == "." }).count <= 1,
              head.first != ".", head.last != ".", head.count <= 9, let number = Double(head) else { return nil }
        return SchoolNumber.rounded(number * 100)
    }
}

/// Homework, tests and projects (`/exam/`, the JSON argument of `homeworklist(`).
public enum EduPageHomework {
    public struct Result: Hashable, Sendable {
        public var tasks: [SchoolTask]
        public var exams: [SchoolExam]
        public var subjects: [SchoolSubject]
        /// Lessons, unknown types, and exams without a date.
        public var leftOut: Int
    }

    /// `hw`, `etesthw` → homework; `pexam`, `projekt` → assignment; `exam`, `bexam`, `sexam`, `oexam`, `rexam`, `testing`, `test`,
    /// `etest`, `etestprint` → exam. In "a|b" the part after "|" decides first. Deleted ones (`stav` "d") are left out, so a
    /// refresh deletes them; a task without a due date stays undated.
    public static func result(page: Data, studentID: String? = nil) throws(EduPageError) -> Result {
        let data = try EduPageJSON.embeddedObject(page, call: "homeworklist")
        try EduPageSignIn.check(data, studentID: studentID)
        var tasks: [SchoolTask] = [], exams: [SchoolExam] = [], subjects: [String: SchoolSubject] = [:], leftOut = 0, seen = Set<String>()
        for row in EduPageJSON.objects(data["homeworks"]) {
            guard let id = EduPageJSON.text(row["homeworkid"]), seen.insert(id).inserted, EduPageJSON.string(row["stav"]) != "d" else { continue }
            let parts = (EduPageJSON.string(row["typ"]) ?? "").lowercased().split(separator: "|").map(String.init)
            guard let kind = (parts.reversed().lazy.compactMap(kind).first), let title = EduPageJSON.name(row["name"]) else { leftOut += 1; continue }
            // By name, as in the timetable; an item without a subject name has no subject.
            let subject = EduPageJSON.name(row["predmet_meno"])
            if let subject, subjects[subject] == nil { subjects[subject] = SchoolSubject(externalID: subject, name: subject) }
            let due = EduPageJSON.date(row["dateto"])
            let notes = EduPageJSON.notes(row["details"])
            switch kind {
            case .task(let taskKind):
                tasks.append(SchoolTask(externalID: id, subjectID: subject, title: title, kind: taskKind, due: due, notes: notes))
            case .exam(let examKind):
                guard let date = due ?? EduPageJSON.date(row["datefrom"]) else { leftOut += 1; continue }
                exams.append(SchoolExam(externalID: id, subjectID: subject, title: title, kind: examKind, date: date, notes: notes))
            }
        }
        let used = Set(tasks.compactMap(\.subjectID) + exams.compactMap(\.subjectID))
        return Result(tasks: tasks, exams: exams, subjects: subjects.values.filter { used.contains($0.externalID) }
            .sorted { $0.externalID < $1.externalID }, leftOut: leftOut)
    }

    enum Kind { case task(TaskKind), exam(ExamKind) }

    static func kind(_ type: String) -> Kind? {
        switch type {
        case "hw", "etesthw": return .task(.homework)
        case "pexam", "projekt": return .task(.assignment)
        case "oexam": return .exam(.oral)
        case "exam", "bexam", "sexam", "rexam": return .exam(.written)
        case "testing", "test", "etest", "etestprint": return .exam(.test)
        default: return nil
        }
    }
}
