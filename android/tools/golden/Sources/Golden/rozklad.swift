// rozklad.json: ПС-Розклад (SCHOOL_SYNC_ROZKLAD) as the Swift core reads it. Sections whose key holds the input, each a list of lines as in
// main.swift: "table|" (windows-1251, one line per byte), "address|<text>", "owns|<server>|<address>" (owned, may follow),
// "outcome|<server>|<status>|<location>" ("-" = no location; "~" stands for the request's own query), "group|<ID>" (is an ID, its request),
// "range|<from>|<to>", "university|<JSON>", "selection|<JSON>" (stored values), "date|", "times|" and "kind|<text>", "today|<milliseconds>",
// "search|<text>", "texts|<JSON list>" (sorted as the screen shows them), "link|<text>" (kept, shown host), "answer|<Base64>" (read as a group
// list and as lessons, then planned on a first connect), "fixture|<name>" and "plan|<JSON list of steps>" / "fuzz|…" (see `Phone`).
import Foundation
@testable import TimetableCore
import TimetableUI

private let folder = fixtures.appending(path: "rozklad")
private let servers = ["dekanat.example", "https://rozklad.example:1443/", "https://185.12.34.56/"]
private let selection = RozkladTimetable.Selection(groupID: "-1021", groupName: "КН-21")

private func read(_ body: () throws -> [String]) -> [String] {
    do { return try body() } catch let error as RozkladError { return ["E|" + error.rawValue] } catch let error as SchoolSyncError {
        return ["E|sync." + error.rawValue]
    } catch { return ["E|" + (error is DecodingError ? "decoding" : "\(error)")] }
}

/// Tells "no value" from "".
private func given(_ text: String?) -> String? { text.map { "=" + $0 } }
private func sha(_ text: String) -> String { TabulaSHA256.digest(Data(text.utf8)).map { String(format: "%02x", $0) }.joined() }
private func utc(_ text: String) -> Int { Int(ISO8601DateFormatter().date(from: text + ":00Z")!.timeIntervalSince1970 * 1000) }
private func moment(_ milliseconds: Int) -> Date { Date(timeIntervalSince1970: Double(milliseconds) / 1000) }

/// The list as the screen shows it. Swift leaves texts open that `compare` calls equal; the tie goes to `<` (as decided for both apps).
private func sortedTexts(_ lessons: RozkladLessons) -> [String] {
    RozkladTimetable.groupTexts(lessons).sorted {
        let order = $0.compare($1, options: [.numeric, .caseInsensitive])
        return order == .orderedSame ? $0 < $1 : order == .orderedAscending
    }
}

private func lines(_ lessons: RozkladLessons) -> [String] {
    [line("A", given(lessons.object), lessons.unreadable, sortedTexts(lessons))] + lessons.lessons.map {
        line("L", $0.date, $0.number, $0.start, $0.end, given($0.half), given($0.subject), given($0.kind), given($0.teacher), given($0.room), given($0.group), given($0.link),
             $0.cancelled, $0.badTime)
    }
}

private func lines(_ leftOut: RozkladTimetable.LeftOut) -> String {
    line("O", leftOut.noTime, leftOut.borrowedTimes, leftOut.unreadable, leftOut.outsideRange, leftOut.cancelled, leftOut.hidden, leftOut.texts.map(\.description))
}

/// One phone that runs steps. A step: "now" (milliseconds), then "answer" (the body) with "from"/"to" (another range than the default), "group" and
/// "server" (the request's), "hidden", "confirmed"; or "edit" of the lesson "at" in the order of IDs: "note", "link" (with "text"), "delete", and
/// "restore" (the school's change "at" deleted).
private struct Phone {
    var database = DatabaseMutation.emptyBase
    var clock = HybridLogicalClock(node: 7)
    var stored: SchoolSnapshot?

    private mutating func write<E: SyncEntity>(_ items: [E], _ path: WritableKeyPath<TabulaDatabase, [E]>, now: Date) throws {
        for item in items {
            let index = database[keyPath: path].firstIndex { $0.id == item.id }
            let stamped = try MutationStamper.stamp(old: index.map { database[keyPath: path][$0] }, new: item, clock: &clock, now: now)
            if let index { database[keyPath: path][index] = stamped } else { database[keyPath: path].append(stamped) }
        }
    }

    private mutating func delete<E: SyncEntity>(_ ids: [E.ID], _ path: WritableKeyPath<TabulaDatabase, [E]>, now: Date) throws {
        for id in ids {
            let index = database[keyPath: path].firstIndex { $0.id == id }!
            database[keyPath: path][index] = try MutationStamper.delete(database[keyPath: path][index], clock: &clock, now: now)
        }
    }

    mutating func run(_ step: Object, isFull: Bool) throws -> [String] {
        let now = moment(step["now"] as! Int)
        guard let answer = step["answer"] as? String else {
            let at = step["at"] as! Int, kind = step["edit"] as! String
            if kind == "restore" {
                let changes = database.overrides.filter { !$0.isDeleted }.map(\.id).sorted { $0.uuidString < $1.uuidString }
                if !changes.isEmpty { try delete([changes[at % changes.count]], \.overrides, now: now) }
            } else {
                let lessons = database.lessons.filter { !$0.isDeleted }.sorted { $0.id.uuidString < $1.id.uuidString }
                guard !lessons.isEmpty else { return ["-"] }
                var lesson = lessons[at % lessons.count]
                switch kind {
                case "note": lesson.notes = "моя нотатка \(at)"
                case "link": lesson.link = step["text"] as? String
                default: break
                }
                if kind == "delete" { try delete([lesson.id], \.lessons, now: now) } else { try write([lesson], \.lessons, now: now) }
            }
            return [String(decoding: try database.encoded(), as: UTF8.self)].map { "D|" + sha($0) }
        }
        let database = database, stored = stored
        var result: RozkladTimetable.Sync?
        let out = read {
            var chosen = selection
            chosen.hiddenGroups = Set(step["hidden"] as? [String] ?? [])
            let server = try RozkladUniversity(address: step["server"] as? String ?? servers[0])
            let range = (step["from"] as? String).map { LocalDateRange(start: LocalDate($0)!, end: LocalDate(step["to"] as! String)!) }
                ?? RozkladRequest.defaultRange(today: RozkladRequest.today(at: now))
            let group = step["group"] as? String ?? selection.groupID
            let request = group == "list" ? RozkladRequest.groupList(server) : try RozkladRequest.lessons(server, groupID: group, range: range)
            let id = SchoolSyncPlanner.timetableID(source: RozkladTimetable.source, scope: servers[0] + "|group:" + selection.groupID)
            let sync = try RozkladTimetable.plan(stored: stored, answer: RozkladLessons(answer: RozkladAnswer(body: Data(answer.utf8))), request: request, selection: chosen,
                                                 now: now, database: database, timetableID: id, confirmed: step["confirmed"] as? Bool ?? false)
            result = sync
            let plan = try compact(tree(sync.plan)), snapshot = try compact(tree(sync.snapshot))
            return [line("Y", sync.today, sync.noLessonsInPeriod), lines(sync.leftOut), "S|" + (isFull ? snapshot : sha(snapshot)), "K|" + (isFull ? plan : sha(plan))]
        }
        guard let result else { return out }
        let plan = result.plan
        try write(plan.timetables, \.timetables, now: now)
        try write(plan.bellSchedules, \.bellSchedules, now: now)
        try write(plan.subjects, \.subjects, now: now)
        try write(plan.lessons, \.lessons, now: now)
        try write(plan.overrides, \.overrides, now: now)
        try delete(plan.deletedOverrides, \.overrides, now: now)
        try delete(plan.deletedLessons, \.lessons, now: now)
        try delete(plan.deletedSubjects, \.subjects, now: now)
        self.stored = result.snapshot
        return out + ["D|" + sha(String(decoding: try self.database.encoded(), as: UTF8.self))]
    }

    static func run(_ steps: [Object], isFull: Bool) throws -> [String] {
        var phone = Phone()
        return try steps.enumerated().flatMap { index, step in ["#|\(index)"] + (try phone.run(step, isFull: isFull)) }
    }
}

private func lines(answer: Data) throws -> [String] {
    let body = RozkladAnswer(body: answer)
    return read { try RozkladGroup.list(answer: body).map { line("G", $0.id, $0.name, $0.department) } } + read { lines(try RozkladLessons(answer: body)) } + read {
        let request = try RozkladRequest.lessons(RozkladUniversity(address: servers[1]), groupID: "-1021", range: LocalDateRange(start: LocalDate("2027-03-17")!, end: LocalDate("2027-04-27")!))
        let sync = try RozkladTimetable.plan(stored: nil, answer: RozkladLessons(answer: body), request: request, selection: selection, now: moment(utc("2027-03-24T10:00")),
                                             database: DatabaseMutation.emptyBase, timetableID: SchoolSyncPlanner.timetableID(source: "x", scope: "y"))
        return [lines(sync.leftOut), "S|" + (try compact(tree(sync.snapshot))), "K|" + sha(try compact(tree(sync.plan)))]
    }
}

// MARK: Fixed inputs

private func export(_ content: String) -> String { #"{"psrozklad_export":{"# + content + "}}" }
private func items(_ rows: String...) -> String { export(#""roz_items":["# + rows.joined(separator: ",") + #"],"code":"0""#) }
private func row(_ more: String, time: String = "08:30-09:50", date: String = "01.04.2027", title: String = "Мова") -> String {
    #"{"object":"КН-21","date":"\#(date)","lesson_number":"1","lesson_time":"\#(time)","title":"\#(title)","type":"Л""# + (more.isEmpty ? "" : "," + more) + "}"
}

/// JSON values no server should send, also ones a strict reader refuses and a lazy one never looks at.
private let scalars = [
    "null", "true", "false", "0", "-0", "7", "-7", "+7", "07", "00", "7.0", "7.5", "-0.0", ".5", "5.", "1e2", "1E+2", "1e-7", "1e", "1e400", "-1e400", "1e20", "0.1", "1.2.3", "--1", "1-2", "9223372036854775807", "9223372036854775808",
    "12345678901234567890", "123456789012345678901234567890", "NaN", "Infinity", "nul", "True", "'x'", "x", "[]", "{}", "[1]", "{\"a\":1}", "\"\"", "\" \"", "\"7\"", "\" 7 \"", "\"+7\"", "\"\\u0037\"", "\"\\x\"", "\"\\'\"", "\"a\\ b\"",
    "\"\\u12\"", "\"\\uZZZZ\"", "\"\\u12\\\"\"", "\"\\u\"", "\"\\\"", "\"\\u003\"", "0x10", "1e+", "-", "1-", "7e", "00.5", "1.e2", "-a", "\"\\uD800\"", "\"\\uDC00\"", "\"\\uD83D\\uDE00\"", "\"\\uD83D\\u0041\"", "\"\\u0000\"", "\"\\n\"", "\"\\u00a07\\u00a0\"", "\"٧\"", "\"7\u{301}\"", "\"\u{7F}\"", "\"\u{2028}\"", "\"y\u{FEFF}x\"", "\"a\u{301}\"", "\"а\\u0301\"",
]

private let replacements = [
    "", "Увага! Заняття відмінено!", "ВІДМІНЕНО", "скасовано", "Скасовано!", "відмінено\u{301}", "в\u{301}ідмінено", "відміненo", "Увага! Заміна! Тестовий В.М. замість: Зразкова О.П.", "Заміна!замість", "Заміна! замість: X", "Заміна! X", "замість Заміна! X",
    "замість Y Заміна! X замість Z", "Заміна!\u{301} X замість", "Заміна! X замість\u{301}", "ЗАМІНА! X замість Y", "Увага! Заняття перенесено у іншу аудиторію 204!", "аудиторію", "аудиторію !! ", "аудиторію ! a ! b !", "аудиторію\u{301} 7", "аудиторію 1 аудиторію 2!",
    "аудиторію \u{00A0}7\u{00A0}!", "Заміна! X замість Y аудиторію 9! відмінено", "Заміна\u{AD}! X замість Y", "відмі\u{AD}нено",
]

private func answers() throws -> [String] {
    let whole = String(decoding: try Data(contentsOf: folder.appending(path: "lessons.json")), as: UTF8.self)
    var out: [String] = [
        "", " ", "{", "{}", "null", "[]", "x", "\u{FEFF}", "\u{FEFF}{}", "\u{FEFF}\u{FEFF}" + items(row("")), " \n\t" + items(row("")), "\u{A0}" + items(row("")), "{\u{301}}", " \u{301}{}", "<html><body>ПС-Розклад</body></html>", items(row("")) + "x", items(row("")) + "\n ", items(row("")) + "\0",
        #"{"other":{}}"#, #"{"psrozklad_export":null}"#, #"{"psrozklad_export":"x"}"#, #"{"psrozklad_export":[]}"#, #"{"psrozklad_export":{}}"#, #"{"psrozklad_export":{},"psrozklad_export":{"roz_items":[],"code":"0"}}"#, #"{"PSROZKLAD_EXPORT":{"roz_items":[],"code":"0"}}"#,
        #"{"a":{"b":[1,{"c":"\u0041"}]},"psrozklad_export":{"roz_items":[],"code":"0"}}"#, #"{"psrozklad_export":{"roz_items":[],"code":"0"},}"#, #"{"psrozklad_export":{"roz_items":[],"code":"0",}}"#, #"{"psrozklad_export":{"roz_items":[,],"code":"0"}}"#, #"{"psrozklad_export":{"roz_items":[]"code":"0"}}"#,
        #"{psrozklad_export:{"roz_items":[],"code":"0"}}"#, #"{"psrozklad_export":{"roz_items":[],"code":"0"}/**/}"#, #"{"psrozklad\u005fexport":{"roz_items":[],"code":"0"}}"#, #"{"a\x":1,"psrozklad_export":{"roz_items":[],"code":"0"}}"#, #"{"\ud800":1,"psrozklad_export":{"roz_items":[],"code":"0"}}"#,
        // Codes and error objects.
        export(#""roz_items":[]"#), export(#""code":"0""#), export(#""departments":null,"roz_items":null,"code":"0""#), export(#""error":null,"roz_items":[]"#), export(#""error":{},"roz_items":[]"#), export(#""error":"x","roz_items":[],"code":"0""#), export(#""error":[],"roz_items":[],"code":"0""#),
        export(#""error":{"errorcode":"-8"}"#), export(#""error":{"errorcode":-4}"#), export(#""error":{"errorcode":"0"},"roz_items":[]"#), export(#""error":{"errorcode":"-90"},"code":"0","roz_items":[]"#), export(#""error":{"errorcode":"-90"},"code":null"#), export(#""error":{"errorcode":"-90"},"code":{}"#),
        export(#""code":"-4","roz_items":"broken""#), export(#""code":"-4","roz_items":[{"date":"01.04.2027"}]"#),
        // Shapes of the lists.
        export(#""roz_items":{},"code":"0""#), export(#""roz_items":"x","code":"0""#), export(#""roz_items":01,"code":"0""#), export(#""roz_items":[1,2],"code":"0""#), export(#""roz_items":[null],"code":"0""#), export(#""roz_items":[[]],"code":"0""#), export(#""roz_items":[{}],"code":"0""#),
        export(#""departments":{},"code":"0""#), export(#""departments":01,"code":"0""#), export(#""departments":[null],"code":"0""#), export(#""departments":[1],"code":"0""#), export(#""departments":[{"name":"Ф"}],"code":"0""#), export(#""departments":[{"name":"Ф","objects":null}],"code":"0""#),
        export(#""departments":[{"name":"Ф","objects":{}}],"code":"0""#), export(#""departments":[{"name":"Ф","objects":[null]}],"code":"0""#), export(#""departments":[{"objects":[{"name":"А","ID":"-1"},{"name":"","ID":"-2"},{"name":"Б","ID":"x"},{"name":"В","ID":" 7 "},{"name":"Г"},{"ID":"-3"},{"name":" Д  \n Е ","ID":-4,"id":9}]}],"code":"0""#),
        export(#""departments":[{"name":"Ф","objects":[{"name":"А","ID":"-1"}]},{"name":{"x":1},"objects":[{"name":5,"ID":"2"},{"name":true,"ID":2.0},{"name":1e20,"ID":1e2},{"name":1.5,"ID":1e-2},{"name":"А","ID":"-1"}]}],"roz_items":[],"code":"0""#),
        // Rows of two groups, spellings of one group's name.
        items(#"{"object":"КН-21","date":"01.04.2027"}"#, #"{"object":"КН-22","date":"01.04.2027"}"#), items(#"{"object":"КН-21","date":"01.04.2027"}"#, #"{"object":"КН-22","date":"x"}"#), items(#"{"object":"Й-1","date":"01.04.2027"}"#, "{\"object\":\"И\u{306}-1\",\"date\":\"01.04.2027\"}"), items(#"{"object":"КН-21 ","date":"01.04.2027"}"#, #"{"object":" КН-21","date":"01.04.2027"}"#),
        items(#"{"object":"кн-21","date":"01.04.2027","title":"a","lesson_time":"08:00-09:00"}"#), items(#"{"object":"KH-21","date":"01.04.2027","title":"a","lesson_time":"08:00-09:00"}"#), items(#"{"object":"","date":"01.04.2027","title":"a","lesson_time":"08:00-09:00"}"#),
        // Nesting: the limit is 64.
        export(#""x":"# + String(repeating: "[", count: 62) + String(repeating: "]", count: 62) + #","roz_items":[],"code":"0""#), export(#""x":"# + String(repeating: "[", count: 63) + String(repeating: "]", count: 63) + #","roz_items":[],"code":"0""#), export(#""x":"# + String(repeating: "[", count: 5_000) + #","code":"0""#),
        items(row(#""teacher":"А","teachers_add":"Б""#)), items(row(#""teacher":" ","teachers_add":"Б""#)), items(row(#""teacher":"А","teachers_add":"Б","room":"1","half":" ","group":"","reservation":"Р""#, title: "")), items(row(#""reservation":"Р""#, title: " ")), items(row("", title: "")),
        items(row(#""teacher":"\#(String(repeating: "Я", count: 90))","teachers_add":"\#(String(repeating: "Ї", count: 90))","link":"https://x.example/\#(String(repeating: "a", count: 482))""#, title: String(repeating: "Довга назва ", count: 30))),
        items(row(#""link":"https://x.example/\#(String(repeating: "a", count: 483))""#, title: "👩‍🏫" + String(repeating: "е\u{301}", count: 110))),
        // Borrowed times, counters, spellings of one subject.
        items(row(#""group":"а""#), row(#""group":"б""#, time: "00:00-00:00"), row(#""group":"в""#, time: "23:00-01:00"), row(#""group":"г","half":"1 півпара""#, time: ""), row(#""group":"ґ""#, time: "-"), row(#""group":"д""#, time: "00:00-00:00", date: "02.04.2027")),
        items(row(#""group":"а""#), row(#""group":"б""#, time: "08:31-09:50"), row(#""group":"в""#, time: "00:00-00:00"), row(#""group":"г""#)), items(row(#""half":"1 півпара""#), row("", time: "0:0-0:0")),
        items(row(#""teacher":"А""#), row(#""teacher":"Б""#), row(#""teacher":"В","replacement":"відмінено""#), row("", title: "мова"), row("", title: "МОВА"), row("", title: "Йога"), row("", title: "И\u{306}ога"), row("", title: "й\u{301}ога"), row("", title: "Мова#2")),
        items(row("", title: "a|b"), row(#""group":"b""#, title: "a"), row("", title: "Ґава"), row("", title: "Гава"), row("", title: "Ёлка"), row("", title: "Елка"), row("", title: "Їжак"), row("", title: "Іжак"), row("", title: "ß"), row("", title: "SS"), row("", title: "ﬁ")),
        String(whole.prefix(3_000)), whole.replacingOccurrences(of: "\" : \"", with: "\":\""), whole.replacingOccurrences(of: "КН-21", with: "КН\u{2011}21"), whole.replacingOccurrences(of: "\n", with: "\r\n"),
    ]
    for value in scalars {
        out.append(export(#""roz_items":[{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":\#(value)}],"code":"0""#))
        out.append(export(#""roz_items":[{"object":\#(value),"date":"01.04.2027","lesson_number":\#(value),"lesson_time":"08:30-09:50","title":"М","comment":\#(value)}],"code":"0""#))
        out.append(export(#""roz_items":[{"date":\#(value)}],"code":\#(value),"x":{"y":[\#(value)]}"#))
        out.append(export(#""departments":[{"name":\#(value),"objects":[{"name":\#(value),"ID":"-1"},{"name":"А","ID":\#(value)}]}],"code":"0""#))
        out.append(export(#""departments":\#(value),"roz_items":\#(value),"code":"0""#))
    }
    for code in ["0", "00", "-0", "+0", " 0 ", "-1", "-2", "-3", "-4", "-5", "-6", "-7", "-8", "-9", "-60", "-70", "-80", "-90", "-100", "-200", "1", "-1000", "-1001", "1000", "1001", "x", "", "1e0", "-4.0", "٠", "9223372036854775808", "-00000000000000000000000090", "0\u{301}", "\u{A0}0"] {
        out.append(export(#""roz_items":[],"departments":[{"name":"Ф","objects":[{"name":"А","ID":"1"}]}],"code":"\#(code)""#))
    }
    for replacement in replacements { out.append(items(row(#""teacher":"Зразкова О.П.","room":"101","replacement":"\#(replacement)""#))) }
    for link in links.filter({ !$0.contains("\"") && !$0.contains("\\") && !$0.unicodeScalars.contains { $0.value < 32 } }) { out.append(items(row(#""link":"\#(link)""#))) }
    return out
}

private let links = [
    "https://meet.example/j/123?pwd=invented", " https://meet.example/a ", "\u{A0}https://meet.example/a", "HTTPS://Meet.Example/A", "hTTps://a", "https://a/", "https://a?b", "https://a#b", "https://a:1", "https://a:12345/", "https://a:99999/", "https://a:123456/", "https://a:/", "https://a:0/", "https://a:8x/", "https://a:+8/",
    "https://a:1:2/", "https://a:٨/", "https://-a/", "https://a-/", "https://a-b/", "https://a--b/", "https://a.-b/", "https://a./", "https://.a/", "https://a..b/", "https://./", "https://a_b/", "https://a@b/", "https://a%40b/", "https://a%2eb/", "https://a/%40@%2e", "https://a/b@c", "https://a\\b", "https://a/b\\c", "https:\\\\a", "https:/a",
    "https:///a", "https://", "https:/", "https", "", "http://a/", "ftp://a/", "javascript:alert(1)", "//a/b", "a.b/c", "https://пример.укр/", "https://xn--e1afmkfd.xn--j1amh/", "https://a/é", "https://a/ b", "https://a/b c", "https://a/b\n", "https://a/\u{7F}", "https://a/~!$&'()*+,;=:@[]{}|^`<>\"", "https://[::1]", "https://[::1]:443/", "https://[::1]:/",
    "https://[::1]:123456/", "https://[::1]x/", "https://[::1", "https://[::1/]", "https://::1]/", "https://[]/", "https://[:]/", "https://[::]/", "https://[1.2.3.4]/", "https://[::FFFF:1.2.3.4]/", "https://[g::1]/", "https://[::1%25eth0]/", "https://[[::1]]/", "https://[::1]]/", "https://a[::1]/", "https://[" + String(repeating: "1:", count: 22) + "1]/",
    "https://[" + String(repeating: "1:", count: 22) + "11]/", "https://" + String(repeating: "a", count: 253), "https://" + String(repeating: "a", count: 254), "https://a/" + String(repeating: "b", count: 490), "https://a/" + String(repeating: "b", count: 491), "https://a?" + String(repeating: "https://b/", count: 10), "https://1.2.3.4/", "https://localhost/", "https://a\u{301}/", "https:/\u{301}/a", "https://a/\u{301}", "https://İ/",
]

private let groupIDs = ["", "-", "0", "7", "-3722", "-123456789012", "-1234567890123", "123456789012", "1234567890123", "--1", "+1", "1-", " 1", "1 ", "1\n", "12a", "1.0", "0x10", "-1021&req_type=obj_list", "-1021#", "%26", "1%26x=1", "١٢٣", "１", "1\u{301}", "-\u{301}1", "\u{2212}1", "-0", "000000000000"]

private let moreAddresses = [
    "dekanat.example", "https://dekanat.example/cgi-bin/timetable_export.cgi?req_type=obj_list", "https://dekanat.example/cgi-bin/timetable.cgi?n=700#x", "dekanat.example:1443/cgi-bin/", "https://dekanat.example:443/", "http://dekanat.example/cgi-bin/timetable_export.cgi", "https://rozklad.local/", "https://10.0.0.5/", "https://127.0.0.1:8080/",
    "https://декана т.example/", "https://деканат.укр/", "https://dekanat.example/\u{202e}", "https://x.home.arpa/", "dekanat.example\nHost: evil.example", "https://dekanat.example:70000/", "https://dekanat.example:443443443443443443443443/", "https://dekanat.example:0443", "dekanat.example?x=https://evil.example/",
]

/// "~" stands for the query of the request.
private let moreLocations = [
    "/cgi-bin/timetable_export.cgi?~", "timetable_export.cgi?~", "?~", "./timetable_export.cgi?~", "../cgi-bin/timetable_export.cgi?~", "/cgi-bin/../cgi-bin/timetable_export.cgi?~", "/cgi-bin//timetable_export.cgi?~", "/CGI-BIN/timetable_export.cgi?~", "/cgi-bin/timetable_export.cgi/?~", "/cgi-bin/timetable%5Fexport.cgi?~", "/cgi-bin/timetable_export.cgi",
    "/cgi-bin/timetable_export.cgi?", "/cgi-bin/timetable_export.cgi?~#", "/cgi-bin/timetable_export.cgi?~#x", "/cgi-bin/timetable_export.cgi?~&", "/cgi-bin/timetable_export.cgi?&~", "/cgi-bin/timetable_export.cgi?~&a", "/cgi-bin/timetable_export.cgi?~&req_mode=group", "/cgi-bin/timetable_export.cgi?REQ_MODE=group&~", "/cgi-bin/timetable_export.cgi?x=1&~", "/login?~", "/",
    "//dekanat.example/cgi-bin/timetable_export.cgi?~", "//rozklad.example:1443/cgi-bin/timetable_export.cgi?~", "https://dekanat.example/cgi-bin/timetable_export.cgi?~", "https://DEKANAT.example:443/cgi-bin/timetable_export.cgi?~", "https://dekanat.example:/cgi-bin/timetable_export.cgi?~", "https://dekanat.example:1443/cgi-bin/timetable_export.cgi?~",
    "https://rozklad.example:1443/cgi-bin/timetable_export.cgi?~", "https://rozklad.example/cgi-bin/timetable_export.cgi?~", "https://185.12.34.56/cgi-bin/timetable_export.cgi?~", "http://dekanat.example/cgi-bin/timetable_export.cgi?~", "HTTP://dekanat.example/", "https://u@dekanat.example/cgi-bin/timetable_export.cgi?~", "https://@dekanat.example/cgi-bin/timetable_export.cgi?~",
    "https://dekanat.example.evil.example/cgi-bin/timetable_export.cgi?~", "https://other.example/cgi-bin/timetable_export.cgi?~", "https://dekanat.example:99999999999999999999/cgi-bin/timetable_export.cgi?~", "https:/cgi-bin/timetable_export.cgi?~", "https:timetable_export.cgi?~", " /cgi-bin/timetable_export.cgi?~", "/cgi-bin/timetable_export.cgi?~ ", "/cgi-bin/timetable_export.cgi?~\n",
]

/// Queries that are, and are not, the request's.
private func queries(_ query: String) -> [String] {
    let parts = query.split(separator: "&").map(String.init)
    return [parts.reversed().joined(separator: "&"), parts.sorted().joined(separator: "&"), query.replacingOccurrences(of: "-1021", with: "-1022"), query.replacingOccurrences(of: "-1021", with: "%2D1021"), query.replacingOccurrences(of: "-1021", with: "-1021%00"),
            query.replacingOccurrences(of: "-1021", with: "+1021"), query.replacingOccurrences(of: "OBJ_ID", with: "OBJ%5fID"), query.replacingOccurrences(of: "OBJ_ID=", with: "OBJ_ID%3D"), query.replacingOccurrences(of: "OBJ_ID=", with: "OBJ_ID=="), query.replacingOccurrences(of: "&", with: "&&"),
            query.replacingOccurrences(of: "&", with: ";"), query.replacingOccurrences(of: "&ros_text=separated", with: ""), query.replacingOccurrences(of: "2027", with: "2026"), query.replacingOccurrences(of: "=json", with: "=%6Ason"), query.replacingOccurrences(of: "=json", with: "=json%zz"), query.replacingOccurrences(of: "=json", with: "=%ff"),
            query.replacingOccurrences(of: "=json", with: "=json%ff"), query.uppercased(), query + "?", query + "/", "x?" + query, query.replacingOccurrences(of: "UTF8", with: "UTF8\u{301}")]
}

private func fixedPlans() throws -> [[Object]] {
    let whole = String(decoding: try Data(contentsOf: folder.appending(path: "lessons.json")), as: UTF8.self)
    let nothing = String(decoding: try Data(contentsOf: folder.appending(path: "nothing-found.json")), as: UTF8.self)
    func refresh(_ now: String, _ answer: String, _ more: Object = [:]) -> Object { ["now": utc(now), "answer": answer].merging(more) { $1 } }
    func edit(_ now: String, _ kind: String, _ at: Int, _ text: String? = nil) -> Object {
        var step: Object = ["now": utc(now), "edit": kind, "at": at]
        step["text"] = text
        return step
    }
    func lesson(_ date: String, _ link: String? = nil, room: String = "1", more: String = "", title: String = "Мова") -> String {
        row(#""room":"\#(room)""# + (link.map { #","link":"\#($0)""# } ?? "") + more, date: date, title: title)
    }
    let connect = refresh("2027-03-24T10:00", whole)
    var plans: [[Object]] = []
    // The fixture again at many moments: both sides of Kyiv's midnight, the clock change, days later, the holidays.
    for now in ["2027-03-24T21:59", "2027-03-24T22:00", "2027-03-26T22:01", "2027-03-27T21:59", "2027-03-27T22:00", "2027-03-28T00:59", "2027-03-28T01:00", "2027-03-28T20:59", "2027-03-28T21:00", "2027-03-29T20:59", "2027-03-29T21:01", "2027-04-01T00:00", "2027-05-01T12:00"] {
        plans.append([connect, refresh(now, whole), refresh(now, whole.replacingOccurrences(of: "ауд. 101", with: "ауд. 305")), refresh(now, nothing), refresh(now, nothing, ["confirmed": true]), refresh(now, whole, ["confirmed": true])])
    }
    for (zone, days) in [("winter", ["30.10.2027", "31.10.2027", "01.11.2027", "02.11.2027"]), ("year", ["30.12.2027", "31.12.2027", "01.01.2028", "03.01.2028"]), ("summer", ["27.03.2027", "28.03.2027", "29.03.2027", "30.03.2027"])] {
        let start = zone == "winter" ? "2027-10-25T07:00" : zone == "year" ? "2027-12-27T07:00" : "2027-03-22T07:00"
        let moments = zone == "winter" ? ["2027-10-30T20:59", "2027-10-30T21:00", "2027-10-31T00:30", "2027-10-31T01:30", "2027-10-31T21:59", "2027-10-31T22:00"]
            : zone == "year" ? ["2027-12-31T21:59", "2027-12-31T22:00", "2028-01-01T22:30"] : ["2027-03-27T21:59", "2027-03-27T22:00", "2027-03-28T20:59", "2027-03-28T21:00"]
        func answer(_ room: String) -> String { items(days.map { lesson($0, room: room) }.joined(separator: ",") + "," + row("", time: "03:30-04:30", date: days[1], title: "Ніч")) }
        plans.append([refresh(start, answer("0"))] + moments.enumerated().map { refresh($0.element, answer("\($0.offset + 1)")) })
    }
    // Links: valid, changed, invalid, gone, the student's own.
    let meet = "https://meet.example/j/1", other = "https://meet.example/j/2", mine = "https://mine.example/room"
    func linked(_ first: String?, _ second: String?) -> String { items(lesson("01.04.2027", first), lesson("02.04.2027", second, title: "Йога")) }
    for more in [[], [edit("2027-03-25T07:00", "link", 0, mine), edit("2027-03-25T07:00", "link", 1, mine)], [edit("2027-03-25T07:00", "link", 0), edit("2027-03-25T07:00", "link", 1)], [edit("2027-03-25T07:00", "link", 0, "javascript:alert(1)")]] as [[Object]] {
        for answers in [[linked(meet, nil), linked(other, meet), linked(nil, meet), linked("http://meet.example/", "https://a%40b/"), linked(meet, other)], [linked("https://u@meet.example/", meet), linked("javascript:x", nil), linked(meet, "https://[::1]/"), linked(meet, "")]] {
            plans.append([refresh("2027-03-24T10:00", answers[0])] + more + answers.dropFirst().enumerated().map { refresh("2027-03-2\($0.offset + 6)T07:00", $0.element) })
        }
    }
    // The user's notes and deletions, cancelled and moved lessons, a removed cancellation, hidden groups, other ranges.
    let edits = (0..<11).map { edit("2027-03-24T11:00", "note", $0) }
    plans.append([connect] + edits + [refresh("2027-03-25T07:00", whole.replacingOccurrences(of: "29.03.2027", with: "31.03.2027")), refresh("2027-03-25T08:00", whole.replacingOccurrences(of: "29.03.2027", with: "31.03.2027"), ["confirmed": true]), refresh("2027-03-26T08:00", whole, ["confirmed": true])])
    plans.append([connect] + edits + [refresh("2027-03-25T07:00", whole.replacingOccurrences(of: "\"lesson_number\" : \"3\"", with: "\"lesson_number\" : \"5\"")), refresh("2027-03-27T07:00", whole)])
    plans.append([connect] + [edit("2027-03-24T11:00", "delete", 2), edit("2027-03-24T11:00", "delete", 5), edit("2027-03-24T11:00", "restore", 0)] + ["2027-03-25T07:00", "2027-03-29T07:00", "2027-03-30T07:00"].map { refresh($0, whole) })
    plans.append([connect, edit("2027-03-27T07:00", "restore", 0), refresh("2027-03-29T07:00", whole), refresh("2027-04-01T07:00", whole)])
    plans.append([connect, refresh("2027-03-24T12:00", whole, ["hidden": ["підгр. 2"]]), refresh("2027-03-24T13:00", whole, ["hidden": ["підгр. 1", "Збірна група КН-21, КН-22"]]), refresh("2027-03-24T14:00", whole)])
    plans.append([connect, refresh("2027-03-24T12:00", whole, ["from": "2027-03-22", "to": "2027-03-28"]), refresh("2027-03-24T13:00", nothing, ["from": "2027-03-29", "to": "2027-04-04"]), refresh("2027-03-24T13:00", nothing, ["from": "2027-04-05", "to": "2027-04-11"]),
                  refresh("2027-03-24T13:00", whole, ["from": "2027-03-01", "to": "2027-12-31"]), refresh("2027-03-24T13:00", whole, ["from": "2027-04-27", "to": "2027-03-01", "confirmed": true])])
    // Refused: another group's or server's request, the group list's, a renamed group. Nothing changes.
    plans.append([connect, refresh("2027-03-25T07:00", whole, ["group": "-1022"]), refresh("2027-03-25T07:00", whole, ["server": "rozklad.example"]), refresh("2027-03-25T07:00", whole, ["group": "list"]), refresh("2027-03-25T07:00", whole, ["group": "x"]), refresh("2027-03-25T07:00", whole.replacingOccurrences(of: "КН-21", with: "КН-31")), refresh("2027-03-25T07:00", whole)])
    plans.append([refresh("2027-03-24T10:00", whole, ["group": "-1022"]), refresh("2027-03-24T10:00", nothing), refresh("2027-03-24T10:00", nothing, ["confirmed": true]), refresh("2027-03-24T10:00", whole), refresh("2027-04-10T10:00", nothing), refresh("2027-04-10T10:00", items(lesson("05.04.2027"))), refresh("2027-04-10T10:00", items(lesson("10.04.2027"))), refresh("2027-04-12T10:00", items(lesson("21.04.2027", meet)))])
    return plans
}

// MARK: Random answers

private struct RowMaker {
    var rng: SplitMix
    mutating func int(_ count: Int) -> Int { Int(rng.next() % UInt64(count)) }
    mutating func chance(_ n: Int) -> Bool { int(n) == 0 }
    mutating func pick<T>(_ items: [T]) -> T { items[int(items.count)] }

    /// One form of the accent for a whole scenario: the two apps tell the forms apart differently (PORTING, "Core strings").
    var yoga = "Йога"

    static let times = ["08:30-09:50", "10:00-11:20", "11:40-13:00", "13:30-14:50"]

    struct Row { var day: Int, number: Int, time: String, half: String, teacher: String, room: String, group: String, title: String, type: String, replacement: String, link: String }

    mutating func row() -> Row {
        let number = int(4)
        return Row(day: int(21), number: number + 1, time: chance(6) ? pick(["00:00-00:00", "", "23:00-01:00", "8:0-9:5"]) : Self.times[number], half: chance(8) ? pick(["1 півпара", "2 півпара"]) : "", teacher: pick(["Зразкова О.П.", "Тестовий В.М.", ""]),
                   room: pick(["101", "ауд. 7", ""]), group: pick(["", "", "", "підгр. 1", "підгр. 2", "Підгр. 2", "підгр. 10"]), title: pick(["Вища математика", "вища математика", "Мова", yoga, "Програмування", ""]), type: pick(["Л", "Лаб", "ПрС", "Екз", "сем.", ""]),
                   replacement: chance(8) ? pick(replacements) : "", link: chance(3) ? pick(["https://meet.example/1", "https://meet.example/2", "http://meet.example/", "https://a%40b/", "https://MEET.example:8443/x"]) : "")
    }

    /// The server's rows with some of them changed.
    mutating func changed(_ rows: [Row]) -> [Row] {
        var rows = rows.filter { _ in !chance(9) }
        for index in rows.indices where chance(4) {
            let new = row()
            switch int(6) {
            case 0: rows[index].room = new.room
            case 1: rows[index].link = new.link
            case 2: rows[index].day = new.day
            case 3: rows[index].replacement = new.replacement
            case 4: rows[index].teacher = new.teacher
            default: rows[index].time = new.time
            }
        }
        return rows + (0..<int(3)).map { _ in row() }
    }

    func json(_ rows: [Row], start: LocalDate) -> String {
        items(rows.map { row in
            let day = start.adding(days: row.day)
            return String(format: "{\"object\":\"КН-21\",\"date\":\"%02d.%02d.%04d\"", day.day, day.month, day.year) + ",\"lesson_number\":\"\(row.number)\",\"lesson_time\":\"\(row.time)\",\"half\":\"\(row.half)\",\"teacher\":\"\(row.teacher)\",\"room\":\"\(row.room)\",\"group\":\"\(row.group)\",\"title\":\"\(row.title)\""
                + ",\"type\":\"\(row.type)\",\"replacement\":\"\(row.replacement)\",\"link\":\"\(row.link)\"}"
        }.joined(separator: ","))
    }

    mutating func steps() -> [Object] {
        yoga = pick(["Йога", "И\u{306}ога"])
        let start = pick(["2027-02-08", "2027-03-15", "2027-10-18", "2027-12-20"].map { LocalDate($0)! })
        var rows = (0..<(4 + int(12))).map { _ in row() }, minute = int(3 * 24 * 60), steps: [Object] = []
        for _ in 0..<(3 + int(4)) {
            let now = Int(CalendarContext(timeZone: RozkladRequest.timeZone, firstWeekday: .monday).startOfDay(start).timeIntervalSince1970 + Double(minute * 60)) * 1000
            var step: Object = ["now": now, "answer": json(rows, start: start)]
            if chance(3) { step["confirmed"] = true }
            if chance(6) { step["hidden"] = [pick(["підгр. 1", "підгр. 2"])] }
            if chance(6) { step["from"] = start.adding(days: int(14)).isoString; step["to"] = start.adding(days: 14 + int(10)).isoString }
            steps.append(step)
            for _ in 0..<int(3) {
                var edit: Object = ["now": now + 60_000, "edit": pick(["note", "link", "delete", "restore"]), "at": int(20)]
                if chance(2) { edit["text"] = "https://mine.example/room" }
                steps.append(edit)
            }
            rows = changed(rows)
            minute += pick([30, 24 * 60, 24 * 60 - 1, 3 * 24 * 60, 9 * 24 * 60])
        }
        return steps
    }

    /// An answer in one of the two encodings with random damage.
    mutating func damaged() -> Data {
        let start = LocalDate("2027-03-20")!, text = json((0..<(1 + int(4))).map { _ in row() }, start: start)
        var bytes = Array(text.utf8)
        if chance(3) {
            let table = Dictionary(RozkladAnswer.windows1251(Array(0...255)).unicodeScalars.enumerated().map { ($0.element, UInt8($0.offset)) }, uniquingKeysWith: { first, _ in first })
            bytes = text.unicodeScalars.compactMap { table[$0] }
        }
        for _ in 0..<(1 + int(3)) {
            let index = int(bytes.count)
            switch int(4) {
            case 0: bytes[index] = UInt8(int(256))
            case 1: bytes.remove(at: index)
            case 2: bytes.insert(contentsOf: Array(pick(["\"", "\\", "{", "}", ",", ":", "[", "\u{301}", "\n", "0", "-", "\\u0301", "null"]).utf8), at: index)
            default: bytes.swapAt(index, int(bytes.count))
            }
        }
        return Data(bytes)
    }
}

/// A longer file (`isFull`) has the plans of the random steps whole, to see what differs.
func writeRozklad(to file: URL, count: Int = 120, seed: UInt64 = 1, isFull: Bool = false) throws {
    var sections: [String: [String]] = [:]
    sections["table|"] = RozkladAnswer.windows1251(Array(0...255)).unicodeScalars.enumerated().map { line("B", $0.offset, Int($0.element.value)) }
    for address in addresses + moreAddresses {
        sections["address|" + address] = read { ["K|" + (try RozkladUniversity(address: address).key), "J|" + (try compact(tree(RozkladUniversity(address: address))))] }
    }
    let range = LocalDateRange(start: LocalDate("2027-03-17")!, end: LocalDate("2027-04-27")!)
    for base in servers {
        let server = try RozkladUniversity(address: base), request = try RozkladRequest.lessons(server, groupID: "-1021", range: range), query = request.url.absoluteString.split(separator: "?")[1]
        func full(_ text: String) -> String { text.replacingOccurrences(of: "~", with: query) }
        let export = "https://" + server.key + RozkladUniversity.exportPath
        var all: Set<String> = Set(targets(export) + others)
        all.formUnion(moreLocations.filter { $0.lowercased().hasPrefix("http") }.map(full))
        all.formUnion(queries(String(query)).map { export + "?" + $0 })
        all.formUnion([export, request.url.absoluteString])
        for target in all { sections["owns|\(base)|\(target)"] = [URL(string: target).map { (server.owns($0) ? "1" : "0") + (request.following($0) != nil ? "1" : "0") } ?? "00"] }
        func outcome(_ status: Int, _ location: String) {
            sections["outcome|\(base)|\(status)|\(location)"] = switch request.outcome(status: status, location: location == "-" ? nil : full(location)) {
            case .answer: ["A"]
            case .redirect(let url): [line("R", url.absoluteString, request.following(url)?.url.absoluteString)]
            case .failure(let error): ["E|" + error.rawValue]
            }
        }
        for location in locations.filter({ !$0.contains("~") }) + moreLocations + queries(String(query)).map({ "?" + $0 }) { outcome(302, location) }
        for status in [0, 100, 199, 200, 204, 299, 300, 304, 399, 400, 401, 403, 404, 405, 408, 410, 418, 429, 499, 500, 503, 599, 600, -1] { outcome(status, "-") }
    }
    let server = try RozkladUniversity(address: servers[1])
    func described(_ request: RozkladRequest) -> String {
        line("Q", request.url.absoluteString, request.description, request.headers.map { $0.key + "=" + $0.value }, server.owns(request.url), request.range?.start, request.range?.end, request.groupID)
    }
    for id in groupIDs { sections["group|" + id] = [RozkladRequest.isGroupID(id) ? "1" : "0"] + read { [described(try RozkladRequest.lessons(server, groupID: id, range: range))] } }
    sections["range||"] = [described(.groupList(server))]
    for (from, to) in [("2027-03-17", "2027-04-27"), ("2027-03-17", "2027-04-28"), ("2027-03-17", "2027-03-17"), ("2027-03-17", "2027-03-16"), ("2027-12-23", "2028-12-31"), ("2028-02-01", "2028-03-31"), ("0001-01-01", "0001-01-02"), ("9999-12-30", "9999-12-31")] {
        sections["range|\(from)|\(to)"] = read { [described(try RozkladRequest.lessons(server, groupID: "7", range: LocalDateRange(start: LocalDate(from)!, end: LocalDate(to)!)))] }
    }
    for now in ["2027-03-27T21:59", "2027-03-27T22:00", "2027-03-28T01:00", "2027-03-28T20:59", "2027-03-28T21:00", "2027-10-30T20:59", "2027-10-30T21:00", "2027-10-31T21:59", "2027-10-31T22:00", "2027-12-31T21:59", "2027-12-31T22:00", "2028-02-28T22:00", "1970-01-01T00:00", "2100-06-30T21:00"].map(utc) {
        let today = RozkladRequest.today(at: moment(now)), range = RozkladRequest.defaultRange(today: today)
        sections["today|\(now)"] = [line("T", today, range.start, range.end)]
    }
    for stored in [#"{"host":"dekanat.example"}"#, #"{"host":"dekanat.example","port":null}"#, #"{"host":"dekanat.example","port":1443}"#, #"{"host":"dekanat.example","port":443}"#, #"{"host":"dekanat.example","port":0}"#, #"{"host":"dekanat.example","port":-5}"#, #"{"host":"dekanat.example","port":70000}"#, #"{"host":"dekanat.example","port":"1"}"#,
                   #"{"host":"dekanat.example","port":9223372036854775807}"#, #"{"host":"Dekanat.example"}"#, #"{"host":"localhost"}"#, #"{"host":"10.1.2.3"}"#, #"{"host":" dekanat.example"}"#, #"{"host":"dekanat.example/x"}"#, #"{"host":"dekanat.example?x"}"#, #"{"host":"u@dekanat.example"}"#, #"{"host":"dekanat.example:1443"}"#, #"{"host":"x://dekanat.example"}"#,
                   #"{"host":""}"#, #"{"host":1}"#, #"{"port":1443}"#, "{}", "[]"] {
        sections["university|" + stored] = read { ["J|" + (try compact(tree(JSONDecoder().decode(RozkladUniversity.self, from: Data(stored.utf8)))))] }
    }
    for stored in [#"{"groupID":"-1021","groupName":"КН-21"}"#, #"{"groupID":"-1021","groupName":"КН-21","hiddenGroups":null}"#, #"{"groupID":"-1021","groupName":"КН-21","hiddenGroups":["б","а","а"]}"#, #"{"groupID":"-1021","groupName":"КН-21","hiddenGroups":[1]}"#, #"{"groupID":"-1021","groupName":"КН-21","hiddenGroups":{}}"#,
                   #"{"groupID":"-1021&OBJ_ID=1","groupName":"КН-21"}"#, #"{"groupID":"","groupName":"КН-21"}"#, #"{"groupID":"-1021","groupName":""}"#, #"{"groupID":"-1021","groupName":" КН-21"}"#, #"{"groupID":"-1021","groupName":"КН  21"}"#, #"{"groupID":"-1021","groupName":"К\u202eН"}"#, "{\"groupID\":\"-1021\",\"groupName\":\"И\u{306}-1\"}",
                   #"{"groupID":"1234567890123","groupName":"КН-21"}"#, #"{"groupID":-1021,"groupName":"КН-21"}"#, #"{"groupName":"КН-21"}"#, #"{"groupID":"1"}"#, "{}", "[]", "{\"groupID\":\"1\",\"groupName\":\"\(String(repeating: "а", count: 100))\"}", "{\"groupID\":\"1\",\"groupName\":\"\(String(repeating: "а", count: 101))\"}",
                   "{\"groupID\":\"1\",\"groupName\":\"а\",\"hiddenGroups\":[\((0..<500).map { "\"\($0)\"" }.joined(separator: ","))]}", "{\"groupID\":\"1\",\"groupName\":\"а\",\"hiddenGroups\":[\((0..<501).map { "\"\($0)\"" }.joined(separator: ","))]}"] {
        sections["selection|" + stored] = read {
            let value = try JSONDecoder().decode(RozkladTimetable.Selection.self, from: Data(stored.utf8))
            return [line("Z", value.groupID, value.groupName, value.hiddenGroups.sorted())]
        }
    }
    for text in ["", "01.04.2027", " 1.4.2027 ", "31.02.2027", "29.02.2028", "29.02.2027", "2027-04-01", "01.04.27", "01.04", "01.04.1999", "01.04.2000", "31.12.2100", "01.01.2101", "aa.bb.cccc", "01.04.2027.", ".01.04.2027", "01..2027", "-1.04.2027", "+1.04.2027", "01.04.２０２７", "٠١.04.2027", "0001.0004.2027", "00001.04.2027", "1.4.02027", "0.4.2027", "1.13.2027",
                 "01.04.2027\u{A0}", "01.04.2027\t", "01.04.2027\n", "01\u{301}.04.2027", "01.04.2027 08:30", "01/04/2027", "01,04,2027"] {
        sections["date|" + text] = [line("", RozkladLessons.date(text))]
    }
    for text in ["", "-", "--", "08:30-09:50", "8:30 - 9:50", "8:3-9:5", "00:00-00:00", "0:0-0:0", "00:00-00:01", "00:01-00:00", "10:00-09:00", "10:00-10:00", "23:00-01:00", "23:59-24:00", "10:00", "10:00-", "-10:00", "-10:00-11:00", "10:00--11:00", "10:00-11:00-", "25:00-26:00", "a-b", "10:00-11:00-12:00", "08:30:00-09:50:00", "08:30:61-09:50:99", "08:30:-09:50",
                 "08.30-09.50", "0830-0950", "08:30–09:50", "08:30-09:50 ", "\u{A0}08:30\u{A0}-\u{A0}09:50\u{A0}", "٠٨:30-09:50", "08:30-09:5\u{301}", "08:30\u{301}-09:50", "+8:30-9:50", "008:30-09:50", "08:60-09:50"] {
        sections["times|" + text] = [line("", RozkladLessons.times(text)?.0, RozkladLessons.times(text)?.1, RozkladLessons.isBadTime(text))]
    }
    for text in ["Л", "л.", " Л ", "..л..", "Лк", "Лек", "лекція", "ЛЕКЦІЯ", "Лекція", "Лаб", "лаб.", "Лб", "лабораторна", "Пр", "Пз", "ПрС", "Прак", "практика", "практичне", "Практичне заняття", "Сем", "семінар", "Екз", "екзамен", "іспит", "ІЗн", "Зал", "залік", "консультація", "", " ", ".", "L", "lecture", "(Л)", "Л/Пр", "Л\u{301}", "л,", "сем:", "лаба"] {
        sections["kind|" + text] = [RozkladTimetable.lessonType(text).rawValue]
    }
    for text in links { sections["link|" + text] = [line("", given(OnlineLessonLink.validated(text)), given(OnlineLessonLink.host(text)))] }
    let groups = try RozkladGroup.list(answer: RozkladAnswer(body: Data(contentsOf: folder.appending(path: "groups.json"))))
        + ["Й-1", "И\u{306}-2", "ІТ-1 ґ", "Café 7", "cafe\u{301} 8", "  ", "ŁÓDŹ", "Straße", "STRASSE", "ガ-1", "か\u{3099}", "a  b", "К-Н 21 КН"].enumerated().map { RozkladGroup(id: "\($0.offset)", name: $0.element, department: "") }
    for text in ["", " ", "кн", "КН 21", "21 кн", "кн-21", "КН-21з", "курс", "х", "й", "и", "ит", "г", "cafe", "CAFÉ 8", "lodz", "strasse", "straße", "ガ", "カ", "が", "か", "a b", "a  b", "-", "1", "\u{A0}кн\u{A0}21", "кн\t21", "1 1 1", "\u{301}"] {
        sections["search|" + text] = [line("F", RozkladGroup.search(groups, text: text).map(\.id))]
    }
    let texts = ["підгр. 1", "підгр. 2", "підгр. 10", "підгр. 01", "Підгр. 1", "ПІДГР. 2", "підгр.", "", " ", "1", "01", "001", "10", "9", "а", "А", "б", "ґ", "г", "Г", "Й", "й", "и", "І", "і", "ї", "є", "е", "Збірна група КН-21, КН-22", "Збірна група КН-3", "e\u{301}", "é", "É", "e", "z", "a10b2", "a10b02", "A010B2", "ß", "ss", "-1", "1-", "٣", "ʼ", "'"]
    var maker = RowMaker(rng: SplitMix(state: seed))
    var lists = [texts] + (0..<30).map { _ in (0..<(2 + maker.int(8))).map { _ in maker.pick(texts) } }
    lists += [["e\u{301}"], ["а", "А"], ["01", "1", "001"]]
    for list in lists {
        // One form of each accent: which of two canonically equal texts a Swift set keeps is left open.
        let list = list.map(\.precomposedStringWithCanonicalMapping)
        let lessons = list.map { RozkladLesson(date: range.start, number: nil, start: nil, end: nil, half: nil, subject: nil, kind: nil, teacher: nil, room: nil, group: $0, link: nil, cancelled: false) }
        sections["texts|" + (try compact(list))] = sortedTexts(RozkladLessons(object: nil, lessons: lessons))
    }
    for answer in try answers() { sections["answer|" + Data(answer.utf8).base64EncodedString()] = try lines(answer: Data(answer.utf8)) }
    for name in try names(in: folder, suffix: ".json") { sections["fixture|\(name).json"] = try lines(answer: Data(contentsOf: folder.appending(path: name + ".json"))) }
    for steps in try fixedPlans() { sections["plan|" + (try compact(steps))] = try Phone.run(steps, isFull: true) }
    for _ in 0..<count {
        let steps = maker.steps(), answer = maker.damaged()
        sections["fuzz|" + (try compact(steps))] = try Phone.run(steps, isFull: isFull)
        sections["answer|" + answer.base64EncodedString()] = try lines(answer: answer)
    }
    try json(sections).write(to: file)
    print(sections.count, "ПС-Розклад cases")
}
