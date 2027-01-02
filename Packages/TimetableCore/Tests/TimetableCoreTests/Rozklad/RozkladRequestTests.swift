import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_ROZKLAD §1, §5a: the server address, the only requests the core makes, redirects, and the university's "today".
/// The invented university "Прикладний університет" lives at dekanat.example.
@Suite("ПС-Розклад requests")
struct RozkladRequestTests {
    static let university = try! RozkladUniversity(address: "dekanat.example")
    static let range = LocalDateRange(start: Fixture.date("2027-03-17"), end: Fixture.date("2027-04-27"))

    @Test func addressesKeepOnlyHostAndPort() throws {
        for typed in ["dekanat.example", " https://dekanat.example/ ", "https://Dekanat.Example/cgi-bin/timetable_export.cgi?req_type=obj_list",
                      "https://dekanat.example/cgi-bin/timetable.cgi?n=700#x", "https://dekanat.example:443/"] {
            let university = try RozkladUniversity(address: typed)
            #expect(university.key == "dekanat.example", "\(typed)")
        }
        #expect(try RozkladUniversity(address: "https://rozklad.example:1443/cgi-bin/").key == "rozklad.example:1443")
        #expect(throws: RozkladError.notSecure) { try RozkladUniversity(address: "http://dekanat.example/cgi-bin/timetable_export.cgi") }
        for bad in ["", "dekanat", "localhost", "https://rozklad.local/", "https://10.0.0.5/", "https://192.168.1.1/", "https://127.0.0.1:8080/",
                    "https://169.254.1.1/", "https://010.1.1.1/", "https://[::1]/", "https://user:pass@dekanat.example/", "ftp://dekanat.example/",
                    "https://dekanat.example:0/", "https://декана т.example/", "https://dekanat.example/\u{202e}", "https://x.home.arpa/",
                    "https://" + String(repeating: "a", count: 300) + ".example/", "dekanat.example\nHost: evil.example"] {
            #expect(throws: RozkladError.self, "\(bad)") { try RozkladUniversity(address: bad) }
        }
    }

    @Test func storedServersAreCheckedAgain() throws {
        let stored = try Fixture.roundTrip(try RozkladUniversity(address: "rozklad.example:1443"))
        #expect(stored.key == "rozklad.example:1443")
        for bad in [#"{"host":"localhost"}"#, #"{"host":"10.1.2.3"}"#, #"{"host":"dekanat.example/cgi-bin/x?a=1&"}"#, #"{"host":"dekanat.example","port":70000}"#] {
            #expect(throws: DecodingError.self, "\(bad)") { try Fixture.decode(RozkladUniversity.self, bad) }
        }
        let selection = try Fixture.roundTrip(RozkladTimetable.Selection(groupID: "-1021", groupName: "КН-21", hiddenGroups: ["підгр. 2"]))
        #expect(selection.hiddenGroups == ["підгр. 2"])
        for bad in [#"{"groupID":"-1021&OBJ_ID=1","groupName":"КН-21"}"#, #"{"groupID":"","groupName":"КН-21"}"#,
                    #"{"groupID":"-1021","groupName":""}"#, #"{"groupID":"1234567890123","groupName":"КН-21"}"#] {
            #expect(throws: DecodingError.self, "\(bad)") { try Fixture.decode(RozkladTimetable.Selection.self, bad) }
        }
    }

    @Test func requestsAreBuiltFromTheAllowListOnly() throws {
        let list = RozkladRequest.groupList(Self.university)
        #expect(list.url.absoluteString == "https://dekanat.example/cgi-bin/timetable_export.cgi?req_type=obj_list&req_mode=group&show_ID=yes&req_format=json&coding_mode=UTF8")
        #expect(list.headers == ["Accept": "application/json"] && list.range == nil && list.description == "GET dekanat.example/cgi-bin/timetable_export.cgi")
        let lessons = try RozkladRequest.lessons(Self.university, groupID: "-1021", range: Self.range)
        #expect(lessons.url.absoluteString == "https://dekanat.example/cgi-bin/timetable_export.cgi?req_type=rozklad&req_mode=group&OBJ_ID=-1021"
            + "&ros_text=separated&begin_date=17.03.2027&end_date=27.04.2027&req_format=json&coding_mode=UTF8")
        #expect(lessons.range == Self.range)
        // Every request goes to the export on the chosen server, and nothing else.
        for request in [list, lessons] {
            #expect(Self.university.owns(request.url) && request.url.host == "dekanat.example")
            let names = URLComponents(url: request.url, resolvingAgainstBaseURL: false)?.queryItems?.map(\.name) ?? []
            #expect(Set(names).isSubset(of: ["req_type", "req_mode", "show_ID", "OBJ_ID", "ros_text", "begin_date", "end_date", "req_format", "coding_mode"]))
            #expect(Set(names).count == names.count)
        }
        // A group ID from an answer or a stored selection cannot add anything to the query.
        for bad in ["", "-", "12a", "-1021&req_type=obj_list", "-1021#", "%26", "-1021%26x=1", "1021\n", " 1021", "+1021", "--1",
                    String(repeating: "1", count: 13), "١٢٣", "1021.0", "0x10"] {
            #expect(throws: RozkladError.groupNotFound, "\(bad)") { try RozkladRequest.lessons(Self.university, groupID: bad, range: Self.range) }
        }
        #expect(RozkladRequest.isGroupID("7") && RozkladRequest.isGroupID("-123456789012") && !RozkladRequest.isGroupID("-1234567890123"))
    }

    @Test func rangesAreSixWeeksAtMost() throws {
        let today = Fixture.date("2027-03-24")
        let range = RozkladRequest.defaultRange(today: today)
        #expect(range.start == Fixture.date("2027-03-17") && range.end == Fixture.date("2027-04-27") && range.start.days(to: range.end) + 1 == 42)
        let long = try RozkladRequest.lessons(Self.university, groupID: "-1021", range: LocalDateRange(start: today, end: today.adding(days: 200)))
        #expect(long.range == LocalDateRange(start: today, end: today.adding(days: 41)))
        #expect(long.url.query?.contains("end_date=04.05.2027") == true)
        // Across New Year: the year in every date is the date's own.
        let winter = try RozkladRequest.lessons(Self.university, groupID: "-1021", range: RozkladRequest.defaultRange(today: Fixture.date("2027-12-30")))
        #expect(winter.url.query?.contains("begin_date=23.12.2027&end_date=02.02.2028") == true)
    }

    /// The university's day, not the phone's: counted in Kyiv time across both clock changes (last Sundays of March and October).
    @Test func todayIsKyivsDayAcrossClockChanges() {
        #expect(["Europe/Kyiv", "Europe/Kiev"].contains(RozkladRequest.timeZone.identifier))
        // Winter, UTC+2: 21:59 UTC is still Saturday 27 March, 22:00 is Sunday.
        #expect(RozkladRequest.today(at: Fixture.utc("2027-03-27", "21:59")) == Fixture.date("2027-03-27"))
        #expect(RozkladRequest.today(at: Fixture.utc("2027-03-27", "22:00")) == Fixture.date("2027-03-28"))
        // Summer from 28 March 04:00 local, UTC+3: 21:00 UTC is already Monday.
        #expect(RozkladRequest.today(at: Fixture.utc("2027-03-28", "20:59")) == Fixture.date("2027-03-28"))
        #expect(RozkladRequest.today(at: Fixture.utc("2027-03-28", "21:00")) == Fixture.date("2027-03-29"))
        // Back to winter on 31 October 2027.
        #expect(RozkladRequest.today(at: Fixture.utc("2027-10-30", "21:00")) == Fixture.date("2027-10-31"))
        #expect(RozkladRequest.today(at: Fixture.utc("2027-10-31", "21:59")) == Fixture.date("2027-10-31"))
        #expect(RozkladRequest.today(at: Fixture.utc("2027-10-31", "22:00")) == Fixture.date("2027-11-01"))
        // New Year's Eve: 22:30 UTC is already 2028 in Kyiv.
        #expect(RozkladRequest.today(at: Fixture.utc("2027-12-31", "22:30")) == Fixture.date("2028-01-01"))
    }

    @Test func statusAndRedirects() throws {
        let request = try RozkladRequest.lessons(Self.university, groupID: "-1021", range: Self.range)
        #expect(request.outcome(status: 200, location: nil) == .answer)
        let query = try #require(request.url.query)
        let same = "https://dekanat.example/cgi-bin/timetable_export.cgi?" + query
        #expect(request.outcome(status: 302, location: same) == .redirect(URL(string: same)!))
        #expect(request.outcome(status: 301, location: "/cgi-bin/timetable_export.cgi?" + query) == .redirect(URL(string: same)!))
        // The same parameters in another order are the same request.
        let reordered = "https://dekanat.example/cgi-bin/timetable_export.cgi?" + query.split(separator: "&").reversed().joined(separator: "&")
        #expect(request.outcome(status: 302, location: reordered) == .redirect(URL(string: reordered)!))
        // Following keeps what was asked; anything `outcome` refuses gets no request.
        let next = try #require(request.following(URL(string: reordered)!))
        #expect(next.url.absoluteString == reordered && next.range == request.range && next.groupID == "-1021" && next.headers == request.headers)
        #expect(request.following(URL(string: "https://dekanat.example/cgi-bin/timetable_export.cgi?req_type=rozklad")!) == nil)
        #expect(request.following(URL(string: "https://other.example/cgi-bin/timetable_export.cgi?" + query)!) == nil)
        // Another group, other dates, a parameter more or less, or no query: refused.
        for changed in [query.replacingOccurrences(of: "OBJ_ID=-1021", with: "OBJ_ID=-1022"), query.replacingOccurrences(of: "17.03.2027", with: "01.01.2027"),
                        query + "&dep_name=all", query.replacingOccurrences(of: "&ros_text=separated", with: ""), "req_type=rozklad", ""] {
            let target = "https://dekanat.example/cgi-bin/timetable_export.cgi" + (changed.isEmpty ? "" : "?" + changed)
            #expect(request.outcome(status: 302, location: target) == .failure(.moved), "\(changed)")
        }
        #expect(request.outcome(status: 302, location: "http://dekanat.example/cgi-bin/timetable_export.cgi") == .failure(.notSecure))
        for moved in ["https://other.example/cgi-bin/timetable_export.cgi?" + query, "https://dekanat.example/login", "https://dekanat.example:8443/cgi-bin/timetable_export.cgi",
                      "https://user@dekanat.example/cgi-bin/timetable_export.cgi", "https://dekanat.example/cgi-bin/timetable_export.cgi#f",
                      "https://dekanat.example/cgi-bin/../cgi-bin/timetable_export.cgi", "https://dekanat.example/cgi-bin/timetable_export.cgi/..%2f"] {
            #expect(request.outcome(status: 302, location: moved) == .failure(.moved), "\(moved)")
        }
        #expect(request.outcome(status: 302, location: nil) == .failure(.unreadable))
        for (status, error) in [(401, RozkladError.notPublished), (403, .notPublished), (404, .notPublished), (410, .notPublished), (408, .unreachable),
                                (429, .unreachable), (500, .unreachable), (503, .unreachable), (418, .unreadable), (100, .unreadable)] {
            #expect(request.outcome(status: status, location: nil) == .failure(error), "\(status)")
        }
    }
}
