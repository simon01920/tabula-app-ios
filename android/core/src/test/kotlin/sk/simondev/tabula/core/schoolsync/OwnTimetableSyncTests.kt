package sk.simondev.tabula.core.schoolsync

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.schoolsync.T.edit
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.theme.PalettePack

/**
 * SCHOOL_SYNC §2 "Into your own timetable": grades and exams of a university that publishes no timetable go into the timetable the student made
 * (typed or from a photo), onto the student's subjects. All names and codes are invented.
 */
class OwnTimetableSyncTests {
    internal val own = EntityID.parse<Timetable>("00000000-0000-0000-0000-0000000000A1")!!
    internal val scope = "truni|c1|student"
    private val today = date("2027-01-10")

    private fun subject(n: Int, name: String, short: String? = null) = Subject(
        EntityID.parse("00000000-0000-0000-0000-" + "$n".padStart(12, '0'))!!, Fixture.meta(), own, name, short, ColorValue.of("#3366CC")!!, defaultTeacher = "Moja poznámka",
    )

    internal val algebra = subject(1, "Algebra 1", "ALG")
    internal val chemistry = subject(2, "Chémia (KX/CHE)")
    internal val history1 = subject(3, "Dejiny")
    private val history2 = subject(4, "dejiny ")
    internal val sport = subject(5, "Šport", "KZ/TV1")

    private fun timetable(id: EntityID<Timetable>, name: String, minutes: Int = 45) = Timetable(id, Fixture.meta(), name, timeStructure = TimeStructure.FreeForm(minutes))
    internal val database = T.empty.copy(timetables = listOf(timetable(own, "Môj rozvrh", 90)), subjects = listOf(algebra, chemistry, history1, history2, sport))

    internal fun grade(code: String, n: Int, value: Int = 150, day: String = "2027-01-08") =
        SchoolGrade("code:$code|term:5001|final#$n", "code:$code", "B", value, 500, date(day))

    private val defaults = mapOf("KX/ALG1" to "Algebra 1", "KX/CHE" to "Chemistry", "KY/DEJ" to "Dejiny", "KX/NEW" to "Nový predmet", "KZ/TV1" to "Telesná výchova")

    internal fun snapshot(grades: List<SchoolGrade>, exams: List<SchoolExam> = emptyList(), names: Map<String, String> = defaults) = SchoolSnapshot(
        "mais", scope, "MAIS", (grades.map { it.subjectID } + exams.mapNotNull { it.subjectID }).distinct().sorted().map { SchoolSubject(it, names[it.drop(5)] ?: it) },
        grades = SchoolPart(grades, if (grades.isEmpty()) null else LocalDateRange(grades.minOf { it.date }, grades.maxOf { it.date })),
        exams = SchoolPart(exams, LocalDateRange(today, date("2029-01-09"))),
    )

    internal val first = snapshot(
        listOf(grade("KX/ALG1", 1), grade("KX/CHE", 1), grade("KY/DEJ", 1), grade("KX/NEW", 1), grade("KZ/TV1", 1)),
        listOf(SchoolExam("e1", "code:KX/ALG1", "Algebra 1", ExamKind.final, date("2027-01-20"))),
    )
    internal val removal = SchoolSnapshot("mais", scope, "MAIS", grades = SchoolPart(emptyList()), exams = SchoolPart(emptyList()))

    private fun plan(
        previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, matches: Map<String, EntityID<Subject>> = emptyMap(),
        corrected: Set<String> = emptySet(), confirmed: Boolean = true, into: EntityID<Timetable> = own,
    ) = SchoolSyncPlanner.planInto(into, previous, current, db, matches, corrected, confirmed, today)

    private fun applied(plan: SchoolSyncPlan, db: TabulaDatabase): TabulaDatabase = T.apply(plan, db, TestClock()).also { T.errors(it) shouldBe emptyList() }

    /** Plans and applies like the app; returns the database and the plan. */
    internal fun sync(
        previous: SchoolSnapshot?, current: SchoolSnapshot, db: TabulaDatabase, matches: Map<String, EntityID<Subject>> = emptyMap(), corrected: Set<String> = emptySet(),
    ): Pair<TabulaDatabase, SchoolSyncPlan> = plan(previous, current, db, matches, corrected).let { applied(it, db) to it }

    internal fun <E> id(kind: String, external: String): EntityID<E> = SchoolSyncPlanner.id(kind, external, "mais", scope)
    private fun gradeID(code: String, n: Int = 1): EntityID<Grade> = id("grade", "code:$code|term:5001|final#$n")
    internal fun subjectOf(code: String, db: TabulaDatabase): Subject? =
        db.grades.firstOrNull { !it.isDeleted && it.id == gradeID(code) }?.let { grade -> db.subjects.firstOrNull { it.id == grade.subjectID } }

    private fun Subject.deleted() = copy(meta = meta.copy(isDeleted = true))
    /** The app deletes a subject's grades with it. */
    private fun TabulaDatabase.deleting(subject: Subject) =
        edit(subject) { deleted() }.copy(grades = grades.map { if (it.subjectID == subject.id) it.copy(meta = it.meta.copy(isDeleted = true)) else it })
    private fun TabulaDatabase.deletingTimetable(index: Int) = copy(timetables = timetables.with(index) { copy(meta = meta.copy(isDeleted = true)) })
    private fun TabulaDatabase.hasTheStudentsSubjects() = database.subjects.forEach { mine -> subjects.first { it.id == mine.id } shouldBe mine }

    // Connect

    @Test fun gradesAndExamsLandOnTheStudentsSubjects() {
        val (db, plan) = sync(null, first, database)
        subjectOf("KX/ALG1", db)?.id shouldBe algebra.id     // by name
        subjectOf("KX/CHE", db)?.id shouldBe chemistry.id    // by the code in the name
        subjectOf("KZ/TV1", db)?.id shouldBe sport.id        // by the code as the short name
        // "Dejiny" twice in the timetable: no match; "Nový predmet": none. Each gets a subject of its own.
        plan.unmatchedSubjects.map { it.externalID } shouldBe listOf("code:KX/NEW", "code:KY/DEJ")
        expect(subjectOf("KY/DEJ", db)!!.id !in listOf(history1.id, history2.id))
        plan.subjectMatches shouldBe mapOf("code:KX/ALG1" to algebra.id, "code:KX/CHE" to chemistry.id, "code:KZ/TV1" to sport.id)
        db.exams.first().let { it.subjectID to it.timetableID } shouldBe (algebra.id to own)
        // The timetable and the student's subjects are as they were; no lesson, bell schedule or second timetable.
        db.timetables shouldBe database.timetables
        expect(db.lessons.isEmpty() && db.bellSchedules.isEmpty())
        db.hasTheStudentsSubjects()
        db.subjects.count { !it.isDeleted } shouldBe 7
    }

    @Test fun anAnswerWithATimetableOrChangesIsRefused() {
        val withTimetable = first.copy(timetable = SchoolTimetable(emptyList(), Weekday.workweek, lessons = emptyList()))
        failsWith(SchoolSyncError.OwnTimetable) { plan(null, withTimetable, database, confirmed = false) }
        failsWith(SchoolSyncError.OwnTimetable) { plan(null, first.copy(changes = SchoolPart(emptyList(), LocalDateRange(today, today))), database, confirmed = false) }
        failsWith(SchoolSyncError.TimetableDeleted) { plan(null, first, database.deletingTimetable(0), confirmed = false) }
    }

    // Refresh

    @Test fun theMatchSurvivesARenameAndANewNamesake() {
        val (connected, kept) = sync(null, first, database)
        // The student renames Algebra and later adds another "Algebra 1".
        val db = connected.edit(algebra) { copy(name = "Lineárna algebra") }.let { it.copy(subjects = it.subjects + subject(9, "Algebra 1")) }
        val next = snapshot(first.grades!!.items + grade("KX/ALG1", 2, 100, "2027-01-09"))
        for (matches in listOf(kept.subjectMatches, emptyMap())) {   // with the kept map, and on a phone without it (found from the stored grades)
            val (after, again) = sync(first, next, db, matches)
            after.grades.first { it.id == gradeID("KX/ALG1", 2) }.subjectID shouldBe algebra.id
            again.subjectMatches["code:KX/ALG1"] shouldBe algebra.id
            after.subjects.first { it.id == algebra.id }.name shouldBe "Lineárna algebra"
        }
        sync(first, next, db, kept.subjectMatches).second.unmatchedSubjects.map { it.externalID } shouldBe listOf("code:KX/NEW", "code:KY/DEJ")
    }

    @Test fun theStudentsChoiceMovesTheGradesAndTheOwnSubjectGoes() {
        val (db, plan) = sync(null, first, database)
        val made = subjectOf("KY/DEJ", db)!!
        val (after, again) = sync(first, first, db, plan.subjectMatches + ("code:KY/DEJ" to history2.id))
        subjectOf("KY/DEJ", after)?.id shouldBe history2.id
        after.subjects.first { it.id == made.id }.isDeleted shouldBe true
        again.unmatchedSubjects.map { it.externalID } shouldBe listOf("code:KX/NEW")
        after.subjects.first { it.id == history2.id } shouldBe history2
        // A second phone (no map) finds the same subject from the moved grade.
        val phone = plan(null, first, after, confirmed = false)
        phone.subjectMatches shouldBe again.subjectMatches
        expect(phone.grades.isEmpty() && phone.subjects.isEmpty() && phone.deletedSubjects.isEmpty())
    }

    @Test fun theStudentsSubjectIsNeverDeletedByTheSync() {
        val (db, _) = sync(null, first, database)
        // The last school grade of Algebra leaves; later the connection is removed with its data.
        val fewer = snapshot(first.grades!!.items.filter { it.subjectID != "code:KX/ALG1" }, first.exams!!.items)
        val (after, _) = sync(first, fewer, db)
        after.subjects.first { it.id == algebra.id } shouldBe algebra
        val (gone, _) = sync(fewer, removal, after)
        expect(gone.grades.all { it.isDeleted } && gone.exams.all { it.isDeleted })
        gone.hasTheStudentsSubjects()
        gone.subjects.count { !it.isDeleted } shouldBe database.subjects.size
        gone.timetables shouldBe database.timetables
    }

    @Test fun aSubjectOrGradeTheStudentDeletedStaysDeleted() {
        val (connected, kept) = sync(null, first, database)
        val made = subjectOf("KX/NEW", connected)!!
        val db = connected.deleting(made).let { all -> all.copy(grades = all.grades.withFirst({ it.subjectID == chemistry.id }) { copy(meta = meta.copy(isDeleted = true)) }) }
        val (after, plan) = sync(first, first, db, kept.subjectMatches)
        expect(after.subjects.first { it.id == made.id }.isDeleted && after.grades.first { it.subjectID == chemistry.id }.isDeleted)
        expect(plan.grades.isEmpty() && plan.subjects.isEmpty())
    }

    @Test fun suspiciousAnswersAskFirst() {
        val (db, _) = sync(null, first, database)
        failsWith(SchoolSyncError.SuspiciousAnswer) { plan(first, snapshot(listOf(grade("KX/ALG1", 1))), db, confirmed = false) }
    }

    /**
     * SCHOOL_SYNC §2 credits: a subject made only for its credits stays while the school lists it, and a blank cell changes nothing; after Skip deleted it,
     * only an explicit "Add as New" brings it back.
     */
    @Test fun aCreditsOnlySubjectSurvivesABlankCellAndComesBackOnAddAsNew() {
        val external = "code:KX/ONL"
        val credits = SubjectCredits(300)
        val listed = first.copy(subjects = first.subjects + SchoolSubject(external, "Len kredity", credits = credits))
        val made: EntityID<Subject> = id("subject", external)
        fun stored(db: TabulaDatabase) = db.subjects.first { it.id == made }
        val (db, _) = sync(null, listed, database)
        stored(db).credits shouldBe credits
        // (a) The cell is blank once: nothing changes, also at the next refresh.
        val blank = listed.copy(subjects = first.subjects + SchoolSubject(external, "Len kredity"))
        val (kept, _) = sync(listed, blank, db)
        for (after in listOf(kept, sync(blank, blank, kept).first)) expect(!stored(after).isDeleted && stored(after).credits == credits)
        // (b) Skip (left out of the answer) deletes it; listed again without a pick it stays deleted.
        val (gone, _) = sync(listed, first, db)
        expect(stored(gone).isDeleted && stored(sync(first, listed, gone).first).isDeleted)
        // "Add as New": the derived ID picked just now brings it back with its credits.
        val (back, _) = sync(first, listed, gone, mapOf(external to made), setOf(external))
        expect(!stored(back).isDeleted && stored(back).credits == credits)
    }

    // Review 2027-01-02

    /**
     * The student corrects a wrong automatic match: the imported items move to the chosen subject (items the student moved one by one stay), and a
     * second phone without the map finds the chosen one.
     */
    @Test fun aCorrectedMatchMovesTheImportedItems() {
        val twoGrades = snapshot(first.grades!!.items + grade("KX/ALG1", 2), first.exams!!.items)
        val (connected, kept) = sync(null, twoGrades, database)
        kept.subjectMatches["code:KX/ALG1"] shouldBe algebra.id
        // The student moves one grade by hand, then says Algebra is another subject of theirs.
        val right = subject(9, "Lineárna algebra")
        val edited = connected.copy(
            subjects = connected.subjects + right, grades = connected.grades.withFirst({ it.id == gradeID("KX/ALG1", 2) }) { copy(subjectID = history1.id) },
        )
        val (db, plan) = sync(twoGrades, twoGrades, edited, kept.subjectMatches + ("code:KX/ALG1" to right.id), corrected = setOf("code:KX/ALG1"))
        subjectOf("KX/ALG1", db)?.id shouldBe right.id
        db.grades.first { it.id == gradeID("KX/ALG1", 2) }.subjectID shouldBe history1.id
        db.exams.first { !it.isDeleted }.subjectID shouldBe right.id
        plan.subjectMatches["code:KX/ALG1"] shouldBe right.id
        plan(null, twoGrades, db, confirmed = false).subjectMatches["code:KX/ALG1"] shouldBe right.id
    }

    /** "None of mine": the derived ID as the choice keeps the school subject apart, also when its own subject does not exist yet. */
    @Test fun noneOfMineIsTheDerivedID() {
        val made = id<Subject>("subject", "code:KX/ALG1")
        val (db, plan) = sync(null, first, database, mapOf("code:KX/ALG1" to made))
        subjectOf("KX/ALG1", db)?.id shouldBe made
        plan.subjectMatches["code:KX/ALG1"] shouldBe made
        db.subjects.first { it.id == algebra.id } shouldBe algebra
    }

    /** A subject the sync made and the student deleted is not asked about again. */
    @Test fun aDeletedOwnSubjectIsNotAskedAboutAgain() {
        val (db, _) = sync(null, first, database)
        sync(first, first, db.deleting(subjectOf("KX/NEW", db)!!)).second.unmatchedSubjects.map { it.externalID } shouldBe listOf("code:KY/DEJ")
    }

    /**
     * Items or subjects of this connection in another timetable: refused until a move step exists (no references across timetables); a refresh in
     * the same timetable is not affected.
     */
    @Test fun itemsInAnotherTimetableAreRefused() {
        val (db, _) = sync(null, first, database)
        val second = T.newID<Timetable>()
        val other = db.copy(timetables = db.timetables + timetable(second, "Druhý"))
        failsWith(SchoolSyncError.ConnectedElsewhere) { plan(first, first, other, into = second) }
        plan(first, first, other).isEmpty shouldBe true
    }

    /**
     * The student deleted the timetable the connection went into (its subjects and grades stay live rows of a dead timetable) and connects again
     * into another one: that is not "elsewhere", and everything lands in the new timetable.
     */
    @Test fun aDeletedTargetTimetableDoesNotBlockConnectingElsewhere() {
        val second = T.newID<Timetable>()
        val db = sync(null, first, database).first.deletingTimetable(0).let { it.copy(timetables = it.timetables + timetable(second, "Nový")) }
        val result = applied(plan(null, first, db, into = second), db)
        val live = result.grades.filter { !it.isDeleted }
        live.size shouldBe first.grades!!.items.size
        expect(live.all { grade -> grade.timetableID == second && result.subjects.first { it.id == grade.subjectID }.let { !it.isDeleted && it.timetableID == second } })
        expect(result.exams.filter { !it.isDeleted }.all { it.timetableID == second })
    }

    // Two phones, removal, where the connection is

    /**
     * Two phones with different choices for one school subject: the last explicit pick moves the items once, then both phones settle on where the
     * items are and write nothing more (both orders).
     */
    @Test fun twoPhonesWithDifferentChoicesSettle() {
        val seminar = subject(6, "Seminár")
        val ethics = subject(7, "Etika")
        val new = "code:KX/NEW"
        for ((firstPick, lastPick) in listOf(seminar.id to ethics.id, ethics.id to seminar.id)) {
            var (db, plan) = sync(null, first, database.copy(subjects = database.subjects + seminar + ethics))
            val maps = arrayOf(plan.subjectMatches, plan.subjectMatches)
            for ((phone, pick) in listOf(firstPick, lastPick).withIndex()) {
                val next = sync(first, first, db, maps[phone] + (new to pick), corrected = setOf(new))
                db = next.first
                maps[phone] = next.second.subjectMatches
            }
            subjectOf("KX/NEW", db)?.id shouldBe lastPick
            repeat(3) { round ->
                for (phone in maps.indices) {
                    val next = sync(first, first, db, maps[phone])
                    expect(next.second.isEmpty, "round $round phone $phone")
                    db = next.first
                    maps[phone] = next.second.subjectMatches
                }
            }
            maps.map { it[new] } shouldBe listOf(lastPick, lastPick)
            subjectOf("KX/NEW", db)?.id shouldBe lastPick
        }
    }

    /**
     * The student changes their mind several times: each explicit pick moves the items (A → B → C → A), and the refresh after it writes nothing.
     */
    @Test fun eachExplicitPickMovesTheItems() {
        val b = subject(6, "Seminár")
        val c = subject(7, "Etika")
        val code = "code:KX/ALG1"
        var (db, plan) = sync(null, first, database.copy(subjects = database.subjects + b + c))
        for (pick in listOf(b.id, c.id, plan.subjectMatches.getValue(code))) {
            val next = sync(first, first, db, plan.subjectMatches + (code to pick), corrected = setOf(code))
            db = next.first
            listOf(subjectOf("KX/ALG1", db)?.id, db.exams.first { !it.isDeleted }.subjectID, next.second.subjectMatches[code]) shouldBe listOf(pick, pick, pick)
            plan = sync(first, first, db, next.second.subjectMatches).second
            plan.isEmpty shouldBe true
        }
    }

    /**
     * Removing the connection with its data works from any live timetable: the items go by ID wherever they are, and so do the subjects the sync made
     * there; the student's subjects stay. A refresh with items is still refused there.
     */
    @Test fun aRemovalIsNotStoppedByAnotherTimetable() {
        val other = T.newID<Timetable>()
        val db = sync(null, first, database).first.let { it.copy(timetables = it.timetables + timetable(other, "Druhý")) }
        failsWith(SchoolSyncError.ConnectedElsewhere) { plan(first, first, db, into = other) }
        val result = applied(plan(first, removal, db, into = other), db)
        expect(result.grades.all { it.isDeleted } && result.exams.all { it.isDeleted })
        result.subjects.first { it.id == subjectOf("KX/NEW", db)!!.id }.isDeleted shouldBe true
        result.hasTheStudentsSubjects()
        SchoolSyncPlanner.connectedTimetable(first, removal, result) shouldBe null
    }

    /** Where the connection is: the live timetable with the most of its live items, then the smallest ID; a deleted one never. */
    @Test fun theConnectedTimetableIsWhereMostItemsAre() {
        fun connected(db: TabulaDatabase) = SchoolSyncPlanner.connectedTimetable(null, first, db)
        connected(database) shouldBe null
        val (synced, _) = sync(null, first, database)
        connected(synced) shouldBe own
        val low = EntityID.parse<Timetable>("00000000-0000-0000-0000-000000000001")!!
        // Own holds two made subjects (KY/DEJ, KX/NEW), five grades and an exam: eight. Four grades move: a tie, the smaller ID.
        synced.subjects.count { !it.isDeleted && it.timetableID == own } shouldBe database.subjects.size + 2
        fun moving(count: Int) = synced.copy(
            timetables = synced.timetables + timetable(low, "Druhý"), grades = synced.grades.mapIndexed { index, grade -> if (index < count) grade.copy(timetableID = low) else grade },
        )
        connected(moving(4)) shouldBe low
        // A deleted grade does not count: three against four.
        connected(moving(4).let { it.copy(grades = it.grades.with(0) { copy(meta = meta.copy(isDeleted = true)) }) }) shouldBe own
        connected(moving(5)) shouldBe low
        connected(moving(5).deletingTimetable(1)) shouldBe own
    }

    // Property

    /**
     * Random own timetables with similar names, refreshes, renames, deletions and a second phone: the sync never changes or deletes a subject of the
     * student, never touches the timetable, every live school grade sits on a live subject of that timetable, a match once made stays, and a second
     * phone without the map comes to the same matches.
     */
    @Test fun randomTimetablesRefreshesRenamesAndASecondPhone() {
        val pool = listOf("Algebra", "algebra", "Álgebra", "Fyzika", "Fyzika (KX/F)", "Dejiny", "Chémia", "Seminár", "Seminár 1", "Etika")
        val names = mapOf(
            "KX/ALG" to "Algebra", "KX/F" to "Fyzika", "KY/DEJ" to "Dejiny", "KX/CHE" to "Chemistry", "KZ/SEM" to "Seminár", "KZ/ETI" to "Etika", "KX/NEW" to "Nový",
        )
        val codes = names.keys.toList()
        for (seed in 1L..40L) {
            val rng = TestRNG(seed * 0x5EED)
            var db = database.copy(subjects = List(rng.nextInt(2, 7)) { subject(100 + it, pool.random(rng), if (rng.nextBoolean()) codes.random(rng) else null) })
            val timetables = db.timetables
            val userIDs = db.subjects.mapTo(HashSet()) { it.id }
            val expected = db.subjects.associateByTo(HashMap()) { it.id }
            var previous: SchoolSnapshot? = null
            var matches = emptyMap<String, EntityID<Subject>>()
            val seen = HashMap<String, EntityID<Subject>>()
            repeat(6) { round ->
                val grades = codes.shuffled(rng).take(rng.nextInt(1, codes.size + 1)).flatMap { code -> (1..rng.nextInt(1, 3)).map { grade(code, it, day = "2027-01-05") } }
                val current = snapshot(grades, names = names)
                val (after, plan) = sync(previous, current, db, matches)
                db = after
                // The student's subjects: exactly as the student left them.
                for ((id, subject) in expected) expect(db.subjects.first { it.id == id } == subject, "seed $seed round $round")
                db.timetables shouldBe timetables
                expect(db.lessons.isEmpty() && db.bellSchedules.isEmpty())
                val live = db.subjects.filter { !it.isDeleted && it.timetableID == own }.mapTo(HashSet()) { it.id }
                expect(db.grades.all { it.isDeleted || it.subjectID in live }, "seed $seed")
                // A match once made to a subject of the student stays (renames, namesakes).
                for ((external, id) in plan.subjectMatches) {
                    if (id !in userIDs) continue
                    val before = seen[external]
                    if (before != null && before in live) expect(before == id, "seed $seed $external")
                    seen[external] = id
                }
                // A second phone: same matches for every school subject with a stored grade, nothing added twice.
                val phone = plan(null, current, db)
                expect(phone.grades.isEmpty() && phone.subjects.isEmpty(), "seed $seed")
                for ((external, id) in plan.subjectMatches) {
                    if (db.grades.any { it.subjectID == id && !it.isDeleted && it.id == gradeID(external.drop(5)) }) expect(phone.subjectMatches[external] == id, "seed $seed $external")
                }
                previous = current.keepingUnread(previous)
                matches = plan.subjectMatches
                // The student edits: renames one of theirs, adds a namesake, sometimes deletes one.
                val mine = db.subjects.filter { it.id in userIDs && !it.isDeleted }
                if (mine.isNotEmpty()) {
                    val picked = mine.random(rng)
                    when (rng.nextInt(3)) {
                        0 -> db = db.edit(picked) { copy(name = "$name (nové)") }
                        1 -> db = db.deleting(picked)
                    }
                    expected[picked.id] = db.subjects.first { it.id == picked.id }
                }
                if (rng.nextBoolean()) {
                    val namesake = subject(200 + round, pool.random(rng))
                    db = db.copy(subjects = db.subjects + namesake)
                    expected[namesake.id] = namesake
                }
            }
        }
    }

    /** New subjects of their own take the palette in order (not every second colour), also after a subject with a negative sortIndex. */
    @Test fun newSubjectsTakeThePaletteInOrder() {
        val db = database.copy(subjects = database.subjects.map { it.copy(sortIndex = -5) })
        val made = plan(null, snapshot(listOf(grade("KX/NEW", 1), grade("KQ/ONE", 1), grade("KQ/TWO", 1))), db).subjects.sortedBy { it.sortIndex }
        val palette = PalettePack.classic.colors.map { it.value }
        made.map { it.sortIndex } shouldBe listOf(-4, -3, -2)
        made.map { it.color } shouldBe listOf(-4, -3, -2).map { palette[Math.floorMod(it, palette.size)] }
        made.map { it.color }.toSet().size shouldBe 3
    }
}
