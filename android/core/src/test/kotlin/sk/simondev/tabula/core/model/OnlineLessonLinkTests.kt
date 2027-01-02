package sk.simondev.tabula.core.model

import java.util.Locale
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.schedule.AbsenceFixture as F
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*

/**
 * `Lesson.link` (DOMAIN_MODEL §3.5, SCHOOL_SYNC §2): the trust-boundary check, the store, backups, cloud records, older builds, the
 * field-level merge, share links (never carried) and what the school-sync planner writes.
 */
class OnlineLessonLinkTests {
    private val meet = "https://meet.example/j/123?pwd=invented"

    private fun TabulaDatabase.seminar(change: Lesson.() -> Lesson) = copy(lessons = lessons.withFirst({ it.id == F.seminar }, change))
    private fun TabulaDatabase.linked(link: String?) = seminar { copy(link = link) }
    private val TabulaDatabase.seminar get() = lessons.first { it.id == F.seminar }

    // Validation

    @Test fun onlyAbsoluteHTTPSLinksPass() {
        val path = "https://meet.example/"
        val kept = listOf(
            meet, "HTTPS://Meet.Example/A", "https://xn--e1afmkfd.xn--j1amh/a", "https://meet.example:8443/x#part",
            path + "a".repeat(OnlineLessonLink.maxBytes - path.length),
        )
        for (text in kept) expect(OnlineLessonLink.validated(text) == text, text)
        val dropped = listOf(
            null, "", "http://meet.example/a", "javascript:alert(1)", "data:text/html,hi", "ftp://meet.example/a",
            "https://meet.example/a b", " https://meet.example/a", "https://meet.example/a\n", "https://meet.example/\u0007",
            "https://meet.example/\u202Ex", "https://meet.example/\u00A0x", path + "a".repeat(OnlineLessonLink.maxBytes + 1 - path.length),
            "https://пример.укр/a", "https://user:pw@meet.example/a", "https://user@meet.example/a",
            "https:///path", "https://", "https:meet.example", "meet.example/j/1",
            // Percent signs and backslashes in the authority (a URL parser would decode or re-read them).
            "https://good.example%40evil.example/", "https://good.example%2Fevil.example/", "https://good%2eexample/",
            "https:/\\meet.example/", "https://evil.example\\@good.example/", "https://meet.example\\path",
            // Host shape: trailing dot, empty label, hyphen at a label's edge, 254 bytes, bad ports and brackets.
            "https://meet.example./a", "https://meet..example/", "https://-meet.example/", "https://meet-.example/",
            "https://" + "a".repeat(249) + ".test/", "https://meet.example:/", "https://meet.example:123456/",
            "https://meet.example:8x/", "https://[::1", "https://[]/", "https://[::1]x/", "https://[g::1]/",
        )
        for (text in dropped) expect(OnlineLessonLink.validated(text) == null, "$text")
        OnlineLessonLink.host(meet) shouldBe "meet.example"
        OnlineLessonLink.host("javascript:alert(1)") shouldBe null
        // The shown host comes from the same parse: lower-cased, IPv6 in brackets, port and path left out, punycode as written.
        val long = "a".repeat(248) + ".test"
        val hosts = mapOf(
            "HTTPS://Meet.Example/A" to "meet.example", "https://[2001:DB8::1]:8443/x" to "[2001:db8::1]", "https://meet.example:443" to "meet.example",
            "https://xn--e1afmkfd.xn--j1amh?x=1" to "xn--e1afmkfd.xn--j1amh", "https://$long/" to long, "https://meet.example#a@b" to "meet.example",
        )
        for ((text, host) in hosts) expect(OnlineLessonLink.validated(text) == text && OnlineLessonLink.host(text) == host, text)
    }

    /** Android's own: neither the phone's language (Turkish "I" → "ı") nor letters outside ASCII ("ſ" is an "S" in another case) change the answer. */
    @Test fun theLanguageOfThePhoneAndOtherLettersChangeNothing() {
        val locale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            OnlineLessonLink.validated("HTTPS://MEET.EXAMPLE/I") shouldBe "HTTPS://MEET.EXAMPLE/I"
            OnlineLessonLink.host("HTTPS://MIT.EXAMPLE/I") shouldBe "mit.example"
        } finally {
            Locale.setDefault(locale)
        }
        for (text in listOf("http\u017F://meet.example/a", "https://meet.example/\uD83D\uDE00", "https://\uD83D\uDE00.example/", "https://m\u0131t.example/")) {
            expect(OnlineLessonLink.validated(text) == null && OnlineLessonLink.host(text) == null, text)
        }
    }

    @Test fun aDamagedStoredLinkIsOnlyAWarning() {
        F.database().linked("javascript:alert(1)").validate().filter { it.field == "link" }.map { it.severity } shouldBe listOf(ValidationIssue.Severity.warning)
        expect(F.database().linked(meet).validate().none { it.field == "link" })
    }

    // Stored data

    @Test fun oldDataDecodesAndTheKeyRoundTripsThroughStoreBackupAndICloud() {
        val old = Fixture.fullDatabase().encoded()
        expect(""""link":""" !in String(old))
        expect(TabulaDatabase.decode(old).lessons.all { it.link == null })
        val db = F.database().linked(meet)
        expect(""""link":"https://meet.example/j/123?pwd=invented"""" in String(db.encoded()))
        expect(""""link":""" !in String(F.database().encoded())) // null = no key
        TabulaDatabase.decode(db.encoded()) shouldBe db.canonicalized()
        val restored = BackupArchive.decode(BackupArchive.make(from = db, createdAt = Fixture.now).encoded()).database()
        restored.seminar.link shouldBe meet
        val batch = CloudRecordBatch(db.cloudRecords())
        expect(batch.rejected.isEmpty())
        batch.database.seminar.link shouldBe meet
    }

    /**
     * An older build does not know the key: kept as an unknown field and written back (simulated with a name this build does not know either),
     * so a second device on an older version never wipes it.
     */
    @Test fun olderBuildsKeepTheKey() {
        val older = TabulaDatabase.decode(asOlderBuild(F.database().linked(meet)))
        expect(older.lessons.all { it.link == null })
        expect(""""linkNext":"https:""" in String(older.encoded()))
        expect("link" in EntityFieldCatalog.fieldKeys(EntityType.lesson))
    }

    /** The database with `link` (value and clock) under a name this build does not know. */
    private fun asOlderBuild(db: TabulaDatabase): ByteArray = String(db.encoded()).also { expect("\"link\":" in it) }.replace("\"link\":", "\"linkNext\":").toByteArray()

    /** Two devices that start from the same data. */
    private class Device(node: ULong, val base: TabulaDatabase) {
        val clock = HybridLogicalClock(node).also { it.receive(base.latestTimestamp, Fixture.now) }
        fun edited(db: TabulaDatabase = base, change: Lesson.() -> Lesson) =
            db.copy(lessons = db.lessons.withFirst({ it.id == F.seminar }) { MutationStamper.stamp(this, change(), clock, Fixture.now) })
    }

    /**
     * An older build merges by JSON key, so the key it does not know (here `linkNext`, with its field clock) is merged like any field: the newer
     * device's link and the older device's note both survive, whichever side merges.
     */
    @Test fun anOlderBuildMergesTheUnknownKeyByItsClock() {
        val newer = Device(1u, F.database()).edited { copy(link = meet) }
        expect(newer.seminar.meta.fieldClocks["link"] != null)
        val older = Device(2u, F.database()).edited { copy(notes = "bring laptop") }
        val remote = TabulaDatabase.decode(asOlderBuild(newer))
        for (merged in listOf(SyncMerge.merge(older, remote), SyncMerge.merge(remote, older))) {
            expect(""""linkNext":"https:""" in String(merged.encoded()))
            merged.seminar.notes shouldBe "bring laptop"
        }
    }

    /**
     * Field-level last writer wins: a link on one device and a note on the other both survive; on the same field the later clock wins,
     * whichever side merges.
     */
    @Test fun twoDevicesMergeFieldByField() {
        val a = Device(1u, F.database()).edited { copy(link = meet) }
        val deviceB = Device(2u, F.database())
        var b = deviceB.edited { copy(notes = "bring laptop") }
        val merged = SyncMerge.merge(a, b)
        merged shouldBe SyncMerge.merge(b, a)
        merged.seminar.let { it.link to it.notes } shouldBe (meet to "bring laptop")
        // Same field: B writes after it saw A's write.
        deviceB.clock.receive(a.latestTimestamp, Fixture.now)
        b = deviceB.edited(b) { copy(link = "https://other.example/x") }
        SyncMerge.merge(a, b).seminar.link shouldBe "https://other.example/x"
        SyncMerge.merge(b, a).seminar.link shouldBe "https://other.example/x"
    }

    /** A meeting link can be private: share links never carry it. */
    @Test fun shareLinksNeverCarryIt() {
        val payload = ShareExport.makePayload(F.database().linked(meet), F.tt, includeTasks = false).payload
        val json = String(ShareCodec.canonicalJSON(payload))
        expect(payload.lessons.isNotEmpty() && "meet.example" !in json && "pwd" !in json)
    }

    // School sync

    private fun weekly(link: String?) = T.snapshot(listOf(T.lesson("c1", 0, Weekday.monday, 0).copy(link = link), T.lesson("c2", 1, Weekday.monday, 1)))
    private fun TabulaDatabase.link(snapshot: SchoolSnapshot, external: String = "c1") = T.lesson(this, snapshot, external)!!.link

    /** The student's own edit, stamped. */
    private fun TabulaDatabase.edited(snapshot: SchoolSnapshot, clock: TestClock, link: String?, external: String = "c1"): TabulaDatabase {
        val id = T.lesson(this, snapshot, external)!!.id
        return copy(lessons = lessons.withFirst({ it.id == id }) { MutationStamper.stamp(this, copy(link = link), clock, Fixture.now) })
    }

    @Test fun theSyncWritesChangesAndClearsTheSchoolsLink() {
        val clock = TestClock()
        val first = weekly(meet)
        var db = T.sync(null, first, T.empty, clock)
        val id = T.lesson(db, first, "c1")!!.id
        id shouldBe SchoolSyncPlanner.id<Lesson>("lesson", "c1", first.source, first.scope) // not part of the ID
        db.link(first) shouldBe meet
        db.link(first, "c2") shouldBe null
        val second = weekly("https://meet.example/j/456")
        T.plan(first, second, db).counts[SchoolSyncKind.lessons] shouldBe SchoolSyncCount(changed = 1)
        db = T.sync(first, second, db, clock)
        T.lesson(db, second, "c1")!!.let { it.link to it.id } shouldBe ("https://meet.example/j/456" to id)
        val third = weekly(null)
        db = T.sync(second, third, db, clock)
        db.link(third) shouldBe null
        // Whatever a connector hands over, only a link that passes the check is stored.
        val hostile = weekly("javascript:alert(1)")
        db = T.sync(third, hostile, db, clock)
        db.link(hostile) shouldBe null
        T.sync(null, hostile, T.empty, clock).link(hostile) shouldBe null
    }

    /**
     * A link the student changed stays while the school's is unchanged or taken away; a new link from the school follows it (as room and
     * teacher).
     */
    @Test fun theStudentsLinkStaysUntilTheSchoolChangesIts() {
        val mine = "https://mine.example/room"
        val clock = TestClock()
        val first = weekly(meet)
        var db = T.sync(null, first, T.empty, clock).edited(first, clock, mine)
        db = T.sync(first, first, db, clock)
        db.link(first) shouldBe mine
        val removed = weekly(null)
        db = T.sync(first, removed, db, clock)
        db.link(removed) shouldBe mine
        val changed = weekly("https://meet.example/new")
        db = T.sync(removed, changed, db, clock)
        db.link(changed) shouldBe "https://meet.example/new"
        // Cleared by the student: stays cleared while the school keeps its link.
        db = T.sync(changed, changed, db.edited(changed, clock, null), clock)
        db.link(changed) shouldBe null
    }

    /**
     * An invalid link from a connector counts as none: it never wipes a link the student set, and it takes the school's own link away only
     * like a removal would.
     */
    @Test fun anInvalidLinkFromAConnectorNeverWipesTheStudentsLink() {
        val mine = "https://mine.example/room"
        val clock = TestClock()
        val first = weekly(meet)
        val connected = T.sync(null, first, T.empty, clock)
        val hostile = weekly("https://good.example%40evil.example/")
        var db = T.sync(first, hostile, connected.edited(first, clock, mine), clock)
        db.link(hostile) shouldBe mine
        // Untouched by the student: the invalid link is a removal of the school's link.
        T.sync(first, hostile, connected, clock).link(hostile) shouldBe null
        // Two invalid answers in a row change nothing.
        val worse = weekly("javascript:alert(1)")
        db = T.sync(hostile, worse, db, clock)
        db.link(worse) shouldBe mine
    }

    /**
     * Lessons that leave a feed's window and come back: with the remembered record, the link follows the school where the school changed it and
     * the student's stays; without one (a snapshot of an older version), a link nobody wrote since the sync made the lesson follows the school
     * and the student's stays (counted as kept).
     */
    @Test fun aReturningLessonWithAndWithoutARecord() {
        fun dated(external: String, subject: Int, on: String, link: String? = null): SchoolLesson {
            val day = date(on)
            return SchoolLesson(external, "s$subject", day.weekday, start = time("08:00"), end = time("09:00"), validity = LocalDateRange(day, day), link = link)
        }
        fun windowed(lessons: List<SchoolLesson>, subjects: List<SchoolSubject>, from: String, to: String) = SchoolSnapshot(
            "calendar", "feed-1", "Feed", subjects, SchoolTimetable(emptyList(), Weekday.workweek, lessons = lessons, range = LocalDateRange(date(from), date(to))),
        )
        val a = dated("a", 0, "2027-01-11")
        for (remembered in listOf(true, false)) {
            val clock = TestClock()
            val first = windowed(
                listOf(a, dated("p", 1, "2027-03-01", "https://meet.example/p"), dated("q", 1, "2027-03-02", "https://meet.example/q")),
                T.subjects.take(2), "2027-01-04", "2027-03-31",
            )
            var db = T.apply(T.plan(null, first, T.empty, today = date("2027-01-04")), T.empty, clock).edited(first, clock, "https://mine.example/q", "q")
            val second = windowed(listOf(a), listOf(T.subjects[0]), "2027-01-11", "2027-01-24")
            db = T.apply(T.plan(first, second, db, today = date("2027-01-11")), db, clock)
            val stored = if (remembered) second.keepingUnread(first) else second
            stored.departed?.lessons?.map { it.externalID }?.sorted().orEmpty() shouldBe if (remembered) listOf("p", "q") else emptyList()
            val third = windowed(
                listOf(dated("p", 1, "2027-03-01", "https://meet.example/p2"), dated("q", 1, "2027-03-02", "https://meet.example/q")),
                listOf(T.subjects[1]), "2027-02-22", "2027-03-07",
            )
            val plan = T.plan(stored, third, db, today = date("2027-02-22"))
            db = T.apply(plan, db, clock)
            // p: the school changed its link while it was away, so it follows; q: the school kept its own, so the student's stays.
            expect(db.link(third, "p") == "https://meet.example/p2" && db.link(third, "q") == "https://mine.example/q", "remembered: $remembered")
            plan.counts[SchoolSyncKind.lessons] shouldBe SchoolSyncCount(changed = 1, kept = if (remembered) 0 else 1)
        }
    }
}
