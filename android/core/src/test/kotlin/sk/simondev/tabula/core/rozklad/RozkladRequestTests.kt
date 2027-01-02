package sk.simondev.tabula.core.rozklad

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.rozklad.RozkladRequest.Outcome
import sk.simondev.tabula.core.rozklad.RozkladTimetable.Selection
import sk.simondev.tabula.core.support.DecodingError

/**
 * SCHOOL_SYNC_ROZKLAD §1, §5a: the server address, the only requests the core makes, redirects, and the university's "today". The invented
 * university "Прикладний університет" lives at dekanat.example.
 */
class RozkladRequestTests {
    companion object {
        val university = RozkladUniversity.of("dekanat.example")
    }

    private val range = LocalDateRange(date("2027-03-17"), date("2027-04-27"))
    private val export = "https://dekanat.example/cgi-bin/timetable_export.cgi"

    @Test fun addressesKeepOnlyHostAndPort() {
        for (typed in listOf(
            "dekanat.example", " https://dekanat.example/ ", "https://Dekanat.Example/cgi-bin/timetable_export.cgi?req_type=obj_list",
            "https://dekanat.example/cgi-bin/timetable.cgi?n=700#x", "https://dekanat.example:443/",
        )) expect(RozkladUniversity.of(typed).key == "dekanat.example", typed)
        RozkladUniversity.of("https://rozklad.example:1443/cgi-bin/").key shouldBe "rozklad.example:1443"
        failsWith(RozkladError.NotSecure) { RozkladUniversity.of("http://dekanat.example/cgi-bin/timetable_export.cgi") }
        for (bad in listOf(
            "", "dekanat", "localhost", "https://rozklad.local/", "https://10.0.0.5/", "https://192.168.1.1/", "https://127.0.0.1:8080/",
            "https://169.254.1.1/", "https://010.1.1.1/", "https://[::1]/", "https://user:pass@dekanat.example/", "ftp://dekanat.example/",
            "https://dekanat.example:0/", "https://декана т.example/", "https://dekanat.example/\u202e", "https://x.home.arpa/",
            "https://" + "a".repeat(300) + ".example/", "dekanat.example\nHost: evil.example",
        )) expectThrows<RozkladError>(bad) { RozkladUniversity.of(bad) }
    }

    @Test fun storedServersAreCheckedAgain() {
        Fixture.roundTrip(RozkladUniversity, RozkladUniversity.of("rozklad.example:1443")).key shouldBe "rozklad.example:1443"
        for (bad in listOf(
            """{"host":"localhost"}""", """{"host":"10.1.2.3"}""", """{"host":"dekanat.example/cgi-bin/x?a=1&"}""", """{"host":"dekanat.example","port":70000}""",
        )) expectThrows<DecodingError>(bad) { Fixture.decode(RozkladUniversity, bad) }
        Fixture.roundTrip(Selection, Selection("-1021", "КН-21", setOf("підгр. 2"))).hiddenGroups shouldBe setOf("підгр. 2")
        for (bad in listOf(
            """{"groupID":"-1021&OBJ_ID=1","groupName":"КН-21"}""", """{"groupID":"","groupName":"КН-21"}""", """{"groupID":"-1021","groupName":""}""",
            """{"groupID":"1234567890123","groupName":"КН-21"}""",
        )) expectThrows<DecodingError>(bad) { Fixture.decode(Selection, bad) }
    }

    @Test fun requestsAreBuiltFromTheAllowListOnly() {
        val list = RozkladRequest.groupList(university)
        list.url shouldBe "$export?req_type=obj_list&req_mode=group&show_ID=yes&req_format=json&coding_mode=UTF8"
        expect(list.headers == mapOf("Accept" to "application/json") && list.range == null && "$list" == "GET dekanat.example/cgi-bin/timetable_export.cgi")
        val lessons = RozkladRequest.lessons(university, "-1021", range)
        lessons.url shouldBe "$export?req_type=rozklad&req_mode=group&OBJ_ID=-1021" +
            "&ros_text=separated&begin_date=17.03.2027&end_date=27.04.2027&req_format=json&coding_mode=UTF8"
        lessons.range shouldBe range
        // Every request goes to the export on the chosen server, and nothing else.
        for (request in listOf(list, lessons)) {
            expect(university.owns(request.url) && request.url.startsWith("$export?"))
            val names = request.url.substringAfter('?').split('&').map { it.substringBefore('=') }
            expect(setOf("req_type", "req_mode", "show_ID", "OBJ_ID", "ros_text", "begin_date", "end_date", "req_format", "coding_mode").containsAll(names))
            names.toSet().size shouldBe names.size
        }
        // A group ID from an answer or a stored selection cannot add anything to the query.
        for (bad in listOf(
            "", "-", "12a", "-1021&req_type=obj_list", "-1021#", "%26", "-1021%26x=1", "1021\n", " 1021", "+1021", "--1", "1".repeat(13), "١٢٣", "1021.0", "0x10",
        )) failsWith(RozkladError.GroupNotFound) { RozkladRequest.lessons(university, bad, range) }
        expect(RozkladRequest.isGroupID("7") && RozkladRequest.isGroupID("-123456789012") && !RozkladRequest.isGroupID("-1234567890123"))
    }

    @Test fun rangesAreSixWeeksAtMost() {
        val today = date("2027-03-24")
        val range = RozkladRequest.defaultRange(today)
        expect(range.start == date("2027-03-17") && range.end == date("2027-04-27") && range.dayCount == 42)
        val long = RozkladRequest.lessons(university, "-1021", LocalDateRange(today, today.adding(days = 200)))
        long.range shouldBe LocalDateRange(today, today.adding(days = 41))
        expect("end_date=04.05.2027" in long.url)
        // Across New Year: the year in every date is the date's own.
        val winter = RozkladRequest.lessons(university, "-1021", RozkladRequest.defaultRange(date("2027-12-30")))
        expect("begin_date=23.12.2027&end_date=02.02.2028" in winter.url)
    }

    /** The university's day, not the phone's: counted in Kyiv time across both clock changes (last Sundays of March and October). */
    @Test fun todayIsKyivsDayAcrossClockChanges() {
        expect(RozkladRequest.timeZone.id in listOf("Europe/Kyiv", "Europe/Kiev"))
        for ((day, time, today) in listOf(
            // Winter, UTC+2: 21:59 UTC is still Saturday 27 March, 22:00 is Sunday.
            Triple("2027-03-27", "21:59", "2027-03-27"), Triple("2027-03-27", "22:00", "2027-03-28"),
            // Summer from 28 March 04:00 local, UTC+3: 21:00 UTC is already Monday.
            Triple("2027-03-28", "20:59", "2027-03-28"), Triple("2027-03-28", "21:00", "2027-03-29"),
            // Back to winter on 31 October 2027.
            Triple("2027-10-30", "21:00", "2027-10-31"), Triple("2027-10-31", "21:59", "2027-10-31"), Triple("2027-10-31", "22:00", "2027-11-01"),
            // New Year's Eve: 22:30 UTC is already 2028 in Kyiv.
            Triple("2027-12-31", "22:30", "2028-01-01"),
        )) expect(RozkladRequest.today(Fixture.utc(day, time)) == date(today), "$day $time")
    }

    @Test fun statusAndRedirects() {
        val request = RozkladRequest.lessons(university, "-1021", range)
        request.outcome(200, null) shouldBe Outcome.Answer
        val query = request.url.substringAfter('?')
        val same = "$export?$query"
        request.outcome(302, same) shouldBe Outcome.Redirect(same)
        request.outcome(301, "/cgi-bin/timetable_export.cgi?$query") shouldBe Outcome.Redirect(same)
        // The same parameters in another order are the same request.
        val reordered = "$export?" + query.split('&').reversed().joinToString("&")
        request.outcome(302, reordered) shouldBe Outcome.Redirect(reordered)
        // Following keeps what was asked; anything `outcome` refuses gets no request.
        val next = request.following(Outcome.Redirect(reordered))!!
        expect(next.url == reordered && next.range == request.range && next.groupID == "-1021" && next.headers == request.headers)
        request.following(Outcome.Redirect("$export?req_type=rozklad")) shouldBe null
        request.following(Outcome.Redirect("https://other.example/cgi-bin/timetable_export.cgi?$query")) shouldBe null
        val moved = Outcome.Failure(RozkladError.Moved)
        // Another group, other dates, a parameter more or less, or no query: refused.
        for (changed in listOf(
            query.replace("OBJ_ID=-1021", "OBJ_ID=-1022"), query.replace("17.03.2027", "01.01.2027"), "$query&dep_name=all", query.replace("&ros_text=separated", ""),
            "req_type=rozklad", "",
        )) expect(request.outcome(302, export + if (changed.isEmpty()) "" else "?$changed") == moved, changed)
        request.outcome(302, "http://dekanat.example/cgi-bin/timetable_export.cgi") shouldBe Outcome.Failure(RozkladError.NotSecure)
        for (target in listOf(
            "https://other.example/cgi-bin/timetable_export.cgi?$query", "https://dekanat.example/login", "https://dekanat.example:8443/cgi-bin/timetable_export.cgi",
            "https://user@dekanat.example/cgi-bin/timetable_export.cgi", "$export#f", "https://dekanat.example/cgi-bin/../cgi-bin/timetable_export.cgi", "$export/..%2f",
        )) expect(request.outcome(302, target) == moved, target)
        request.outcome(302, null) shouldBe Outcome.Failure(RozkladError.Unreadable)
        for ((statuses, error) in listOf(
            listOf(401, 403, 404, 410) to RozkladError.NotPublished, listOf(408, 429, 500, 503) to RozkladError.Unreachable, listOf(418, 100) to RozkladError.Unreadable,
        )) for (status in statuses) expect(request.outcome(status, null) == Outcome.Failure(error), status)
    }
}
