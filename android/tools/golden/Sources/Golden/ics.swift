// ics.json: every android/golden/ics/<name>.ics read for several zones ("<name>|<zone>"), and "zone|<TZID>": which zone a TZID means.
// ics-fuzz.json: random damaged calendars, keyed by the file in Base64. Lines: J|canonical share payload, N|notice, O|occurrences|first, or E|error;
// then the one-time events (STUDENT_TOOLS §4.1): S|event and suggestion, P|payload of the suggestions ("=" when it is J's), C|SHA-256 (NFC) of the
// payload of three patterns of choices, X|exam added to a timetable of the student, Y|the same for other subjects and a second time.
// ics-exams-fuzz.json: the same for calendars full of exams.
import Foundation
import TimetableCore
import TimetableUI

private let today = LocalDate("2026-12-28")!

private func ics(_ data: Data, _ zone: String) throws -> [String] {
    do {
        let result = try ICSImport.result(from: data, timeZone: TimeZone(identifier: zone)!, today: today, languages: ["sk"], name: "Import",
                                          breakName: "Bez vyučovania")
        return ["J|" + String(decoding: try ShareCodec.canonicalJSON(result.payload), as: UTF8.self)] + result.notices.map { "N|\($0.text)" }
            + [line("O", result.occurrences.count, result.occurrences.first?.date, result.occurrences.first?.start)] + singles(result)
    } catch let error as ICSImportError {
        return ["E|" + error.rawValue]
    }
}

/// The student's own subjects an exam may name.
private let subjectLists = [
    ["Matematika", "Fyzika", "Chémia", "Lineárna algebra", "Lineárna algebra a geometria", "IT", "M", "Dejepis", "Fyzikálna chémia", "Právo"],
    ["Fyzika", "Fyzikum", "Biológia", "Biologie", "Ekonómia", "Ekonomika", "История", "数学", "Café", "Cafe\u{301}", "Anglický jazyk", "Nemecký jazyk"],
    ["Lab", "a b", "Informatika", "Informačné systémy", "Tělesná výchova", "Фізика", "Straße", "2", "Matematika 2", "Algebra lineárna"],
]

private func singles(_ result: ICSImportResult) -> [String] {
    func payload(_ choices: [ICSSingleChoice]) -> String {
        do {
            let chosen = try result.payload(choices: choices)
            return chosen == result.payload ? "=" : String(decoding: try ShareCodec.canonicalJSON(chosen), as: UTF8.self)
        } catch { return "E." + ((error as? ICSImportError)?.rawValue ?? "?") }
    }
    var lines = result.singles.map { line("S", $0.date, $0.start, $0.end, $0.subject, $0.lessonType?.rawValue, $0.room, $0.examKind?.rawValue, $0.suggestion.rawValue) }
    guard !lines.isEmpty else { return [] }
    lines.append("P|" + payload(result.suggestedChoices))
    for pattern in 0..<3 {
        let text = payload(result.singles.indices.map { ICSSingleChoice.allCases[($0 + pattern) % 3] })
        let digest = TabulaSHA256.digest(Data(text.precomposedStringWithCanonicalMapping.utf8)).map { String(format: "%02x", $0) }.joined()
        lines.append("C|" + (text.count < 20 ? text : digest))
    }
    let exams = result.draft(choices: result.singles.map { _ in .exam }).exams
    for (number, names) in subjectLists.enumerated() {
        var own = SharePayloadV1(timetable: ShareTimetable(name: "Own", timeStructure: .freeForm(defaultDurationMinutes: 45)),
                                 subjects: names.map { ShareSubject(name: $0, color: .black) })
        // One of them was typed by the student before, in capitals.
        own.includesTasks = true
        own.exams = [ShareExam(title: exams[0].title.uppercased(), date: exams[0].date, start: exams[0].start)]
        var ids = SequentialIDGenerator(namespace: 0x1C5), clock = HybridLogicalClock(node: 0x1C5)
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let imported = try! ShareImport.materialize(own, ids: &ids, clock: &clock, now: now)
        var database = try! imported.inserted(into: TabulaDatabase(settings: .untouchedDefaults))
        func add() -> (exams: [Exam], skipped: Int) { ICSImportResult.exams(exams, into: imported.timetable.id, of: database, ids: &ids, clock: &clock, now: now) }
        let first = add()
        let subjects = first.exams.map { exam in imported.subjects.firstIndex { $0.id == exam.subjectID }.map { "\($0)" } ?? "-" }
        if number == 0 {
            lines += zip(first.exams, subjects).map { line("X", $0.id.uuidString, $0.title, $1, $0.kind.rawValue, $0.date, $0.start, $0.end, $0.room) }
        }
        database.exams += first.exams
        lines.append(line("Y", number, subjects, first.skipped, add().skipped))
    }
    return lines
}

private let tzids = [
    "UTC", "GMT", "Z", "CET", "EST", "MST", "HST", "EET", "WET", "MET", "EST5EDT", "PST8PDT", "PST", "CST", "BST", "IST", "CEST", "GMT+2", "GMT+02:00", "GMT+0200", "GMT0", "UTC+1",
    "UTC+01:00", "+01:00", "-05:00", "+0100", "Etc/GMT-2", "Etc/UTC", "Europe/Bratislava", "europe/bratislava", "EUROPE/PRAGUE", "Europe/Kyiv", "Europe/Kiev", "Asia/Calcutta",
    "Asia/Kolkata", "US/Eastern", "America/Argentina/Buenos_Aires", "America/Buenos_Aires", "Asia/Tehran", "Pacific/Apia", "Australia/Lord_Howe", "Europe/Nowhere", "Bratislava", "",
    "/", "//", "Europe/", "/Europe/London", "tzone://Microsoft/Utc", "tzone://Microsoft/Custom", "/mozilla.org/20070129_1/Europe/Berlin", "/x/America/Indiana/Knox",
    "/a/b/c/Europe/London", "Romance Standard Time", "CENTRAL EUROPE STANDARD TIME", "(UTC+01:00) Bratislava, Budapest", "Customized Time Zone", " Europe/London", "Europe/London ",
    "../etc/passwd", "posix/Europe/London", "right/Europe/London", "Factory", "SystemV/EST5", "ROC", "GB", "Japan", "NZ", "UCT", "Zulu", "Universal",
]

/// [exams]: titles, categories and whole days of exams; without them the calendars are those from before one-time events.
private func icsFuzz(_ count: Int, seed: UInt64, exams: Bool = false) throws -> [String: [String]] {
    var rng = SplitMix(state: seed)
    func pick<T>(_ items: [T]) -> T { items[Int(rng.next() % UInt64(items.count))] }
    func chance(_ n: UInt64) -> Bool { rng.next() % n == 0 }
    let plainTitles = ["Matematika", "Fyzika (P)", "Fyzika [cv]", "Lab: Chémia", "Analysis I UE", "VL Übung", "Те\u{301}ма (лекція)", "数学 演習", "Cafe\u{301}", "Café", "a - b - Seminar",
                  "x;\\, y\\\\ \\n z", "(((Lab)))", "()", "  ", "E-Lab", "Lab-", "-Lab", "👩‍🏫 Lab", "ǅ LEC", "ŁÓDŹ TUT", "\u{A0}Lab\u{A0}A", "\u{202E}Lab", "Straße SEM", "Lecture", "_LEC_", "TD/TP"]
    let examTitles = ["Skúška", "Skúška z fyziky", "Zápočet z matematiky", "Zápočet – Fyzika", "SKU\u{301}S\u{30C}KA: CHÉMIA", "Písomka z práva", "Test z IT", "IT", "m", "Midterm",
                      "Lineárna algebra a geometria - skúška", "Skúška z lineárnej algebry", "Fyzika a chémia – test", "Test Driven Development", "Kvíz z dejepisu",
                      "Exam (Lecture)", "Exam, Lab", "Klausur", "Prüfung Straße", "Іспит з фізики", "Контрольна робота", "Контролни задатак", "Испит: история", "期末試験", "数学考试", "小テスト 数学",
                      "中間試験", "テスト", "Kartkówka", "Egzamin z matematyki", "ZÁRTHELYI", "Examen", "Partiel", "Colocviu", "Exam\\nweek", "Examples", "Zápočtová práca", "exam2", "Zkouška 2",
                      "Skúška z biológii", "Test z matematiky 2", "Ekonomika podniku skúška", "Písomka z ekonómie", "Cafe\u{301} exam", "Quiz", "Exam", "Exam", "Skúška z cudzieho jazyka", "ﬁnal exam", "Exam\u{200B}", "١ test"]
    let words = ["skúška", "Zápočet z", "test z", "písomka", "Exam –", "a", "podniku", "fyziky", "Fyzika", "fyzikum", "chémie", "Chémia", "matematiky", "matematika 2", "dejepisu", "práva", "biológii", "biológie",
                 "ekonómie", "ekonomika", "informatiky", "informačných", "systémov", "lineárna algebra", "lineárnej algebry", "geometria", "anglický jazyk", "nemeckého jazyka", "tělesné výchovy", "фізики", "історія",
                 "историе", "истории", "数学", "IT", "M", "lab", "algebra", "STRASSE", "café", "fyzikálna", "Fyzikou"]
    func title() -> String {
        guard exams else { return pick(plainTitles) }
        switch rng.next() % 5 {
        case 0: return pick(plainTitles)
        case 1, 2: return pick(examTitles)
        default: return (0...(1 + rng.next() % 3)).map { _ in pick(words) }.joined(separator: " ")
        }
    }
    let zones = ["", "", "", ";TZID=Europe/Bratislava", ";TZID=\"GMT Standard Time\"", ";TZID=America/New_York", ";TZID=Nowhere", ";VALUE=DATE-TIME"]
    let numbers = ["1", "2", "3", "12", "0", "-1", "+3", "٣", "4294967297", "2147483648", "9223372036854775807", "99999999999999999999", "1000", "1001", "x", ""]
    func date() -> String {
        let day = LocalDate("2026-06-01")!.adding(days: Int(rng.next() % 500)).isoString.replacingOccurrences(of: "-", with: "")
        let clock = exams && !chance(8) ? pick(["080000", "093000", "130000"]) : pick(["080000", "093000", "023000", "013000", "233000", "120060", "235959", "240000", "0800", "1300000"])
        return pick(["20270328", "20271031", "20261228", day, day, day, day]) + pick(["", "T", "T", "T", "T", "T", "T", "T", "t"]) + clock + pick(["", "", "Z", "z"])
    }
    func rule() -> String {
        var parts = ["FREQ=" + pick(["WEEKLY", "WEEKLY", "WEEKLY", "DAILY", "daily", "MONTHLY", ""])]
        if chance(2) { parts.append("INTERVAL=" + pick(numbers)) }
        if chance(2) { parts.append("COUNT=" + pick(numbers)) }
        if chance(3) { parts.append("UNTIL=" + date()) }
        if chance(2) { parts.append("BYDAY=" + pick(["MO", "MO,TH", "SU,TU", "tu", "1MO", "", ",", "MO,,FR", "XX"])) }
        if chance(3) { parts.append("WKST=" + pick(["SU", "MO", "WE", "Q"])) }
        return parts.joined(separator: pick([";", ";", ";", ";;", "; "]))
    }
    var result: [String: [String]] = [:]
    for _ in 0..<count {
        var lines = ["BEGIN:VCALENDAR"]
        if chance(3) { lines.append("X-WR-CALNAME:" + pick(plainTitles)) }
        for number in 0..<(1 + rng.next() % (exams ? 12 : 6)) {
            let zone = pick(zones), start = date()
            lines += ["BEGIN:VEVENT", "UID:\(number % 2)", "SUMMARY:" + title(), "DTSTART\(zone):" + start]
            if exams {
                if chance(5) { lines.append("CATEGORIES:" + pick(["Exam", "Skúška\\, Lab", "Výuka", "Quiz,Exam", "zápočet", "期末"])) }
                if chance(4) {   // a whole day, most of them one day long and without a rule
                    let day = LocalDate("2026-06-01")!.adding(days: Int(rng.next() % 500))
                    func text(_ date: LocalDate) -> String { date.isoString.replacingOccurrences(of: "-", with: "") }
                    lines[lines.lastIndex { $0.hasPrefix("DTSTART") }!] = "DTSTART;VALUE=DATE:" + text(day)
                    let end = [nil, nil, "DTEND;VALUE=DATE:" + text(day.adding(days: 1)), "DTEND;VALUE=DATE:" + text(day.adding(days: 2)), "DTEND;VALUE=DATE:" + text(day), "DTEND:" + date(),
                               "DURATION:P1D", "DURATION:PT24H", "DURATION:P2D", "DURATION:PT1H"]
                    if let end = pick(end) { lines.append(end) }
                    if chance(3) { lines.append("LOCATION:Aula") }
                    if chance(6) { lines.append(pick(["RRULE:FREQ=DAILY;COUNT=2", "RDATE;VALUE=DATE:" + text(day.adding(days: 7)), "EXRULE:FREQ=DAILY", "STATUS:CANCELLED"])) }
                    lines.append("END:VEVENT")
                    continue
                }
            }
            switch rng.next() % 6 {
            case 0: lines.append("DTEND\(zone):" + date())
            case 1: lines.append("DURATION:" + pick(["PT90M", "P1W", "PT", "P", "-PT1H", "+PT1H", "PT1H30M", "P999999W999999W999999W", "PT9999999M", "PT45M30S", "P0DT2H", "pt1h"]))
            default: lines.append("DURATION:PT\(15 * (1 + rng.next() % 10))M")
            }
            if chance(2) { lines.append("LOCATION:" + pick(["A 101", "A\\, 101", " ", "Aula", "\u{200B}B", "Cafe\u{301}", "Café"])) }
            if !chance(3), !exams || chance(3) { lines.append("RRULE:" + (exams && chance(2) ? "FREQ=WEEKLY;COUNT=\(1 + rng.next() % 4)" : rule())) }
            if chance(3) { lines.append("EXDATE\(pick(zones)):" + (0...rng.next() % 3).map { _ in chance(2) ? start : date() }.joined(separator: ",")) }
            if chance(5) { lines.append("RDATE\(pick(zones)):" + pick([date(), date() + "/PT1H", date() + "/" + date(), "/PT1H", date() + "/"])) }
            if chance(6) { lines += ["RECURRENCE-ID\(zone):" + date(), "SEQUENCE:" + pick(numbers)] }
            if chance(12) { lines.append("STATUS:" + pick(["CANCELLED", "cancelled ", "CONFIRMED"])) }
            lines.append("END:VEVENT")
        }
        lines.append("END:VCALENDAR")
        var bytes = Array(lines.joined(separator: pick(["\r\n", "\n"])).utf8)
        if chance(exams ? 12 : 3) {
            for _ in 0...rng.next() % 4 {
                let index = Int(rng.next() % UInt64(bytes.count))
                switch rng.next() % 3 {
                case 0: bytes[index] = UInt8(rng.next() % 256)
                case 1: bytes.remove(at: index)
                default: bytes.insert(contentsOf: Array("\r\n ".utf8), at: index)
                }
            }
        }
        let data = Data(bytes)
        result[data.base64EncodedString()] = try ics(data, "Europe/Bratislava")
    }
    return result
}

/// A longer ics-exams-fuzz.json.
func writeICSExams(to file: URL, count: Int, seed: UInt64) throws { try json(try icsFuzz(count, seed: seed, exams: true)).write(to: file) }

func writeICS(to out: URL, count: Int = 400, seed: UInt64 = 1) throws {
    let folder = out.appending(path: "ics")
    var sections: [String: [String]] = [:]
    for name in try names(in: folder, suffix: ".ics") {
        let data = try Data(contentsOf: folder.appending(path: "\(name).ics"))
        for zone in ["Europe/Bratislava", "America/New_York", "Asia/Tokyo"] { sections["\(name)|\(zone)"] = try ics(data, zone) }
    }
    for tzid in tzids {
        let event = "BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:x\nDTSTART;TZID=\"\(tzid)\":20270707T080000\nDURATION:PT1H\nEND:VEVENT\nEND:VCALENDAR"
        // Kiritimati (UTC+14) has the offset of no zone in the list, so every known one is reported as converted.
        sections["zone|\(tzid)"] = try ics(Data(event.utf8), "Pacific/Kiritimati").filter { !$0.hasPrefix("J") }
    }
    try json(sections).write(to: out.appending(path: "ics.json"))
    try json(try icsFuzz(count, seed: seed)).write(to: out.appending(path: "ics-fuzz.json"))
    try writeICSExams(to: out.appending(path: "ics-exams-fuzz.json"), count: count / 2, seed: seed)
    print(sections.count, "calendar cases")
}
