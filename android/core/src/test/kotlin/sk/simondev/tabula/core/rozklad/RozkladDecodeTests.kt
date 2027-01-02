package sk.simondev.tabula.core.rozklad

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.characterCount

/**
 * SCHOOL_SYNC_ROZKLAD §2, §5a: the group list and the lessons as ПС-Розклад sends them, in UTF-8 and windows-1251, its error codes, and hostile
 * answers. Fixtures (Tests/Fixtures/rozklad) are invented in the shape of the public answers.
 */
class RozkladDecodeTests {
    companion object {
        fun fixture(name: String): ByteArray = RepositoryFile.file("Packages/TimetableCore/Tests/Fixtures/rozklad/$name").readBytes()
        fun lessons(name: String = "lessons.json") = RozkladLessons.read(RozkladAnswer(fixture(name)))
        fun read(text: String) = RozkladLessons.read(RozkladAnswer(text.toByteArray()))
        fun list(text: String) = RozkladGroup.list(RozkladAnswer(text.toByteArray()))
    }

    private fun items(rows: String) = """{"psrozklad_export":{"roz_items":[$rows],"code":"0"}}"""

    @Test fun groupListByDepartment() {
        val groups = RozkladGroup.list(RozkladAnswer(fixture("groups.json")))
        groups.map { it.name } shouldBe listOf("КН-21", "КН-22", "ПМ-11", "КН-21з", "Аспіранти 1 курс") // a bad ID and an empty name are dropped
        groups.map { it.id } shouldBe listOf("-1021", "-1022", "-1111", "-2021", "7")
        groups[3].department shouldBe "Заочна форма навчання"
        RozkladGroup.search(groups, "кн 21").map { it.name } shouldBe listOf("КН-21", "КН-21з")
        RozkladGroup.search(groups, "курс").map { it.name } shouldBe listOf("Аспіранти 1 курс")
        RozkladGroup.search(groups, " ").size shouldBe groups.size
        failsWith(RozkladError.NotPublished) { RozkladGroup.list(RozkladAnswer(fixture("nothing-found.json"))) }
        failsWith(RozkladError.NotPublished) { list("""{"psrozklad_export":{"departments":[],"code":"0"}}""") }
        // A number where the servers write text is still read.
        list("""{"psrozklad_export":{"departments":[{"name":1,"objects":[{"name":"А-1","ID":-5}]}],"code":0}}""") shouldBe listOf(RozkladGroup("-5", "А-1", "1"))
    }

    @Test fun lessonsWithTheirTraps() {
        val answer = lessons()
        expect(answer.`object` == "КН-21" && answer.lessons.size == 13 && answer.unreadable == 1) // 31.13.2027 is no date
        answer.lessons[0] shouldBe RozkladLesson(
            date("2027-03-17"), 1, time("08:30"), time("09:50"), subject = "Вища математика", kind = "Л", teacher = "Зразкова Олена Петрівна", room = "ауд. 101",
        )
        expect(answer.lessons[2].group == "підгр. 1" && answer.lessons[3].group == "підгр. 2")
        expect(answer.lessons[4].cancelled)
        // A substitution names the substitute; a moved lesson its new room; co-teachers are joined.
        answer.lessons[5].teacher shouldBe "Тестовий В.М."
        expect(answer.lessons[6].room == "корп. 2 / 204" && answer.lessons[6].teacher == "Прикладенко Іван Васильович, Зразкова О.П.")
        expect(answer.lessons[6].start == null && answer.lessons[6].end == null) // 00:00-00:00
        // Only an https link is kept; the meeting code in comment4link is never read.
        expect(answer.lessons[7].link == "https://meet.example/j/123?pwd=invented" && answer.lessons[8].link == null)
        answer.lessons[8].subject shouldBe "Практика" // a reservation without a title
        expect(answer.lessons[10].half == "1 півпара" && answer.lessons[11].start == null)
    }

    @Test fun windows1251AndUTF8ReadTheSame() {
        val utf8 = lessons("small-utf8.json")
        val bytes = fixture("small-1251.json")
        expect('\uFFFD' in String(bytes)) // really not UTF-8
        // Not UTF-8: read as windows-1251.
        lessons("small-1251.json") shouldBe utf8
        // A UTF-8 BOM is dropped.
        RozkladLessons.read(RozkladAnswer(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + fixture("small-utf8.json"))) shouldBe utf8
        utf8.lessons[0].let { listOf(it.subject, it.teacher, it.room) } shouldBe listOf("Інформатика — вступ «базовий»", "Їжакевич Євген Ґудзенко", "№ 5")
        // Every byte of windows-1251 maps (0x98 is unassigned).
        RozkladAnswer.windows1251(ByteArray(256) { it.toByte() }).length shouldBe 256
        val some = intArrayOf(0xC0, 0xFF, 0xA5, 0xB4, 0xAA, 0xBA, 0xAF, 0xBF, 0xB2, 0xB3, 0xB9, 0x98)
        RozkladAnswer.windows1251(ByteArray(some.size) { some[it].toByte() }) shouldBe "АяҐґЄєЇїІі№\uFFFD"
        // Bytes that are valid UTF-8 ("а") and windows-1251 ("Р°") at once: UTF-8 wins (there is no header to say otherwise).
        list("""{"psrozklad_export":{"departments":[{"name":"x","objects":[{"name":"а","ID":"-1"}]}],"code":"0"}}""").first().name shouldBe "а"
    }

    @Test fun codesSayWhatTheUserCanDo() {
        lessons("nothing-found.json") shouldBe RozkladLessons(null, emptyList())
        fun code(value: String) = """ {"psrozklad_export": { "error": { "error_message": "…", "errorcode": "$value"} ,  "code" : "$value"}}"""
        val cases = listOf("-1", "-2", "-3").map { it to RozkladError.NotReady } + listOf("-5", "-7", "-8", "-100", "-200").map { it to RozkladError.Busy } +
            ("-90" to RozkladError.GroupNotFound) + listOf("-6", "-60", "-70", "-80", "12", "x", "1e9").map { it to RozkladError.Unreadable }
        for ((value, error) in cases) {
            failsWith(error) { read(code(value)) }
            failsWith(error) { list(code(value)) }
        }
        // Only the error object's code, or no code at all but an error object: still an error.
        failsWith(RozkladError.Busy) { read("""{"psrozklad_export":{"error":{"errorcode":"-8"}}}""") }
        failsWith(RozkladError.Unreadable) { read("""{"psrozklad_export":{"error":{}}}""") }
        // Code 0 without a list is a broken answer, not "no lessons".
        failsWith(RozkladError.Unreadable) { read("""{"psrozklad_export":{"code":"0"}}""") }
        expect(read(items("")).lessons.isEmpty())
    }

    @Test fun webPagesAndBrokenAnswersAreUnreadable() {
        val broken = listOf(
            "", " ", "<html><body>ПС-Розклад-експорт</body></html>", "<!DOCTYPE html><title>Just a moment...</title>", "null", "[]", "{}", """{"other":{}}""",
            """{"psrozklad_export":"x"}""", """{"psrozklad_export":{"roz_items":"x","code":"0"}}""", """{"psrozklad_export":{"roz_items":[1,2],"code":"0"}}""",
            """{"psrozklad_export":{"roz_items":[{"date":"01.04.2027"}""", """{"psrozklad_export":{"roz_items":[{"date":NaN}],"code":"0"}}""", "\uFEFF<html>",
        )
        for (text in broken) failsWith(RozkladError.Unreadable) { read(text) }
        // A byte-order mark and raw line breaks inside a title are read.
        val raw = "\uFEFF {\"psrozklad_export\": { \"roz_items\": [{\"object\":\"КН-21\",\"date\":\"01.04.2027\",\"lesson_time\":\"08:30-09:50\",\"title\":\"Вища\nматематика\tI\"}], \"code\":\"0\"}}"
        read(raw).lessons.first().subject shouldBe "Вища математика I"
        // Rows of two different groups cannot be tied to the asked one.
        failsWith(RozkladError.Unreadable) { read(items("""{"object":"КН-21","date":"01.04.2027"},{"object":"КН-22","date":"01.04.2027"}""")) }
    }

    @Test fun datesAndTimes() {
        for (text in listOf("01.04.2027", " 1.4.2027 ")) RozkladLessons.date(text) shouldBe date("2027-04-01")
        for (bad in listOf("31.02.2027", "2027-04-01", "01.04.27", "01.04", "01.04.1999", "aa.bb.cccc", "01.04.2027.", "-1.04.2027", "01.04.２０２７")) {
            expect(RozkladLessons.date(bad) == null, bad)
        }
        for (text in listOf("08:30-09:50", "8:30 - 9:50")) RozkladLessons.times(text) shouldBe (time("08:30") to time("09:50"))
        for (bad in listOf("00:00-00:00", "", "10:00-09:00", "10:00", "25:00-26:00", "10:00-10:00", "a-b", "10:00-11:00-12:00")) {
            expect(RozkladLessons.times(bad) == null, bad)
        }
    }

    /**
     * Caps on bytes, rows and nesting; duplicate keys, huge strings and 100 000 items end in a clear error or a capped value, never a crash; work
     * stays linear.
     */
    @Test fun hostileAnswersStayWithinCaps() {
        failsWith(RozkladError.TooLarge) { RozkladLessons.read(RozkladAnswer(ByteArray(RozkladAnswer.maxBytes + 1))) }
        fun many(item: String, count: Int) = List(count) { item }.joinToString(",")
        val item = """{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":"М"}"""
        // The first is over the byte cap already, the second only over the row cap.
        failsWith(RozkladError.TooLarge) { read(items(many(item, 100_000))) }
        failsWith(RozkladError.TooLarge) { read(items(many("{}", 100_000))) }
        failsWith(RozkladError.TooLarge) { read(items(many(item, RozkladLessons.maxLessons + 1))) }
        read(items(many(item, RozkladLessons.maxLessons))).lessons.size shouldBe RozkladLessons.maxLessons
        failsWith(RozkladError.TooLarge) {
            list("""{"psrozklad_export":{"departments":[{"name":"Ф","objects":[${many("""{"name":"Г","ID":"-1"}""", RozkladGroup.maxGroups + 1)}]}],"code":"0"}}""")
        }
        // Deep nesting is refused before any recursive decoder runs.
        failsWith(RozkladError.Unreadable) { read(items("[".repeat(5_000) + "]".repeat(5_000))) }
        // Huge strings are cut to a name's length; a huge link is dropped.
        val huge = "Я".repeat(300_000)
        val cut = read(items("""{"object":"КН-21","date":"01.04.2027","lesson_time":"08:30-09:50","title":"$huge","teacher":"$huge","link":"https://x.example/$huge"}""")).lessons.first()
        expect(cut.subject!!.characterCount <= ShareLimits.maxNameLength && cut.teacher!!.characterCount <= ShareLimits.maxNameLength && cut.link == null)
        // Duplicate keys: one of the values, never a crash.
        val duplicate = """{"psrozklad_export":{"roz_items":[{"object":"КН-21","date":"01.04.2027","date":"02.04.2027","lesson_time":"08:30-09:50","title":"А","title":"Б"}],"code":"0","code":"0"}}"""
        val read = read(duplicate).lessons.first()
        expect(read.subject in listOf("А", "Б") && read.date in listOf(date("2027-04-01"), date("2027-04-02")))
        // Cut off anywhere: an error, never a partial timetable.
        val whole = String(fixture("lessons.json"))
        for (length in 1 until whole.length - 3 step 97) expectThrows<RozkladError>(length) { read(whole.take(length)) }
        // Control and bidi characters never reach a name.
        read(items("{\"object\":\"КН-21\",\"date\":\"01.04.2027\",\"lesson_time\":\"08:30-09:50\",\"title\":\"Мат\\u202eематика\\u0000\"}")).lessons.first().subject shouldBe "Математика"
    }
}
