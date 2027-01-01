package sk.simondev.tabula.core.model

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.ais.AISSnapshot
import sk.simondev.tabula.core.ais.AiS2
import sk.simondev.tabula.core.ais.answer
import sk.simondev.tabula.core.ais.sheetOf
import sk.simondev.tabula.core.mais.MAISGradeRow
import sk.simondev.tabula.core.mais.MAISStudentReader
import sk.simondev.tabula.core.mais.MAISStudentTests
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.schedule.AbsenceFixture.subject
import sk.simondev.tabula.core.schoolsync.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.model.StudentToolsModelTests.Companion.grade
import sk.simondev.tabula.core.schedule.AbsenceFixture as F

/** Credits (STUDENT_TOOLS §7): the two optional subject fields, totals, the credit-weighted average, and what school sync writes. */
class CreditsTests {
    private val o = OwnTimetableSyncTests()
    private val m = MAISStudentTests()

    private fun TabulaDatabase.credited(vararg values: Pair<EntityID<Subject>, SubjectCredits?>): TabulaDatabase = values.toMap().let { map ->
        copy(subjects = subjects.map { if (it.id in map) it.withCredits(map[it.id]) else it })
    }
    private fun credits(id: EntityID<Subject>, db: TabulaDatabase) = db.subjects.firstOrNull { it.id == id && !it.isDeleted }?.credits

    // Stored data

    @Test fun oldDataDecodesAndNewKeysRoundTrip() {
        expect("credits" !in String(Fixture.fullDatabase().encoded()))
        val db = F.database().credited(F.math to SubjectCredits(750, true), F.physics to SubjectCredits(500))
        val text = String(db.encoded())
        expect(""""creditsEarned":true,"creditsHundredths":750""" in text)
        expect(""""creditsEarned":false""" !in text) // not earned is stored as no key
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded shouldBe db.canonicalized()
        decoded.subjects.map { it.credits?.hundredths } shouldBe listOf(750, 500, null)
        expect(db.validate().none { it.severity == ValidationIssue.Severity.error })
        // Backup and cloud records carry them.
        val batch = CloudRecordBatch(db.cloudRecords())
        expect(batch.rejected.isEmpty())
        credits(F.math, batch.database) shouldBe SubjectCredits(750, true)
    }

    /**
     * An older build does not know the keys: kept as unknown fields and written back (simulated with names this build does not know either), so a
     * second device on an older version never wipes them.
     */
    @Test fun olderBuildsKeepTheKeys() {
        val text = String(F.database().credited(F.math to SubjectCredits(600, true)).encoded())
            .replace("\"creditsHundredths\":", "\"creditsHundredthsNext\":").replace("\"creditsEarned\":", "\"creditsEarnedNext\":")
        val resaved = String(TabulaDatabase.decode(text.toByteArray()).encoded())
        expect(""""creditsEarnedNext":true""" in resaved && """"creditsHundredthsNext":600""" in resaved)
        expect(EntityFieldCatalog.fieldKeys(EntityType.subject).containsAll(setOf("creditsHundredths", "creditsEarned")))
    }

    @Test fun twoDevicesMergeFieldByField() {
        val base = F.database()
        fun changed(node: ULong, change: Subject.() -> Subject): TabulaDatabase {
            val clock = HybridLogicalClock(node).also { it.receive(base.latestTimestamp, Fixture.now) }
            return base.subject(0) { MutationStamper.stamp(this, change(), clock, Fixture.now) }
        }
        val a = changed(1u) { withCredits(SubjectCredits(600, true)) }
        val b = changed(2u) { copy(name = "Mathematics") }
        val merged = SyncMerge.merge(a, b)
        merged shouldBe SyncMerge.merge(b, a)
        merged.subjects[0].let { it.name to it.credits } shouldBe ("Mathematics" to SubjectCredits(600, true))
    }

    @Test fun damagedValuesAreReportedAndLeftOut() {
        val db = F.database().subject(0) { copy(creditsHundredths = 6001) }.subject(1) { copy(creditsHundredths = -1) }
            .subject(2) { copy(creditsEarned = true) } // earned without credits: nothing
        db.validate().count { it.field == "creditsHundredths" && it.severity == ValidationIssue.Severity.error } shouldBe 2
        expect(db.subjects.all { it.credits == null })
        CreditSummary.totals(F.tt, db) shouldBe null
    }

    /** Credits may be shared (a course property), whether they are earned never. */
    @Test fun shareCarriesCreditsButNeverEarned() {
        fun envelope(json: String) = "1." + Base64URL.encode(ShareDeflate.compress(json.toByteArray()))
        val db = F.database().credited(F.math to SubjectCredits(750, true))
        val payload = ShareExport.makePayload(db, F.tt, includeTasks = false).payload
        expect(750 in payload.subjects.map { it.creditsHundredths })
        val json = String(ShareCodec.canonicalJSON(payload))
        expect(""""cr":750""" in json && "arned" !in json)
        val imported = ShareImport.materialize(ShareCodec.decode(envelope(json)), SequentialIDGenerator(0x5C), HybridLogicalClock(3u), Fixture.now)
        val math = imported.subjects.first { it.name == "Math" }
        math.credits to math.creditsEarned shouldBe (SubjectCredits(750, false) to null)
        // Out of range is refused; a payload without the key (older apps) imports without credits.
        expectThrows<ShareError> { ShareCodec.decode(envelope(json.replace(""""cr":750""", """"cr":6001"""))) }
        expect(ShareCodec.decode(envelope(json.replace(""","cr":750""", ""))).subjects.all { it.creditsHundredths == null })
    }

    // Totals and average

    @Test fun totalsCountEveryLiveSubjectWhateverThePeriod() {
        val db = F.database().credited(F.math to SubjectCredits(600, true), F.physics to SubjectCredits(450), F.chemistry to SubjectCredits(0, true))
        CreditSummary.totals(F.tt, db) shouldBe CreditSummary.Totals(600, 1050)
        CreditSummary.totals(F.other, db) shouldBe null
        CreditSummary.totals(F.tt, db.subject(0) { copy(meta = meta.copy(isDeleted = true)) }) shouldBe CreditSummary.Totals(0, 450)
        // Huge: every subject at the maximum.
        val many = List(500) { Subject(SyncFixture.id(100L + it), Fixture.meta(), F.tt, "S", color = ColorValue.black).withCredits(SubjectCredits(6000, true)) }
        CreditSummary.totals(F.tt, db.copy(subjects = many))?.totalHundredths shouldBe 3_000_000
    }

    @Test fun weightedAverageUsesUnroundedMeansAndLeavesSubjectsWithoutCreditsOut() {
        fun average(db: TabulaDatabase, vararg grades: Grade) = CreditSummary.weightedAverage(grades.asList(), db.subjects).let { it.averageHundredths to it.leftOut }
        val db = F.database().credited(F.math to SubjectCredits(600), F.physics to SubjectCredits(300), F.chemistry to SubjectCredits(0))
        // Math 1/3 (unrounded 0.333…), Physics 2 → (6 × 1/3 + 3 × 2) / 9 = 8/9 = 0.888… → 0.89.
        average(db, grade(1, 0), grade(2, 0), grade(3, 1), grade(4, 2, subject = F.physics)) shouldBe (1 to 0)
        // Math 1.75 × 6 + Physics 3 × 3 = 19.5 / 9 = 2.1666… → 2.17; Chemistry (0 credits) and the unknown subject are left out.
        average(
            db, grade(1, 100), grade(2, 200, weight = 300), grade(3, 300, subject = F.physics), grade(4, 100, subject = F.chemistry),
            grade(5, 100, subject = SyncFixture.id(99)),
        ) shouldBe (217 to 2)
        // No grades, or grades only where there are no credits: no average.
        average(db) shouldBe (null to 0)
        average(db, grade(1, 100, subject = F.chemistry)) shouldBe (null to 1)
        // An exact half rounds up: (1 × 1 + 1 × 2) / 2 hundredths = 1.5 → 2.
        val halves = db.credited(F.math to SubjectCredits(100), F.physics to SubjectCredits(100))
        average(halves, grade(1, 1), grade(2, 2, subject = F.physics)).first shouldBe 2
        // Huge values and damaged grades.
        val huge = db.credited(F.math to SubjectCredits(6000), F.physics to SubjectCredits(6000))
        average(
            huge, grade(1, 100_000, weight = 10_000), grade(2, 100_000, subject = F.physics), grade(3, Int.MAX_VALUE, weight = Int.MAX_VALUE),
        ).first shouldBe 100_000
    }

    // School sync

    @Test fun fillRule() {
        val six = SubjectCredits(600)
        val sixEarned = SubjectCredits(600, true)
        val five = SubjectCredits(500)
        fun rule(stored: SubjectCredits?, written: SubjectCredits?, school: SubjectCredits?) = SchoolSyncPlanner.credits(stored, written, school)
        rule(null, null, six) shouldBe six               // empty: filled
        rule(six, six, sixEarned) shouldBe sixEarned     // as written: updated
        rule(five, six, sixEarned) shouldBe null         // typed: stays
        rule(six, null, sixEarned) shouldBe sixEarned    // no last answer, same number
        rule(five, null, sixEarned) shouldBe null
        rule(six, six, null) shouldBe null               // not read: nothing
        rule(six, five, six) shouldBe null               // nothing to do
    }

    private fun SchoolSnapshot.with(vararg values: Pair<String, SubjectCredits>) = copy(subjects = subjects.map { it.copy(credits = values.toMap()[it.externalID]) })
    private val alg = "code:KX/ALG1"
    private val new = "code:KX/NEW"
    private val che = "code:KX/CHE"

    @Test fun syncFillsUpdatesAndKeepsTypedCredits() {
        val first = o.first.with(alg to SubjectCredits(600), new to SubjectCredits(400))
        val (db, _) = o.sync(null, first, o.database)
        credits(o.algebra.id, db) shouldBe SubjectCredits(600)                     // the student's subject, filled
        o.subjectOf("KX/NEW", db)?.credits shouldBe SubjectCredits(400)            // made by the sync: directly
        db.subjects.first { it.id == o.algebra.id }.name shouldBe o.algebra.name   // nothing else written
        // The school marks it earned: still as the sync wrote it, so it follows.
        val passed = o.first.with(alg to SubjectCredits(600, true))
        val (earned, _) = o.sync(first.keepingUnread(null), passed, db)
        credits(o.algebra.id, earned) shouldBe SubjectCredits(600, true)
        // Not read this time: keepingUnread keeps the last credits, nothing changes.
        o.first.with().keepingUnread(passed).subjects.first { it.externalID == alg }.credits shouldBe SubjectCredits(600, true)
        // The student types another number: the school never changes it again.
        val typed = earned.credited(o.algebra.id to SubjectCredits(500))
        credits(o.algebra.id, o.sync(passed, o.first.with(alg to SubjectCredits(700, true)), typed).first) shouldBe SubjectCredits(500)
    }

    @Test fun secondDeviceReinstallAndDelete() {
        val (synced, _) = o.sync(null, o.first.with(alg to SubjectCredits(600)), o.database)
        // A second phone or a reinstall (no last answer): the same number counts as the sync's, so "earned" follows.
        val passed = o.first.with(alg to SubjectCredits(600, true))
        val (second, _) = o.sync(null, passed, synced)
        credits(o.algebra.id, second) shouldBe SubjectCredits(600, true)
        // Sign Out with Delete clears them only while unchanged.
        val (deleted, _) = o.sync(passed, o.removal, second)
        credits(o.algebra.id, deleted) shouldBe null
        val (kept, _) = o.sync(passed, o.removal, second.credited(o.algebra.id to SubjectCredits(500, true)))
        credits(o.algebra.id, kept) shouldBe SubjectCredits(500, true)
        // Connecting again after Delete fills them again.
        credits(o.algebra.id, o.sync(null, passed, deleted).first) shouldBe SubjectCredits(600, true)
    }

    /**
     * A school subject with credits but no grade and no match (enrolled, or completed without a letter) is made, so the total is right; one with
     * neither credits nor items is not. It stays at the next refresh, goes with Skip and with Sign Out with Delete when nothing of the student's uses it.
     */
    @Test fun creditsOnlySubjectsAreMadeKeptAndRemoved() {
        val base = o.first.with(alg to SubjectCredits(600))
        val first = base.copy(subjects = base.subjects + SchoolSubject("code:KX/ONL", "Len kredity", credits = SubjectCredits(300)) + SchoolSubject("code:KX/NON", "Nič"))
        val made = o.id<Subject>("subject", "code:KX/ONL")
        fun TabulaDatabase.made() = subjects.firstOrNull { it.id == made }
        val (db, plan) = o.sync(null, first, o.database)
        db.made()?.credits shouldBe SubjectCredits(300)
        expect("code:KX/ONL" in plan.unmatchedSubjects.map { it.externalID } && db.subjects.none { it.id == o.id<Subject>("subject", "code:KX/NON") })
        CreditSummary.totals(o.own, db)?.totalHundredths shouldBe 900
        // The next refresh keeps it.
        val stored = first.keepingUnread(null)
        val (again, refresh) = o.sync(stored, first, db)
        expect(again.made()?.isDeleted == false && refresh.deletedSubjects.isEmpty())
        // Skip (the app leaves a skipped subject out of the answer): never made, or gone when nothing uses it.
        val skipped = first.copy(subjects = first.subjects.filter { it.externalID != "code:KX/ONL" })
        o.sync(null, skipped, o.database).first.made() shouldBe null
        o.sync(stored, skipped, again).first.made()?.isDeleted shouldBe true
        // Sign Out with Delete: it goes, unless something of the student's is on it.
        o.sync(stored, o.removal, again).first.made()?.isDeleted shouldBe true
        val own = again.copy(tasks = again.tasks + TaskItem(SyncFixture.id(70), Fixture.meta(), "Esej", subjectID = made, timetableID = o.own))
        val kept = o.sync(stored, o.removal, own).first.made()
        expect(kept?.isDeleted == false && kept.credits == null) // the credits it wrote go, the subject stays
    }

    // A corrected match (review F1): the last answer's credits count where they were written

    /** R1: ALG1 (600) on Algebra, corrected to Sport: Sport has them, Algebra no more; Delete then clears Sport. */
    @Test fun r1CorrectedMatchMovesTheCredits() {
        val first = o.first.with(alg to SubjectCredits(600))
        val (connected, before) = o.sync(null, first, o.database)
        val stored = first.keepingUnread(null)
        val (db, plan) = o.sync(stored, first, connected, before.subjectMatches + (alg to o.sport.id), setOf(alg))
        credits(o.algebra.id, db) shouldBe null
        credits(o.sport.id, db) shouldBe SubjectCredits(600)
        CreditSummary.totals(o.own, db)?.totalHundredths shouldBe 600
        val (deleted, _) = o.sync(stored, o.removal, db, plan.subjectMatches)
        listOf(o.sport.id, o.algebra.id).map { credits(it, deleted) } shouldBe listOf(null, null)
    }

    /** R2: ALG1 600 on Algebra, CHE 500 on Chemistry, CHE corrected onto Algebra: Algebra 1100, Chemistry none. */
    @Test fun r2TwoSchoolSubjectsOnOne() {
        val first = o.first.with(alg to SubjectCredits(600), che to SubjectCredits(500))
        val (connected, before) = o.sync(null, first, o.database)
        credits(o.chemistry.id, connected) shouldBe SubjectCredits(500)
        val (db, plan) = o.sync(first.keepingUnread(null), first, connected, before.subjectMatches + (che to o.algebra.id), setOf(che))
        credits(o.algebra.id, db) shouldBe SubjectCredits(1100)
        credits(o.chemistry.id, db) shouldBe null
        // Nothing is frozen: the school marks CHE earned, Algebra follows (earned when both are).
        val later = o.first.with(alg to SubjectCredits(600, true), che to SubjectCredits(500, true))
        credits(o.algebra.id, o.sync(first, later, db, plan.subjectMatches).first) shouldBe SubjectCredits(1100, true)
    }

    /** R4: a subject made by Add as New, later matched to the student's own one: its credits move there, the made one goes. */
    @Test fun r4MadeSubjectMatchedLater() {
        val first = o.first.with(new to SubjectCredits(400))
        val made = o.id<Subject>("subject", new)
        val (connected, before) = o.sync(null, first, o.database)
        credits(made, connected) shouldBe SubjectCredits(400)
        val (db, _) = o.sync(first.keepingUnread(null), first, connected, before.subjectMatches + (new to o.history1.id), setOf(new))
        credits(o.history1.id, db) shouldBe SubjectCredits(400)
        credits(made, db) shouldBe null
        CreditSummary.totals(o.own, db)?.totalHundredths shouldBe 400
    }

    /** R5: device A corrects ALG1 to Sport; device B still has the old match (Algebra) and refreshes after A's data arrived. */
    @Test fun r5SecondDeviceWithTheOldMatch() {
        val first = o.first.with(alg to SubjectCredits(600))
        val (base, basePlan) = o.sync(null, first, o.database)
        val stored = first.keepingUnread(null)
        val (a, _) = o.sync(stored, first, base, basePlan.subjectMatches + (alg to o.sport.id), setOf(alg))
        // B: A's data (cloud), its own last answer and its old map.
        val (b, bPlan) = o.sync(stored, first, a, basePlan.subjectMatches)
        credits(o.algebra.id, b) shouldBe null
        credits(o.sport.id, b) shouldBe SubjectCredits(600)
        bPlan.subjectMatches[alg] shouldBe o.sport.id
        // B had not received A's clearing yet: it clears Algebra itself.
        val (b2, _) = o.sync(stored, first, a.credited(o.algebra.id to SubjectCredits(600)), basePlan.subjectMatches)
        credits(o.algebra.id, b2) shouldBe null
        CreditSummary.totals(o.own, b2)?.totalHundredths shouldBe 600
    }

    // Connectors

    @Test fun maisRowsGiveCreditsAlsoWithoutAGrade() {
        val rows = MAISStudentReader.gradesPage(m.winter.toByteArray(), m.owner).rows
        fun result(rows: List<MAISGradeRow>) = MAISStudentReader.result(rows, emptyMap(), emptySet(), emptyList(), m.today)
        result(rows).subjects.associate { it.name to it.credits } shouldBe mapOf(
            "Algebra 1" to SubjectCredits(600, true),            // B
            "Fyzika 1" to SubjectCredits(500),                   // FX
            "Dejiny vedy" to SubjectCredits(300),                // no result yet
            "Telesná výchova 1" to SubjectCredits(100, true),    // completed, no letter
            "Seminár" to SubjectCredits(200, true),              // "Z"
        )
        // A subject repeated in a later term is one subject, earned once a row earned it.
        val failed = MAISGradeRow("5002", rows[0].subject, 600, "FX", 400, isWithoutLetter = false, isCompleted = false, detailID = null)
        result(listOf(failed, rows[0])).subjects.map { it.credits } shouldBe listOf(SubjectCredits(600, true))
    }

    /**
     * RISKS #157: credits of a term not read stay. A subject "completed without a letter" in a fourth term (no grade to carry it) is carried once;
     * with every term of the picker read, a subject the student was deregistered from goes.
     */
    @Test fun creditsOfTermsNotReadStay() {
        val four = listOf("4001" to "2025/2026 ZS", "4002" to "2025/2026 LS", "5001" to "2026/2027 ZS", "5002" to "2026/2027 LS")
        val old = SchoolSubject("code:KZ/TV1/20", "Telesná výchova", credits = SubjectCredits(100, true))
        val algebra = SchoolSubject("code:KX/ALG1/21", "Algebra 1", credits = SubjectCredits(600))
        val previous = SchoolSnapshot("mais", "s", "M", listOf(old, algebra), grades = SchoolPart(emptyList()))
        fun read(options: List<Pair<String, String>>): List<SchoolSubject> {
            fun page(term: String, rows: List<String> = emptyList()) = m.ok("mojePredmetyStudia.mais", m.grades(term, rows, options))
            val server = m.Server(
                m.gradesKey to page("5001", listOf(m.row("(KX) Algebra 1 (KX/ALG1/21)", "6", "B (1.5)", null))),
                "POST mojePredmetyStudia.mais oarksId=5002" to page("5002"), "POST mojePredmetyStudia.mais oarksId=4002" to page("4002"),
            )
            return m.run(server, previous).snapshot("s", "M").subjects
        }
        val carried = read(four)
        carried.filter { it.externalID == old.externalID } shouldBe listOf(old)
        carried.filter { it.externalID == algebra.externalID }.map { it.credits } shouldBe listOf(SubjectCredits(600, true))
        expect(read(four.drop(1)).none { it.externalID == old.externalID })
    }

    @Test fun ais2GivesCreditsAlsoWithoutAGrade() {
        val read = AiS2.decodeGrades(
            answer(
                """[{"predmetSkratka":"A","kredit":5,"hodnotenieKod":"E","hodnotenieDatum":"05.02.2027"},
                {"predmetSkratka":"B","kredit":6,"hodnotenieKod":"FX","hodnotenieDatum":"05.02.2027"},
                {"predmetSkratka":"C","kredit":4,"hodnotenieKod":null},{"predmetSkratka":"D","kredit":2,"hodnotenieKod":"Z"}]""",
            ),
            sheetOf("2026/2027"),
        )
        read.part.items.size shouldBe 2
        read.subjects.map { it.credits } shouldBe listOf(SubjectCredits(500, true), SubjectCredits(600), SubjectCredits(400), SubjectCredits(200, true))
    }

    /** AiS2 reads one year sheet: credited subjects of earlier years are carried (Swift: `AISAppTests`). */
    @Test fun ais2CarriesTheCreditsOfEarlierYears() {
        val current = o.first.copy(source = "ais2")
        val last = current.copy(subjects = current.subjects + SchoolSubject("KX/OLD", "Úvod", credits = SubjectCredits(300, true)) + SchoolSubject("KX/NOCR", "Bez kreditov"))
        for (answer in listOf(current, current.copy(grades = null))) { // Grades off: only exam dates were read, the older credits still stay
            (AISSnapshot.carryingCredits(answer, last).subjects - answer.subjects.toSet()).map { it.externalID } shouldBe listOf("KX/OLD")
        }
        AISSnapshot.carryingCredits(current, last.copy(scope = "another")) shouldBe current // another person's answer carries nothing
    }
}
