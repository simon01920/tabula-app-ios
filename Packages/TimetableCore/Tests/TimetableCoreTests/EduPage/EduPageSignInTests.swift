import Foundation
import Testing
@testable import TimetableCore

/// SCHOOL_SYNC §4: sign-in answers, the bracket cutter, grades and homework. Every sample is written by hand from the shapes the
/// open-source clients document (nothing signed in has been tried by us); names and IDs are invented.
@Suite("EduPage sign-in")
struct EduPageSignInTests {
    static func data(_ text: String) -> Data { Data(text.utf8) }
    static func eqz(_ text: String) -> Data { Data(("eqz:" + Data(text.utf8).base64EncodedString()).utf8) }

    // MARK: Login answers

    @Test func mobileLogin() throws {
        let answer = Self.data(#"{"users":[{"userid":"Student111","edupage":"school-a","esid":"abc123","typ":"Student","firstname":"Ana","lastname":"Test","need2fa":"0"},{"userid":"Rodic5","edupage":"school-b","esid":"def","typ":"Rodic","first_name":"Bo","last_name":"Test","need2fa":1},{"userid":"x","edupage":"not a school","esid":"z"}]}"#)
        let accounts = try EduPageSignIn.accounts(answer: answer)
        #expect(accounts.map(\.account.school.subdomain) == ["school-a", "school-b"])
        #expect(accounts[0].session.value == "abc123" && !accounts[0].account.needsSecondFactor && accounts[0].account.firstName == "Ana")
        #expect(accounts[1].account.needsSecondFactor && accounts[1].account.role == "Rodic" && accounts[1].account.firstName == "Bo")
        #expect(throws: EduPageError.wrongName) { try EduPageSignIn.accounts(answer: Self.data(#"{"users":[],"needEdupage":true}"#)) }
        #expect(throws: EduPageError.wrongPassword) { try EduPageSignIn.accounts(answer: Self.data(#"{"users":[]}"#)) }
        #expect(throws: EduPageError.captcha) { try EduPageSignIn.accounts(answer: Self.data(#"{"users":[],"captcha":1}"#)) }
        #expect(throws: EduPageError.unreadable) { try EduPageSignIn.accounts(answer: Self.data("<html>Login</html>")) }
    }

    @Test func webLoginAndSecondFactor() throws {
        #expect(try EduPageSignIn.token(answer: Self.data(#"{"token":"tok"}"#)).value == "tok")
        #expect(throws: EduPageError.unreadable) { try EduPageSignIn.token(answer: Self.data(#"{"token":""}"#)) }
        guard case .secondFactor(let first?) = try EduPageSignIn.webLogin(answer: Self.eqz(#"{"status":"OK","session":"s1","need2fa":"1"}"#)),
              case .signedIn(let second?) = try EduPageSignIn.webLogin(answer: Self.data(#"{"status":"ok","session":"s2"}"#)) else {
            Issue.record("web login"); return
        }
        #expect(first.value == "s1" && second.value == "s2")
        #expect(throws: EduPageError.wrongPassword) { try EduPageSignIn.webLogin(answer: Self.data(#"{"status":"fail","err":{"error_id":"BadPassword"}}"#)) }
        #expect(throws: EduPageError.wrongName) { try EduPageSignIn.webLogin(answer: Self.data(#"{"status":"fail","error":"Unknown user"}"#)) }
        #expect(throws: EduPageError.unreadable) { try EduPageSignIn.webLogin(answer: Self.data(#"{"status":"fail","err":{"error_id":"x9"}}"#)) }
        #expect(throws: EduPageError.captcha) { try EduPageSignIn.webLogin(answer: Self.data(#"{"status":"fail","error":"Captcha needed"}"#)) }
        let page = Self.data("<html><script>\n  var props = {\"deviceNames\":[\"Phone\",\"Tablet\"],\"email\":\"a***@x.sk\",\"text\":\"a);b}\"};\n</script>")
        let factor = try EduPageSignIn.secondFactor(page: page)
        #expect(factor.deviceNames == ["Phone", "Tablet"] && factor.email == "a***@x.sk")
        #expect(throws: EduPageError.unreadable) { try EduPageSignIn.secondFactor(page: Self.data("<html></html>")) }
        func confirmation(_ text: String) -> String {
            switch EduPageSignIn.confirmation(answer: Self.data(text)) {
            case .waiting: return "waiting"
            case .expired: return "expired"
            case .confirmed(let secret): return "confirmed " + secret.value
            }
        }
        #expect(confirmation(#"{"status":"ok","data":"secret"}"#) == "confirmed secret")
        #expect(confirmation(#"{"status":"wait","data":{"requestexpired":true}}"#) == "expired")
        #expect(confirmation(#"{"status":"wait"}"#) == "waiting" && confirmation("garbage") == "waiting")
        #expect(try EduPageSignIn.emailCode(answer: Self.data(#"{"status":"ok"}"#)) == nil)
        #expect(try EduPageSignIn.emailCode(answer: Self.data(#"{"status":"fail","data":{"retryInSeconds":"40"}}"#)) == 40)
        #expect(EduPageSignIn.switchedChild(answer: Self.data("OK")) && !EduPageSignIn.switchedChild(answer: Self.data("ERROR")))
        #expect(EduPageSignIn.isSignedOut(status: 302, location: "https://school-a.edupage.org/login/?err=1", body: Data()))
        #expect(EduPageSignIn.isSignedOut(status: 200, location: nil, body: Self.data(" notlogged\n")))
        #expect(!EduPageSignIn.isSignedOut(status: 200, location: nil, body: Self.data("{}")))
    }

    // MARK: Bracket cutter

    @Test func bracketBalancedCutter() throws {
        let page = Self.data(#"x homeworklist ( {"a":"text with ); and } and \" and [","b":[1,{"c":"]"}]}); later(); homeworklist({"second":1})"#)
        let cut = try #require(EduPageJSON.embedded(page, after: "homeworklist"))
        #expect(String(decoding: cut, as: UTF8.self) == #"{"a":"text with ); and } and \" and [","b":[1,{"c":"]"}]}"#)
        // A call whose argument is not an object is skipped; the next one is taken.
        #expect(EduPageJSON.embedded(Self.data(#"f("x"); f({"ok":1})"#), after: "f(").map { String(decoding: $0, as: UTF8.self) } == #"{"ok":1}"#)
        #expect(EduPageJSON.embedded(Self.data(#"f({"open":[1,2}"#), after: "f(") == nil) // wrong closer
        #expect(EduPageJSON.embedded(Self.data(#"f({"never":"closed"#), after: "f(") == nil)
        #expect(EduPageJSON.embedded(Self.data("f(" + String(repeating: "[", count: 100) + String(repeating: "]", count: 100) + ")"), after: "f(") == nil)
        #expect(EduPageJSON.embedded(Self.data("nothing here"), after: "f(") == nil)
        #expect(EduPageJSON.embedded(Self.data("f(x"), after: "f(") == nil)
        // Multi-byte text before and inside does not shift the cut.
        let slovak = Self.data(#"Známky: ž š č homeworklist({"name":"Úloha – čítanie )"})"#)
        let object = try EduPageJSON.embeddedObject(slovak, call: "homeworklist")
        #expect(object["name"] as? String == "Úloha – čítanie )")
    }

    // MARK: Grades

    static let gradesPage = #"""
    <html><script>var x = "znamkyStudentViewer(";
    $j(function(){ initZnamkovanieSettings({"obdobia":{}}); znamkyStudentViewer({"studentid":"111","predmety":{"10":{"p_meno":"Matematika","p_skratka":"MAT"},"11":{"p_meno":"Fyzika"},"12":{"p_skratka":"INF"}},
    "vsetkyUdalosti":{"edupage":{"1":{"UdalostID":"1","p_meno":"Písomka (1)","p_typ_udalosti":"1","p_vaha":"40"},"2":{"p_meno":"Projekt","p_typ_udalosti":"3","p_vaha_body":"20","p_vaha":"20"},"3":{"p_typ_udalosti":"2"},"4":{"p_typ_udalosti":"1","PredmetID":"12"}}},
    "vsetkyZnamky":[
     {"znamkaid":"g1","data":"1","datum":"2026-10-01 10:00:00","predmetid":"10","udalostid":"1","provider":"edupage"},
     {"znamkaid":"g2","data":"1,5","datum":"2026-10-02 10:00:00","predmetid":"10","udalostid":"1","provider":"edupage"},
     {"znamkaid":"g3","data":"2\u00a0(horšie)","datum":"2026-10-03","predmetid":"10","udalostid":"1","provider":"edupage"},
     {"znamkaid":"g4","data":"2-","datum":"2026-10-04","predmetid":"10","udalostid":"1"},
     {"znamkaid":"g5","data":"výborne","datum":"2026-10-05","predmetid":"10","udalostid":"1"},
     {"znamkaid":"g6","data":"15","datum":"2026-10-06","predmetid":"11","udalostid":"2"},
     {"znamkaid":"g7","data":"85","datum":"2026-10-07","predmetid":"11","udalostid":"3"},
     {"znamkaid":"g8","data":"18","datum":"2026-10-08","predmetid":"10","udalostid":"2"},
     {"znamkaid":"g9","data":"30","datum":"2026-10-09","predmetid":"11","udalostid":"2"},
     {"znamkaid":"g10","data":"3","datum":"2026-10-10","predmetid":"vsetky","udalostid":"4"},
     {"znamkaid":"g11","data":"1","datum":"bad","predmetid":"10"},
     {"znamkaid":"g1","data":"5","datum":"2026-10-01","predmetid":"10"}
    ]}); });</script></html>
    """#

    @Test func gradesMarksPointsAndWhatIsLeftOut() throws {
        let result = try EduPageGrades.result(page: Self.data(Self.gradesPage), studentID: "111")
        let byID = Dictionary(uniqueKeysWithValues: result.grades.map { ($0.externalID, $0) })
        #expect(byID["g1"]?.valueHundredths == 100 && byID["g1"]?.weightHundredths == 200 && byID["g1"]?.title == "Písomka (1)")
        #expect(byID["g2"]?.valueHundredths == 150 && byID["g3"]?.valueHundredths == 200)
        #expect(byID["g1"]?.date == Fixture.date("2026-10-01"))
        // Physics has no marks: points with a maximum become percent, a value without one is taken as percent.
        #expect(byID["g6"]?.valueHundredths == 7500 && byID["g6"]?.weightHundredths == 100)
        #expect(byID["g7"]?.valueHundredths == 8500)
        // The subject comes from the event when the grade says "vsetky"; its name from the short name.
        #expect(byID["g10"]?.subjectID == "INF")
        #expect(Set(result.grades.map(\.externalID)) == ["g1", "g2", "g3", "g6", "g7", "g10"])
        // g4 "2-", g5 a word, g8 points in a subject with marks, g9 more points than the maximum, g11 no date.
        #expect(result.leftOut == 5)
        #expect(result.subjects.map(\.name) == ["Matematika", "Fyzika", "INF"])
        #expect(throws: EduPageError.wrongChild) { try EduPageGrades.result(page: Self.data(Self.gradesPage), studentID: "222") }
        #expect(throws: EduPageError.unreadable) { try EduPageGrades.result(page: Self.data("<html>no data</html>")) }
        #expect(EduPageGrades.mark("1.") == nil && EduPageGrades.mark("½") == nil && EduPageGrades.mark("-1") == nil && EduPageGrades.mark("10") == 1000)
    }

    /// B5, M5, LOW: a page without `studentid` for a set child is refused; weight 0 and grades without their event row are left
    /// out (a "3" could be a mark or points).
    /// A weight no count can be ("1e300", a JSON 1e300, "-1e300") leaves the grade out, counted, never a crash; "nan" and "inf"
    /// are no numbers, so the weight is the default one (as a missing one; the Kotlin twin reads them the same way).
    @Test func hugeAndNonNumberWeightsAreLeftOut() throws {
        let weights = [#""1e300""#, #""nan""#, #""inf""#, "1e300", #""-1e300""#]
        let events = weights.enumerated().map { #""e\#($0.offset)":{"p_typ_udalosti":"1","p_vaha":\#($0.element)}"# }
            + [#""ok":{"p_typ_udalosti":"1","p_vaha":"20"}"#, #""pts":{"p_typ_udalosti":"3","p_vaha_body":"1e-300"}"#]
        let rows = (weights.indices.map { "e\($0)" } + ["ok", "pts"]).enumerated().map {
            #"{"znamkaid":"\#($0.offset)","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"\#($0.element)"}"#
        }
        let page = Self.data(#"znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{\#(events.joined(separator: ","))}},"vsetkyZnamky":[\#(rows.joined(separator: ","))]})"#)
        let result = try EduPageGrades.result(page: page)
        #expect(result.grades.map { "\($0.externalID) \($0.weightHundredths)" } == ["1 100", "2 100", "5 100"])
        #expect(result.leftOut == 4)
    }

    @Test func refusedPagesAndLeftOutGrades() throws {
        let page = Self.data(#"znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{"e":{"p_typ_udalosti":"1","p_vaha":"0"},"f":{"p_typ_udalosti":"1"}}},"vsetkyZnamky":[{"znamkaid":"1","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"e"},{"znamkaid":"2","data":"3","datum":"2026-12-01","predmetid":"m"},{"znamkaid":"3","data":"1","datum":"2026-12-02","predmetid":"m","udalostid":"f"}]})"#)
        let result = try EduPageGrades.result(page: page)
        #expect(result.grades.map(\.externalID) == ["3"] && result.leftOut == 2)
        #expect(throws: EduPageError.wrongChild) { try EduPageGrades.result(page: page, studentID: "111") }
        #expect(throws: EduPageError.wrongChild) {
            try EduPageHomework.result(page: Self.data(#"homeworklist({"homeworks":[]})"#), studentID: "111")
        }
    }

    /// M6: a page that names the call many times before the real one stops after 64 tries instead of cutting every occurrence.
    @Test func cutterTriesAreCapped() {
        let decoys = String(repeating: "homeworklist(\"x\") ", count: 70)
        #expect(EduPageJSON.embedded(Self.data(decoys + #"homeworklist({"a":1})"#), after: "homeworklist") == nil)
        let few = String(repeating: "homeworklist(\"x\") ", count: 10)
        #expect(EduPageJSON.embedded(Self.data(few + #"homeworklist({"a":1})"#), after: "homeworklist") != nil)
    }

    // MARK: Homework

    static let homeworkPage = #"""
    <script>homeworklist({"studentid":"111","homeworks":[
     {"homeworkid":"h1","typ":"hw","name":"Read pages 10-12","details":"Chapter 2\nand 3","dateto":"2026-12-16","predmetid":"10","predmet_meno":"Matematika"},
     {"homeworkid":"h2","typ":"projekt","name":"Poster","predmetid":"11"},
     {"homeworkid":"h3","typ":"lesson|exam","name":"Unit test","dateto":"2026-12-18 00:00:00","predmetid":"10"},
     {"homeworkid":"h4","typ":"hw|oexam","name":"Oral","datefrom":"2026-12-19"},
     {"homeworkid":"h5","typ":"etest","name":"Quiz without date"},
     {"homeworkid":"h6","typ":"lesson","name":"Lesson plan"},
     {"homeworkid":"h7","typ":"hw","name":"Gone","stav":"d"},
     {"homeworkid":"h8","typ":"strange","name":"Unknown type"},
     {"homeworkid":"h9","typ":"hw","name":"   "}
    ]});</script>
    """#

    @Test func homeworkTestsAndProjects() throws {
        let result = try EduPageHomework.result(page: Self.data(Self.homeworkPage))
        #expect(result.tasks.map(\.externalID) == ["h1", "h2"])
        #expect(result.tasks[0].kind == .homework && result.tasks[0].due == Fixture.date("2026-12-16") && result.tasks[0].notes == "Chapter 2\nand 3")
        #expect(result.tasks[1].kind == .assignment && result.tasks[1].due == nil)
        #expect(result.exams.map { "\($0.externalID) \($0.kind.rawValue) \($0.date)" } == ["h3 written 2026-12-18", "h4 oral 2026-12-19"])
        #expect(result.leftOut == 4) // h5 no date, h6 lesson, h8 unknown, h9 no name; h7 deleted is simply not there
        #expect(result.subjects.map(\.name) == ["Matematika"]) // h2 has no subject name: no subject
        #expect(result.tasks[0].subjectID == "Matematika" && result.tasks[1].subjectID == nil)
        #expect(throws: EduPageError.wrongChild) { try EduPageHomework.result(page: Self.data(Self.homeworkPage), studentID: "999") }
    }

    /// Grades and homework added to a class snapshot go through the planner like the timetable.
    @Test func signedInPartsSyncIntoTheTimetable() throws {
        var snapshot = SchoolSnapshot(source: "edupage", scope: "school-a|class:c1", name: "1.A")
        let grades = try EduPageGrades.result(page: Self.data(Self.gradesPage))
        let homework = try EduPageHomework.result(page: Self.data(Self.homeworkPage))
        snapshot.addSubjects(grades.subjects)
        snapshot.addSubjects(homework.subjects)
        snapshot.grades = SchoolPart(items: grades.grades)
        snapshot.tasks = SchoolPart(items: homework.tasks, range: LocalDateRange(start: Fixture.date("2026-12-14"), end: Fixture.date("2027-01-31")))
        snapshot.exams = SchoolPart(items: homework.exams, range: snapshot.tasks?.range)
        #expect(snapshot.subjects.map(\.externalID) == ["Matematika", "Fyzika", "INF"]) // by name, as in the timetable
        var clock = TestClock()
        let id = SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        let plan = try SchoolSyncPlanner.plan(previous: nil, current: snapshot, database: SchoolSyncPlannerTests.empty, timetableID: id)
        let db = try SchoolSyncPlannerTests.apply(plan, to: SchoolSyncPlannerTests.empty, clock: &clock)
        #expect(db.validate().filter { $0.severity == .error }.isEmpty)
        #expect(db.grades.count == 6 && db.tasks.count == 2 && db.exams.count == 2)
        #expect(db.timetables.first?.timeStructure == .freeForm(defaultDurationMinutes: 45))
        let average = GradeAverage.summary(of: GradeAverage.grades(of: id, in: db, period: .all, today: Fixture.date("2026-12-14")))
        #expect(average.subjects.count == 3)
    }
}
