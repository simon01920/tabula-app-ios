import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_ROZKLAD §2, §5a: the group list and the lessons as ПС-Розклад sends them, in UTF-8 and windows-1251, its error
/// codes, and hostile answers. Fixtures (Tests/Fixtures/rozklad) are invented in the shape of the public answers.
@Suite("ПС-Розклад answers")
struct RozkladDecodeTests {
    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: RepositoryFile.url("Packages/TimetableCore/Tests/Fixtures/rozklad/\(name)"))
    }

    static func answer(_ text: String) -> RozkladAnswer { RozkladAnswer(body: Data(text.utf8)) }

    static func lessons(_ name: String = "lessons.json") throws -> RozkladLessons {
        try RozkladLessons(answer: RozkladAnswer(body: fixture(name)))
    }

    @Test func groupListByDepartment() throws {
        let groups = try RozkladGroup.list(answer: RozkladAnswer(body: Self.fixture("groups.json")))
        #expect(groups.map(\.name) == ["КН-21", "КН-22", "ПМ-11", "КН-21з", "Аспіранти 1 курс"]) // a bad ID and an empty name are dropped
        #expect(groups.map(\.id) == ["-1021", "-1022", "-1111", "-2021", "7"])
        #expect(groups[3].department == "Заочна форма навчання")
        #expect(RozkladGroup.search(groups, text: "кн 21").map(\.name) == ["КН-21", "КН-21з"])
        #expect(RozkladGroup.search(groups, text: "курс").map(\.name) == ["Аспіранти 1 курс"])
        #expect(RozkladGroup.search(groups, text: " ").count == groups.count)
        #expect(throws: RozkladError.notPublished) { try RozkladGroup.list(answer: RozkladAnswer(body: Self.fixture("nothing-found.json"))) }
        #expect(throws: RozkladError.notPublished) { try RozkladGroup.list(answer: Self.answer(#"{"psrozklad_export":{"departments":[],"code":"0"}}"#)) }
        // A number where the servers write text is still read.
        let loose = try RozkladGroup.list(answer: Self.answer(#"{"psrozklad_export":{"departments":[{"name":1,"objects":[{"name":"А-1","ID":-5}]}],"code":0}}"#))
        #expect(loose == [RozkladGroup(id: "-5", name: "А-1", department: "1")])
    }

    @Test func lessonsWithTheirTraps() throws {
        let answer = try Self.lessons()
        #expect(answer.object == "КН-21" && answer.lessons.count == 13 && answer.unreadable == 1) // 31.13.2027 is no date
        let first = answer.lessons[0]
        #expect(first.date == Fixture.date("2027-03-17") && first.number == 1 && first.start == Fixture.time("08:30") && first.end == Fixture.time("09:50"))
        #expect(first.subject == "Вища математика" && first.kind == "Л" && first.teacher == "Зразкова Олена Петрівна" && first.room == "ауд. 101")
        #expect(first.group == nil && first.half == nil && first.link == nil && !first.cancelled)
        #expect(answer.lessons[2].group == "підгр. 1" && answer.lessons[3].group == "підгр. 2")
        #expect(answer.lessons[4].cancelled)
        // A substitution names the substitute; a moved lesson its new room; co-teachers are joined.
        #expect(answer.lessons[5].teacher == "Тестовий В.М.")
        #expect(answer.lessons[6].room == "корп. 2 / 204" && answer.lessons[6].teacher == "Прикладенко Іван Васильович, Зразкова О.П.")
        #expect(answer.lessons[6].start == nil && answer.lessons[6].end == nil) // 00:00-00:00
        // Only an https link is kept; the meeting code in comment4link is never read.
        #expect(answer.lessons[7].link == "https://meet.example/j/123?pwd=invented" && answer.lessons[8].link == nil)
        #expect(answer.lessons[8].subject == "Практика") // a reservation without a title
        #expect(answer.lessons[10].half == "1 півпара" && answer.lessons[11].start == nil)
    }

    @Test func windows1251AndUTF8ReadTheSame() throws {
        let utf8 = try Self.lessons("small-utf8.json")
        let bytes = try Self.fixture("small-1251.json")
        #expect(String(validating: bytes, as: UTF8.self) == nil) // really not UTF-8
        // Not UTF-8: read as windows-1251.
        #expect(try RozkladLessons(answer: RozkladAnswer(body: bytes)) == utf8)
        // A UTF-8 BOM is dropped.
        let bom = Data([0xEF, 0xBB, 0xBF]) + (try Self.fixture("small-utf8.json"))
        #expect(try RozkladLessons(answer: RozkladAnswer(body: bom)) == utf8)
        #expect(utf8.lessons[0].subject == "Інформатика — вступ «базовий»" && utf8.lessons[0].teacher == "Їжакевич Євген Ґудзенко" && utf8.lessons[0].room == "№ 5")
        // Every byte of windows-1251 maps (0x98 is unassigned).
        let all = RozkladAnswer.windows1251(Array(0...255))
        #expect(all.unicodeScalars.count == 256)
        #expect(RozkladAnswer.windows1251([0xC0, 0xFF, 0xA5, 0xB4, 0xAA, 0xBA, 0xAF, 0xBF, 0xB2, 0xB3, 0xB9, 0x98]) == "АяҐґЄєЇїІі№\u{FFFD}")
        // Bytes that are valid UTF-8 ("а") and windows-1251 ("Р°") at once: UTF-8 wins (there is no header to say otherwise).
        let both = Data(#"{"psrozklad_export":{"departments":[{"name":"x","objects":[{"name":""#.utf8) + Data([0xD0, 0xB0]) + Data(#"","ID":"-1"}]}],"code":"0"}}"#.utf8)
        #expect(try RozkladGroup.list(answer: RozkladAnswer(body: both)).first?.name == "а")
    }

    @Test func codesSayWhatTheUserCanDo() throws {
        let empty = try RozkladLessons(answer: RozkladAnswer(body: Self.fixture("nothing-found.json")))
        #expect(empty == RozkladLessons(object: nil, lessons: []))
        func code(_ value: String) -> String { #" {"psrozklad_export": { "error": { "error_message": "…", "errorcode": "\#(value)"} ,  "code" : "\#(value)"}}"# }
        let cases: [(String, RozkladError)] = [("-1", .notReady), ("-2", .notReady), ("-3", .notReady), ("-5", .busy), ("-7", .busy), ("-8", .busy),
                                               ("-100", .busy), ("-200", .busy), ("-90", .groupNotFound), ("-6", .unreadable), ("-60", .unreadable),
                                               ("-70", .unreadable), ("-80", .unreadable), ("12", .unreadable), ("x", .unreadable), ("1e9", .unreadable)]
        for (value, error) in cases {
            #expect(throws: error, "\(value)") { try RozkladLessons(answer: Self.answer(code(value))) }
            #expect(throws: error, "\(value)") { try RozkladGroup.list(answer: Self.answer(code(value))) }
        }
        // Only the error object's code, or no code at all but an error object: still an error.
        #expect(throws: RozkladError.busy) { try RozkladLessons(answer: Self.answer(#"{"psrozklad_export":{"error":{"errorcode":"-8"}}}"#)) }
        #expect(throws: RozkladError.unreadable) { try RozkladLessons(answer: Self.answer(#"{"psrozklad_export":{"error":{}}}"#)) }
        // Code 0 without a list is a broken answer, not "no lessons".
        #expect(throws: RozkladError.unreadable) { try RozkladLessons(answer: Self.answer(#"{"psrozklad_export":{"code":"0"}}"#)) }
        #expect(try RozkladLessons(answer: Self.answer(#"{"psrozklad_export":{"roz_items":[],"code":"0"}}"#)).lessons.isEmpty)
    }

    @Test func webPagesAndBrokenAnswersAreUnreadable() throws {
        let broken = ["", " ", "<html><body>ПС-Розклад-експорт</body></html>", "<!DOCTYPE html><title>Just a moment...</title>", "null", "[]", "{}",
                      #"{"other":{}}"#, #"{"psrozklad_export":"x"}"#, #"{"psrozklad_export":{"roz_items":"x","code":"0"}}"#,
                      #"{"psrozklad_export":{"roz_items":[1,2],"code":"0"}}"#, #"{"psrozklad_export":{"roz_items":[{"date":"01.04.2027"}"#,
                      #"{"psrozklad_export":{"roz_items":[{"date":NaN}],"code":"0"}}"#, "\u{FEFF}<html>"]
        for text in broken {
            #expect(throws: RozkladError.unreadable, "\(text.prefix(60))") { try RozkladLessons(answer: Self.answer(text)) }
        }
        // A byte-order mark and raw line breaks inside a title are read.
        let raw = "\u{FEFF} {\"psrozklad_export\": { \"roz_items\": [{\"object\":\"КН-21\",\"date\":\"01.04.2027\",\"lesson_time\":\"08:30-09:50\",\"title\":\"Вища\nматематика\tI\"}], \"code\":\"0\"}}"
        #expect(try RozkladLessons(answer: Self.answer(raw)).lessons.first?.subject == "Вища математика I")
        // Rows of two different groups cannot be tied to the asked one.
        let two = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"01.04.2027"},{"object":"КН-22","date":"01.04.2027"}],"code":"0"}}"#
        #expect(throws: RozkladError.unreadable) { try RozkladLessons(answer: Self.answer(two)) }
    }

    @Test func datesAndTimes() {
        #expect(RozkladLessons.date("01.04.2027") == Fixture.date("2027-04-01") && RozkladLessons.date(" 1.4.2027 ") == Fixture.date("2027-04-01"))
        for bad in ["31.02.2027", "2027-04-01", "01.04.27", "01.04", "01.04.1999", "aa.bb.cccc", "01.04.2027.", "-1.04.2027", "01.04.２０２７"] {
            #expect(RozkladLessons.date(bad) == nil, "\(bad)")
        }
        #expect(RozkladLessons.times("08:30-09:50")! == (Fixture.time("08:30"), Fixture.time("09:50")))
        #expect(RozkladLessons.times("8:30 - 9:50")! == (Fixture.time("08:30"), Fixture.time("09:50")))
        for bad in ["00:00-00:00", "", "10:00-09:00", "10:00", "25:00-26:00", "10:00-10:00", "a-b", "10:00-11:00-12:00"] {
            #expect(RozkladLessons.times(bad) == nil, "\(bad)")
        }
    }

    /// Caps on bytes, rows and nesting; duplicate keys, huge strings and 100 000 items end in a clear error or a capped value,
    /// never a crash; work stays linear.
    @Test func hostileAnswersStayWithinCaps() throws {
        #expect(throws: RozkladError.tooLarge) { try RozkladLessons(answer: RozkladAnswer(body: Data(count: RozkladAnswer.maxBytes + 1))) }
        let item = #"{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":"М"}"#
        let many = #"{"psrozklad_export":{"roz_items":["# + Array(repeating: item, count: 100_000).joined(separator: ",") + #"],"code":"0"}}"#
        #expect(throws: RozkladError.tooLarge) { try RozkladLessons(answer: Self.answer(many)) }
        let over = #"{"psrozklad_export":{"roz_items":["# + Array(repeating: item, count: RozkladLessons.maxLessons + 1).joined(separator: ",") + #"],"code":"0"}}"#
        #expect(throws: RozkladError.tooLarge) { try RozkladLessons(answer: Self.answer(over)) }
        let cap = #"{"psrozklad_export":{"roz_items":["# + Array(repeating: item, count: RozkladLessons.maxLessons).joined(separator: ",") + #"],"code":"0"}}"#
        #expect(try RozkladLessons(answer: Self.answer(cap)).lessons.count == RozkladLessons.maxLessons)
        let group = #"{"name":"Г","ID":"-1"}"#
        let groups = #"{"psrozklad_export":{"departments":[{"name":"Ф","objects":["# + Array(repeating: group, count: RozkladGroup.maxGroups + 1).joined(separator: ",") + #"]}],"code":"0"}}"#
        #expect(throws: RozkladError.tooLarge) { try RozkladGroup.list(answer: Self.answer(groups)) }
        // Deep nesting is refused before any recursive decoder runs.
        let deep = #"{"psrozklad_export":{"roz_items":["# + String(repeating: "[", count: 5_000) + String(repeating: "]", count: 5_000) + #"],"code":"0"}}"#
        #expect(throws: RozkladError.unreadable) { try RozkladLessons(answer: Self.answer(deep)) }
        // Huge strings are cut to a name's length; a huge link is dropped.
        let huge = String(repeating: "Я", count: 300_000)
        let long = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":"\#(huge)","teacher":"\#(huge)","link":"https://x.example/\#(huge)"}],"code":"0"}}"#
        let cut = try #require(try RozkladLessons(answer: Self.answer(long)).lessons.first)
        #expect(cut.subject!.count <= ShareLimits.maxNameLength && cut.teacher!.count <= ShareLimits.maxNameLength && cut.link == nil)
        // Duplicate keys: one of the values, never a crash.
        let duplicate = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"01.04.2027","date":"02.04.2027","lesson_time":"08:30-09:50","title":"А","title":"Б"}],"code":"0","code":"0"}}"#
        let read = try #require(try RozkladLessons(answer: Self.answer(duplicate)).lessons.first)
        #expect(["А", "Б"].contains(read.subject) && [Fixture.date("2027-04-01"), Fixture.date("2027-04-02")].contains(read.date))
        // Cut off anywhere: an error, never a partial timetable.
        let whole = String(decoding: try Self.fixture("lessons.json"), as: UTF8.self)
        for length in stride(from: 1, to: whole.count - 3, by: 97) {
            #expect(throws: RozkladError.self) { try RozkladLessons(answer: Self.answer(String(whole.prefix(length)))) }
        }
        // Control and bidi characters never reach a name.
        let bidi = #"{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":"Мат\u202eематика\u0000"}],"code":"0"}}"#
        #expect(try RozkladLessons(answer: Self.answer(bidi)).lessons.first?.subject == "Математика")
    }
}
