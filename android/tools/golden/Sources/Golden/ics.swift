// ics.json: every android/golden/ics/<name>.ics read for several zones ("<name>|<zone>"), and "zone|<TZID>": which zone a TZID means.
// ics-fuzz.json: random damaged calendars, keyed by the file in Base64. Lines: J|canonical share payload, N|notice, or E|error.
import Foundation
import TimetableCore

private let today = LocalDate("2026-12-28")!

private func ics(_ data: Data, _ zone: String) throws -> [String] {
    do {
        let result = try ICSImport.result(from: data, timeZone: TimeZone(identifier: zone)!, today: today, languages: ["sk"], name: "Import",
                                          breakName: "Bez vyučovania")
        return ["J|" + String(decoding: try ShareCodec.canonicalJSON(result.payload), as: UTF8.self)] + result.notices.map { "N|\($0.text)" }
            + ["O|\(result.occurrences.count)|\(result.occurrences[0].date)|\(result.occurrences[0].start)"]
    } catch let error as ICSImportError {
        return ["E|" + error.rawValue]
    }
}

private let tzids = [
    "UTC", "GMT", "Z", "CET", "EST", "MST", "HST", "EET", "WET", "MET", "EST5EDT", "PST8PDT", "PST", "CST", "BST", "IST", "CEST", "GMT+2", "GMT+02:00", "GMT+0200", "GMT0", "UTC+1",
    "UTC+01:00", "+01:00", "-05:00", "+0100", "Etc/GMT-2", "Etc/UTC", "Europe/Bratislava", "europe/bratislava", "EUROPE/PRAGUE", "Europe/Kyiv", "Europe/Kiev", "Asia/Calcutta",
    "Asia/Kolkata", "US/Eastern", "America/Argentina/Buenos_Aires", "America/Buenos_Aires", "Asia/Tehran", "Pacific/Apia", "Australia/Lord_Howe", "Europe/Nowhere", "Bratislava", "",
    "/", "//", "Europe/", "/Europe/London", "tzone://Microsoft/Utc", "tzone://Microsoft/Custom", "/mozilla.org/20070129_1/Europe/Berlin", "/x/America/Indiana/Knox",
    "/a/b/c/Europe/London", "Romance Standard Time", "CENTRAL EUROPE STANDARD TIME", "(UTC+01:00) Bratislava, Budapest", "Customized Time Zone", " Europe/London", "Europe/London ",
    "../etc/passwd", "posix/Europe/London", "right/Europe/London", "Factory", "SystemV/EST5", "ROC", "GB", "Japan", "NZ", "UCT", "Zulu", "Universal",
]

private func icsFuzz(_ count: Int, seed: UInt64) throws -> [String: [String]] {
    var rng = SplitMix(state: seed)
    func pick<T>(_ items: [T]) -> T { items[Int(rng.next() % UInt64(items.count))] }
    func chance(_ n: UInt64) -> Bool { rng.next() % n == 0 }
    let titles = ["Matematika", "Fyzika (P)", "Fyzika [cv]", "Lab: Chémia", "Analysis I UE", "VL Übung", "Те\u{301}ма (лекція)", "数学 演習", "Cafe\u{301}", "Café", "a - b - Seminar",
                  "x;\\, y\\\\ \\n z", "(((Lab)))", "()", "  ", "E-Lab", "Lab-", "-Lab", "👩‍🏫 Lab", "ǅ LEC", "ŁÓDŹ TUT", "\u{A0}Lab\u{A0}A", "\u{202E}Lab", "Straße SEM", "Lecture", "_LEC_", "TD/TP"]
    let zones = ["", "", "", ";TZID=Europe/Bratislava", ";TZID=\"GMT Standard Time\"", ";TZID=America/New_York", ";TZID=Nowhere", ";VALUE=DATE-TIME"]
    let numbers = ["1", "2", "3", "12", "0", "-1", "+3", "٣", "4294967297", "2147483648", "9223372036854775807", "99999999999999999999", "1000", "1001", "x", ""]
    func date() -> String {
        let day = LocalDate("2026-06-01")!.adding(days: Int(rng.next() % 500)).isoString.replacingOccurrences(of: "-", with: "")
        let clock = pick(["080000", "093000", "023000", "013000", "233000", "120060", "235959", "240000", "0800", "1300000"])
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
        if chance(3) { lines.append("X-WR-CALNAME:" + pick(titles)) }
        for number in 0..<(1 + rng.next() % 6) {
            let zone = pick(zones), start = date()
            lines += ["BEGIN:VEVENT", "UID:\(number % 2)", "SUMMARY:" + pick(titles), "DTSTART\(zone):" + start]
            switch rng.next() % 6 {
            case 0: lines.append("DTEND\(zone):" + date())
            case 1: lines.append("DURATION:" + pick(["PT90M", "P1W", "PT", "P", "-PT1H", "+PT1H", "PT1H30M", "P999999W999999W999999W", "PT9999999M", "PT45M30S", "P0DT2H", "pt1h"]))
            default: lines.append("DURATION:PT\(15 * (1 + rng.next() % 10))M")
            }
            if chance(2) { lines.append("LOCATION:" + pick(["A 101", "A\\, 101", " ", "Aula", "\u{200B}B", "Cafe\u{301}", "Café"])) }
            if !chance(3) { lines.append("RRULE:" + rule()) }
            if chance(3) { lines.append("EXDATE\(pick(zones)):" + (0...rng.next() % 3).map { _ in chance(2) ? start : date() }.joined(separator: ",")) }
            if chance(5) { lines.append("RDATE\(pick(zones)):" + pick([date(), date() + "/PT1H", date() + "/" + date(), "/PT1H", date() + "/"])) }
            if chance(6) { lines += ["RECURRENCE-ID\(zone):" + date(), "SEQUENCE:" + pick(numbers)] }
            if chance(12) { lines.append("STATUS:" + pick(["CANCELLED", "cancelled ", "CONFIRMED"])) }
            lines.append("END:VEVENT")
        }
        lines.append("END:VCALENDAR")
        var bytes = Array(lines.joined(separator: pick(["\r\n", "\n"])).utf8)
        if chance(3) {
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
    print(sections.count, "calendar cases")
}
