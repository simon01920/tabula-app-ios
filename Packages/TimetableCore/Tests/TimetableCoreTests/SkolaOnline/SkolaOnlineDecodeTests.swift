import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC_SKOLAONLINE §2, §5: the token, user and timetable answers in the shapes of the vendor's API description
/// (`UserInfoResponse`, `TimetableResponse`), dates with and without an offset, and hostile answers. Fixtures
/// (Tests/Fixtures/skolaonline) are invented: no real pupil, teacher or school.
@Suite("Škola OnLine answers")
struct SkolaOnlineDecodeTests {
    static func fixture(_ name: String) throws -> Data {
        try Data(contentsOf: RepositoryFile.url("Packages/TimetableCore/Tests/Fixtures/skolaonline/\(name)"))
    }

    static func lessons() throws -> SkolaOnlineLessons { try SkolaOnlineLessons(answer: fixture("timetable.json")) }

    static let signIn = SkolaOnlineRequest.signIn(name: "a", password: EduPageSecret("b"))
    static let refresh = SkolaOnlineRequest.refresh(EduPageSecret("r"))

    @Test func tokenAnswers() throws {
        let tokens = try SkolaOnlineSignIn.tokens(status: 200, body: SkolaOnlineSessionTests.tokens("eyJ.a-b_c", "R.1"), for: Self.signIn)
        #expect(tokens.access.value == "eyJ.a-b_c" && tokens.refresh?.value == "R.1" && tokens.expiresIn == 3600)
        let bare = try SkolaOnlineSignIn.tokens(status: 200, body: Data(#"{"access_token":"A","expires_in":"1e9"}"#.utf8), for: Self.refresh)
        #expect(bare.refresh == nil && bare.expiresIn == nil)
        // invalid_grant: the password is wrong on sign-in, the refresh token is dead on refresh.
        #expect(throws: SkolaOnlineError.wrongPassword) { try SkolaOnlineSignIn.tokens(status: 400, body: SkolaOnlineSessionTests.invalidGrant, for: Self.signIn) }
        #expect(throws: SkolaOnlineError.signInAgain) { try SkolaOnlineSignIn.tokens(status: 400, body: SkolaOnlineSessionTests.invalidGrant, for: Self.refresh) }
        for error in ["invalid_client", "unauthorized_client", "unsupported_grant_type", "INVALID_SCOPE"] {
            #expect(throws: SkolaOnlineError.clientRejected, "\(error)") {
                try SkolaOnlineSignIn.tokens(status: 401, body: Data("{\"error\":\"\(error)\"}".utf8), for: Self.signIn)
            }
        }
        for bad in [#"{"error":"invalid_request"}"#, #"{"error":"mfa_required"}"#, "<html>přihlášení</html>", "", "null", #""token""#,
                    #"{"access_token":""}"#, #"{"access_token":"a b"}"#, #"{"access_token":"A\r\nX-Evil: 1"}"#, #"{"access_token":"ž"}"#,
                    #"{"access_token":"A","token_type":"mac"}"#, #"{"access_token":["A"]}"#, #"{"token":"A"}"#,
                    "{\"access_token\":\"" + String(repeating: "a", count: 8193) + "\"}"] {
            #expect(throws: SkolaOnlineError.unreadable, "\(bad)") { try SkolaOnlineSignIn.tokens(status: 200, body: Data(bad.utf8), for: Self.signIn) }
        }
        // A bad refresh token is dropped, the access token stays usable; an answer to a data request is no token answer.
        #expect(try SkolaOnlineSignIn.tokens(status: 200, body: Data(#"{"access_token":"A","refresh_token":"x y"}"#.utf8), for: Self.signIn).refresh == nil)
        #expect(throws: SkolaOnlineError.unreadable) {
            try SkolaOnlineSignIn.tokens(status: 200, body: SkolaOnlineSessionTests.tokens("A"), for: .user(accessToken: EduPageSecret("A")))
        }
        #expect(throws: SkolaOnlineError.tooLarge) { try SkolaOnlineSignIn.tokens(status: 200, body: Data(count: 256 * 1024 + 1), for: Self.signIn) }
    }

    @Test func users() throws {
        let student = try SkolaOnlineUser(answer: Self.fixture("user-student.json"))
        #expect(student.pupils == [SkolaOnlinePupil(id: "OS-4A-17", name: "Žák Vymyšlený", className: "4.A")])
        let parent = try SkolaOnlineUser(answer: Self.fixture("user-parent.json"))
        // A repeated child and an ID that is no ID are dropped; a child without a display name takes first and last name.
        #expect(parent.pupils == [SkolaOnlinePupil(id: "OS-2B-05", name: "Dítě První", className: "2.B"),
                                  SkolaOnlinePupil(id: "OS-7C-11", name: "Dítě Druhé", className: "7.C")])
        #expect(try parent.pupil("OS-7C-11").className == "7.C")
        #expect(throws: SkolaOnlineError.wrongPupil) { try parent.pupil("OS-4A-17") }
        for notPupil in [#"{"userType":"employee","personID":"T1","fullName":"Učitel"}"#, #"{"userType":"system"}"#,
                         #"{"userType":"parent","children":[]}"#, #"{"userType":"parent"}"#, #"{"userType":"admin"}"#] {
            #expect(throws: SkolaOnlineError.notPupil, "\(notPupil)") { try SkolaOnlineUser(answer: Data(notPupil.utf8)) }
        }
        for bad in [#"{"personID":"P1"}"#, #"{"userType":"student"}"#, #"{"userType":"student","personID":"P 1"}"#, "<html/>", "[]", "",
                    #"{"type":"https://tools.ietf.org/html/rfc7231#section-6.5.1","title":"Bad Request","status":400}"#] {
            #expect(throws: SkolaOnlineError.unreadable, "\(bad)") { try SkolaOnlineUser(answer: Data(bad.utf8)) }
        }
        let many = #"{"userType":"parent","children":["# + (0...20).map { "{\"id\":\"C\($0)\",\"displayName\":\"D\"}" }.joined(separator: ",") + "]}"
        #expect(throws: SkolaOnlineError.tooLarge) { try SkolaOnlineUser(answer: Data(many.utf8)) }
    }

    @Test func timetableWithItsTraps() throws {
        let answer = try Self.lessons()
        // Four of five days are readable; an event without subject or title and the day "2027-13-45" are not.
        #expect(answer.lessons.count == 12 && answer.unreadable == 2)
        func line(_ lesson: SkolaOnlineLesson) -> String {
            "\(lesson.date) \(lesson.start?.isoString ?? "--")-\(lesson.end?.isoString ?? "--") \(lesson.subject ?? "?") \(lesson.room ?? "-") "
                + "\(lesson.teacher ?? "-") \(lesson.groups ?? "") \(lesson.cancelled ? "X" : "")\(lesson.substitution ? "S" : "")"
        }
        #expect(answer.lessons.map(line) == [
            "2027-03-17 08:00-08:45 Matematika U12 Vzorová Jana  ",
            "2027-03-26 08:00-08:45 Matematika U12 Vzorová Jana  ",
            "2027-03-26 08:55-09:40 Anglický jazyk U7 Testovací Petr AJ1 ",
            "2027-03-26 08:55-09:40 Anglický jazyk U8 Zkušební Eva AJ2 ",
            "2027-03-26 10:00-10:45 Fyzika U3 Vzorová Jana  X",
            "2027-03-26 10:55-11:40 Dějepis U5 Náhradní Karel  S",
            "2027-03-29 08:00-08:45 Matematika U12 Vzorová Jana  ",      // +02:00 (summer time)
            "2027-03-29 08:55-09:40 Chemie Laboratoř Tp  ",              // 06:55Z is 08:55 in Prague in summer
            "2027-03-29 10:00-12:00 Exkurze do muzea - -  ",             // a school event: its title
            "2027-03-29 ----- Seminář z biologie - - SBi ",              // no time
            "2027-03-30 12:45-13:30 Tělesná výchova TEL Testovací Petr, Zkušební Eva TVd ", // a time on a placeholder date
            "2027-03-30 ----- Informatika - -  ",                        // ends before it starts
        ])
        #expect(answer.lessons[0].shortName == "M" && answer.lessons[8].shortName == nil)
    }

    @Test func datesAndTimesInPrague() {
        func text(_ value: String) -> String? { SkolaOnlineLessons.dateTime(value).map(\.description) }
        #expect(text("2027-03-26") == "2027-03-26T00:00")
        #expect(text("2027-03-26T08:00:00") == "2027-03-26T08:00" && text("2027-03-26 08:00") == "2027-03-26T08:00")
        #expect(text("2027-03-26T08:00:59.9930000") == "2027-03-26T08:00")
        // Winter +01:00, summer +02:00: the same wall clock from UTC on both sides of the clock change (28 March 2027, 02:00 → 03:00).
        #expect(text("2027-03-26T07:00:00Z") == "2027-03-26T08:00" && text("2027-03-29T06:00:00Z") == "2027-03-29T08:00")
        #expect(text("2027-03-29T08:00:00+02:00") == "2027-03-29T08:00" && text("2027-03-29T07:00:00+0100") == "2027-03-29T08:00")
        #expect(text("2027-10-31T00:30:00Z") == "2027-10-31T02:30" && text("2027-10-31T01:30:00Z") == "2027-10-31T02:30") // 02:30 twice
        // Midnight in Prague is the evening before in UTC: the date follows Prague.
        #expect(text("2027-03-28T22:30:00Z") == "2027-03-29T00:30" && text("2027-01-04T23:30:00-05:00") == "2027-01-05T05:30")
        for bad in ["", "2027-3-26", "2027-03-26T8:00", "2027-03-26T25:00", "2027-03-26T08:60", "2027-03-26X08:00", "2027-03-26T08:00+2",
                    "2027-03-26T08:00:00+02:00x", "2027-03-26T08:00:00.", "2027-03-26T08:00:0", "2027-02-30T08:00", "2027-03-26T08:00:00+19:00",
                    "2027-03-26T08:00:00ZZ", "١٢٣٤-03-26", "2027-03-26T08:00:00.1234567890"] {
            #expect(text(bad) == nil, "\(bad)")
        }
    }

    /// An error object, a web page or a changed shape is never "no lessons"; only `"days": []` is an empty answer.
    @Test func hostileAnswers() throws {
        #expect(try SkolaOnlineLessons(answer: Data(#"{"days":[],"lessons":[]}"#.utf8)).lessons.isEmpty)
        #expect(try SkolaOnlineLessons(answer: Data(#"{"days":[{"date":"2027-03-26","schedules":null}]}"#.utf8)).lessons.isEmpty)
        for bad in ["", "null", "[]", #""Forbidden""#, "<!DOCTYPE html><html><body>Údržba</body></html>", #"{"lessons":[]}"#, #"{"days":null}"#,
                    #"{"type":"about:blank","title":"Not Found","status":404}"#, #"{"days":{"date":"2027-03-26"}}"#,
                    #"{"days":[{"schedules":[{"subject":"Matematika"}]}]}"#, #"{"days":[1,2]}"#, "{\"days\":[]",
                    String(repeating: "[", count: 100) + String(repeating: "]", count: 100),
                    #"{"days":"# + String(repeating: "[", count: 80) + String(repeating: "]", count: 80) + "}"] {
            #expect(throws: SkolaOnlineError.unreadable, "\(bad.prefix(60))") { try SkolaOnlineLessons(answer: Data(bad.utf8)) }
        }
        #expect(throws: SkolaOnlineError.tooLarge) { try SkolaOnlineLessons(answer: Data(count: 4 * 1024 * 1024 + 1)) }
        let hour = #"{"beginTime":"2027-03-26T08:00:00","endTime":"2027-03-26T08:45:00","subject":{"name":"M"}}"#
        let crowded = #"{"days":[{"date":"2027-03-26","schedules":["# + Array(repeating: hour, count: 3_001).joined(separator: ",") + "]}]}"
        #expect(throws: SkolaOnlineError.tooLarge) { try SkolaOnlineLessons(answer: Data(crowded.utf8)) }
        let longDays = #"{"days":["# + Array(repeating: #"{"date":"2027-03-26"}"#, count: 401).joined(separator: ",") + "]}"
        #expect(throws: SkolaOnlineError.tooLarge) { try SkolaOnlineLessons(answer: Data(longDays.utf8)) }
        // Long, control and bidi text is cut and cleaned; a number where text is expected is read as text; unknown fields are ignored.
        let messy = #"{"days":[{"date":"2027-03-26","schedules":[{"beginTime":"2027-03-26T08:00:00","endTime":"2027-03-26T08:45:00","#
            + #""subject":{"name":"Mate\u202Ematika\n\t"# + String(repeating: "x", count: 500) + #"","abbrev":7},"rooms":[{"abbrev":12}],"x":{"y":[]}}]}]}"#
        let lesson = try #require(try SkolaOnlineLessons(answer: Data(messy.utf8)).lessons.first)
        #expect(lesson.subject!.count <= ShareLimits.maxNameLength && !lesson.subject!.contains("\u{202E}") && !lesson.subject!.contains("\n"))
        #expect(lesson.shortName == "7" && lesson.room == "12")
    }

    /// UNVERIFIED type texts: cancelled and substitution are recognised by words, in the type or the kind, in any case and
    /// without accents.
    @Test func cancelledAndSubstitutedByTheirWords() throws {
        func flags(_ type: String) throws -> (Bool, Bool) {
            let json = #"{"days":[{"date":"2027-03-26","schedules":[{"beginTime":"2027-03-26T08:00:00","endTime":"2027-03-26T08:45:00","#
                + #""subject":{"name":"M"},"# + type + "}]}]}"
            let lesson = try #require(try SkolaOnlineLessons(answer: Data(json.utf8)).lessons.first)
            return (lesson.cancelled, lesson.substitution)
        }
        #expect(try flags(#""hourType":{"id":"X","description":"ODPADÁ"}"#) == (true, false))
        #expect(try flags(#""hourKind":{"name":"Zrušená hodina"}"#) == (true, false))
        #expect(try flags(#""hourType":{"displayName":"Cancelled"}"#) == (true, false))
        #expect(try flags(#""hourType":{"id":"SUPL"}"#) == (false, true))
        #expect(try flags(#""hourKind":{"description":"Suplovaná hodina"}"#) == (false, true))
        #expect(try flags(#""hourType":{"id":"VYUKA","description":"Výuka"}"#) == (false, false))
        #expect(try flags(#""hourType":null"#) == (false, false))
        // A substitution wording wins over a cancelled one: such a lesson is held (the safer mistake).
        #expect(try flags(#""hourType":{"description":"Suplování za zrušenou hodinu"}"#) == (false, true))
        #expect(try flags(#""hourType":{"id":"ODPADA"},"hourKind":{"name":"Suplování"}"#) == (false, true))
        #expect(try flags(#""hourType":{"description":"Substitution for a cancelled lesson"}"#) == (false, true))
        #expect(try flags(#""hourType":{"id":"ZRUSENO"},"hourKind":{"name":"Rozvrh"}"#) == (true, false))
    }
}
