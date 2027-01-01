package sk.simondev.tabula.core.edupage

import java.util.Base64
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.GradeAverage
import sk.simondev.tabula.core.schedule.GradePeriod
import sk.simondev.tabula.core.schoolsync.*

/** Signed-in pages for the EduPage tests here and in `:logic`, written by hand. */
object EduPagePages {
    const val grades = """
    <html><script>var x = "znamkyStudentViewer(";
    ${'$'}j(function(){ initZnamkovanieSettings({"obdobia":{}}); znamkyStudentViewer({"studentid":"111","predmety":{"10":{"p_meno":"Matematika","p_skratka":"MAT"},"11":{"p_meno":"Fyzika"},"12":{"p_skratka":"INF"}},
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
    """

    const val homework = """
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
    """
}

/**
 * SCHOOL_SYNC §4: sign-in answers, the bracket cutter, grades and homework. Every sample is written by hand from the shapes the open-source
 * clients document (nothing signed in has been tried by us); names and IDs are invented.
 */
class EduPageSignInTests {
    private fun data(text: String) = text.toByteArray()
    private fun eqz(text: String) = data("eqz:" + Base64.getEncoder().encodeToString(data(text)))

    // Login answers

    @Test fun mobileLogin() {
        val accounts = EduPageSignIn.accounts(data("""{"users":[{"userid":"Student111","edupage":"school-a","esid":"abc123","typ":"Student","firstname":"Ana","lastname":"Test","need2fa":"0"},{"userid":"Rodic5","edupage":"school-b","esid":"def","typ":"Rodic","first_name":"Bo","last_name":"Test","need2fa":1},{"userid":"x","edupage":"not a school","esid":"z"}]}"""))
        accounts.map { it.account.school.subdomain } shouldBe listOf("school-a", "school-b")
        accounts[0].session.value shouldBe "abc123"
        accounts[0].account.let { expect(!it.needsSecondFactor && it.firstName == "Ana") }
        accounts[1].account.let { expect(it.needsSecondFactor && it.role == "Rodic" && it.firstName == "Bo") }
        Fixture.roundTrip(EduPageAccount, accounts[1].account) shouldBe accounts[1].account
        failsWith(EduPageError.WrongName) { EduPageSignIn.accounts(data("""{"users":[],"needEdupage":true}""")) }
        failsWith(EduPageError.WrongPassword) { EduPageSignIn.accounts(data("""{"users":[]}""")) }
        failsWith(EduPageError.Captcha) { EduPageSignIn.accounts(data("""{"users":[],"captcha":1}""")) }
        failsWith(EduPageError.Unreadable) { EduPageSignIn.accounts(data("<html>Login</html>")) }
    }

    @Test fun webLoginAndSecondFactor() {
        EduPageSignIn.token(eqz("""{"token":"tok"}""")).value shouldBe "tok"
        failsWith(EduPageError.Unreadable) { EduPageSignIn.token(data("""{"token":""}""")) }
        fun web(text: String) = EduPageSignIn.webLogin(data(text))
        (EduPageSignIn.webLogin(eqz("""{"status":"OK","need2fa":"1","session":"s1"}""")) as EduPageSignIn.WebLogin.NeedsSecondFactor).session?.value shouldBe "s1"
        (web("""{"status":"ok","session":"s2"}""") as EduPageSignIn.WebLogin.SignedIn).session?.value shouldBe "s2"
        failsWith(EduPageError.WrongPassword) { web("""{"status":"fail","err":{"error_id":"BadPassword"}}""") }
        failsWith(EduPageError.WrongName) { web("""{"status":"fail","error":"Unknown user"}""") }
        failsWith(EduPageError.Unreadable) { web("""{"status":"fail","err":{"error_id":"x9"}}""") }
        failsWith(EduPageError.Captcha) { web("""{"status":"fail","error":"Captcha needed"}""") }
        val page = data("<html><script>\n  var props = {\"deviceNames\":[\"Phone\",\"Tablet\"],\"email\":\"a***@x.sk\",\"text\":\"a);b}\"};\n</script>")
        EduPageSignIn.secondFactor(page) shouldBe EduPageSignIn.SecondFactor(listOf("Phone", "Tablet"), "a***@x.sk")
        failsWith(EduPageError.Unreadable) { EduPageSignIn.secondFactor(data("<html></html>")) }
        fun confirmation(text: String) = EduPageSignIn.confirmation(data(text))
        (confirmation("""{"status":"ok","data":"secret"}""") as EduPageSignIn.Confirmation.Confirmed).secret.value shouldBe "secret"
        confirmation("""{"status":"wait","data":{"requestexpired":true}}""") shouldBe EduPageSignIn.Confirmation.Expired
        confirmation("""{"status":"wait"}""") shouldBe EduPageSignIn.Confirmation.Waiting
        confirmation("garbage") shouldBe EduPageSignIn.Confirmation.Waiting
        EduPageSignIn.emailCode(data("""{"status":"ok"}""")) shouldBe null
        EduPageSignIn.emailCode(data("""{"status":"fail","data":{"retryInSeconds":"40"}}""")) shouldBe 40
        expect(EduPageSignIn.switchedChild(data("OK")) && !EduPageSignIn.switchedChild(data("ERROR")))
        expect(EduPageSignIn.isSignedOut(302, "https://school-a.edupage.org/login/?err=1", data("")))
        expect(EduPageSignIn.isSignedOut(200, null, data(" notlogged\n")))
        expect(!EduPageSignIn.isSignedOut(200, null, data("{}")))
    }

    /** Kotlin data classes print every field: nothing that holds a secret or a pupil's name may. */
    @Test fun secretsAndNamesAreNeverPrinted() {
        val signedIn = EduPageSignIn.accounts(data("""{"users":[{"userid":"CANARY-id","edupage":"school-a","esid":"CANARY-session","typ":"Student","firstname":"CANARY-first","lastname":"CANARY-last"}]}"""))[0]
        val secret = EduPageSecret("CANARY-secret")
        val printed = listOf(
            signedIn, signedIn.account, signedIn.session, secret, listOf(secret), EduPageSignIn.WebLogin.SignedIn(secret),
            EduPageSignIn.Confirmation.Confirmed(secret), EduPageRequest.mobileLogin(signedIn.account.school, "CANARY-name", secret),
            EduPageRequest.webLogin(signedIn.account.school, "CANARY-name", secret, secret), EduPageRequest.twoFactorComplete(secret),
            EduPageRequest.switchChild("CANARY-child"),
        ).map { it.toString() }
        printed.filter { "CANARY" in it } shouldBe emptyList()
    }

    // Bracket cutter

    @Test fun bracketBalancedCutter() {
        fun cut(text: String, after: String = "f(") = EduPageJSON.embedded(data(text), after)?.let { String(it) }
        cut("""x homeworklist ( {"a":"text with ); and } and \" and [","b":[1,{"c":"]"}]}); later(); homeworklist({"second":1})""", "homeworklist") shouldBe
            """{"a":"text with ); and } and \" and [","b":[1,{"c":"]"}]}"""
        // A call whose argument is not an object is skipped; the next one is taken.
        cut("""f("x"); f({"ok":1})""") shouldBe """{"ok":1}"""
        cut("""f({"open":[1,2}""") shouldBe null // wrong closer
        cut("""f({"never":"closed"""") shouldBe null
        cut("f(" + "[".repeat(100) + "]".repeat(100) + ")") shouldBe null
        cut("nothing here") shouldBe null
        cut("f(x") shouldBe null
        // Multi-byte text before and inside does not shift the cut.
        EduPageJSON.embeddedObject(data("""Známky: ž š č homeworklist({"name":"Úloha – čítanie )"})"""), "homeworklist")["name"]?.stringValue shouldBe "Úloha – čítanie )"
    }

    // Grades

    @Test fun gradesMarksPointsAndWhatIsLeftOut() {
        val page = data(EduPagePages.grades)
        val result = EduPageGrades.result(page, studentID = "111")
        val byID = result.grades.associateBy { it.externalID }
        // g4 "2-", g5 a word, g8 points in a subject with marks, g9 more points than the maximum, g11 no date.
        byID.keys shouldBe setOf("g1", "g2", "g3", "g6", "g7", "g10")
        result.leftOut shouldBe 5
        byID["g1"] shouldBe SchoolGrade("g1", "Matematika", "Písomka (1)", 100, 200, date("2026-10-01"))
        // Physics has no marks: points with a maximum become percent, a value without one is taken as percent.
        listOf("g2", "g3", "g6", "g7").map { byID[it]?.valueHundredths } shouldBe listOf(150, 200, 7500, 8500)
        byID["g6"]?.weightHundredths shouldBe 100
        // The subject comes from the event when the grade says "vsetky"; its name from the short name.
        byID["g10"]?.subjectID shouldBe "INF"
        result.subjects.map { it.name } shouldBe listOf("Matematika", "Fyzika", "INF")
        failsWith(EduPageError.WrongChild) { EduPageGrades.result(page, studentID = "222") }
        failsWith(EduPageError.Unreadable) { EduPageGrades.result(data("<html>no data</html>")) }
        listOf("1.", "½", "-1", "10").map(EduPageGrades::mark) shouldBe listOf(null, null, null, 1000)
    }

    /**
     * B5, M5, LOW: a page without `studentid` for a set child is refused; weight 0 and grades without their event row are left out (a "3"
     * could be a mark or points).
     */
    @Test fun refusedPagesAndLeftOutGrades() {
        val page = data("""znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{"e":{"p_typ_udalosti":"1","p_vaha":"0"},"f":{"p_typ_udalosti":"1"}}},"vsetkyZnamky":[{"znamkaid":"1","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"e"},{"znamkaid":"2","data":"3","datum":"2026-12-01","predmetid":"m"},{"znamkaid":"3","data":"1","datum":"2026-12-02","predmetid":"m","udalostid":"f"}]})""")
        val result = EduPageGrades.result(page)
        result.grades.map { it.externalID } shouldBe listOf("3")
        result.leftOut shouldBe 2
        failsWith(EduPageError.WrongChild) { EduPageGrades.result(page, studentID = "111") }
        failsWith(EduPageError.WrongChild) { EduPageHomework.result(data("""homeworklist({"homeworks":[]})"""), studentID = "111") }
    }

    /**
     * A weight no count can be ("1e300", a JSON 1e300, "-1e300") leaves the grade out, counted, never a crash; "nan" and "inf" are no numbers,
     * so the weight is the default one (as a missing one; iOS reads them the same way).
     */
    @Test fun hugeAndNonNumberWeightsAreLeftOut() {
        val weights = listOf("\"1e300\"", "\"nan\"", "\"inf\"", "1e300", "\"-1e300\"")
        val events = weights.mapIndexed { index, weight -> """"e$index":{"p_typ_udalosti":"1","p_vaha":$weight}""" } +
            """"ok":{"p_typ_udalosti":"1","p_vaha":"20"}""" + """"pts":{"p_typ_udalosti":"3","p_vaha_body":"1e-300"}"""
        val rows = (weights.indices.map { "e$it" } + "ok" + "pts").mapIndexed { index, event ->
            """{"znamkaid":"$index","data":"2","datum":"2026-12-01","predmetid":"m","udalostid":"$event"}"""
        }
        val result = EduPageGrades.result(
            data("""znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{${events.joinToString(",")}}},"vsetkyZnamky":[${rows.joinToString(",")}]})"""),
        )
        result.grades.map { "${it.externalID} ${it.weightHundredths}" } shouldBe listOf("1 100", "2 100", "5 100")
        result.leftOut shouldBe 4
    }

    /** More weights and values no `Int` holds: left out. */
    @Test fun absurdNumbersAreLeftOut() {
        fun result(event: String, value: String = "2") = EduPageGrades.result(
            data("""znamkyStudentViewer({"predmety":{"m":{"p_meno":"Maths"}},"vsetkyUdalosti":{"edupage":{"e":{$event}}},"vsetkyZnamky":[{"znamkaid":"1","data":"$value","datum":"2026-12-01","predmetid":"m","udalostid":"e"}]})"""),
        )
        for (weight in listOf("1e300", "\"1e300\"", "\"-9e99\"", "1e18")) result(""""p_typ_udalosti":"1","p_vaha":$weight""").let { it.grades.size to it.leftOut } shouldBe (0 to 1)
        result(""""p_typ_udalosti":"2","p_vaha_body":"1e-300"""", "0").grades.map { it.valueHundredths } shouldBe listOf(0)
    }

    /** M6: a page that names the call many times before the real one stops after 64 tries instead of cutting every occurrence. */
    @Test fun cutterTriesAreCapped() {
        fun isFound(decoys: Int) = EduPageJSON.embedded(data("homeworklist(\"x\") ".repeat(decoys) + """homeworklist({"a":1})"""), "homeworklist") != null
        expect(!isFound(70) && isFound(10))
    }

    // Homework

    @Test fun homeworkTestsAndProjects() {
        val result = EduPageHomework.result(data(EduPagePages.homework))
        result.tasks shouldBe listOf(
            SchoolTask("h1", "Matematika", "Read pages 10-12", TaskKind.homework, date("2026-12-16"), "Chapter 2\nand 3"),
            SchoolTask("h2", null, "Poster", TaskKind.assignment, null), // no subject name: no subject
        )
        result.exams.map { "${it.externalID} ${it.kind} ${it.date}" } shouldBe listOf("h3 written 2026-12-18", "h4 oral 2026-12-19")
        result.leftOut shouldBe 4 // h5 no date, h6 lesson, h8 unknown, h9 no name; h7 deleted is simply not there
        result.subjects.map { it.name } shouldBe listOf("Matematika")
        failsWith(EduPageError.WrongChild) { EduPageHomework.result(data(EduPagePages.homework), studentID = "999") }
    }

    /** Grades and homework added to a class snapshot go through the planner like the timetable. */
    @Test fun signedInPartsSyncIntoTheTimetable() {
        val grades = EduPageGrades.result(data(EduPagePages.grades))
        val homework = EduPageHomework.result(data(EduPagePages.homework))
        val range = LocalDateRange(date("2026-12-14"), date("2027-01-31"))
        val snapshot = SchoolSnapshot("edupage", "school-a|class:c1", "1.A").addingSubjects(grades.subjects).addingSubjects(homework.subjects)
            .copy(grades = SchoolPart(grades.grades), tasks = SchoolPart(homework.tasks, range), exams = SchoolPart(homework.exams, range))
        snapshot.subjects.map { it.externalID } shouldBe listOf("Matematika", "Fyzika", "INF") // by name, as in the timetable
        val db = T.sync(null, snapshot, T.empty, TestClock())
        listOf(db.grades.size, db.tasks.size, db.exams.size) shouldBe listOf(6, 2, 2)
        db.timetables.first().timeStructure shouldBe TimeStructure.FreeForm(45)
        GradeAverage.summary(GradeAverage.grades(T.timetableID(snapshot), db, GradePeriod.all, date("2026-12-14"))).subjects.size shouldBe 3
    }
}
