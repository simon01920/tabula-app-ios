package sk.simondev.tabula.core.schedule

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.export.ExportRows
import sk.simondev.tabula.core.schedule.AbsenceFixture as F
import sk.simondev.tabula.core.theme.ColorValue
import java.time.Instant

/**
 * A university timetable in Bratislava (DST ends 2026-10-25): Math seminar Mon 08:00, Math lecture Mon 10:00, Physics (no type) Tue 08:00,
 * Chemistry lab Wed 08:00. Winter term 2026-09-21…2027-01-31.
 */
object AbsenceFixture {
    private fun <T> id(n: Long): EntityID<T> = SyncFixture.id(n, 0xAB)
    val context = CalendarContext(Fixture.zone("Europe/Bratislava"), Weekday.monday)
    val tt = id<Timetable>(1)
    val other = id<Timetable>(2)
    val math = id<Subject>(10)
    val physics = id<Subject>(11)
    val chemistry = id<Subject>(12)
    val seminar = id<Lesson>(20)
    val lecture = id<Lesson>(21)
    val physicsLesson = id<Lesson>(22)
    val lab = id<Lesson>(23)
    val winter = id<Term>(30)
    val extra = id<Lesson>(24)
    val night = id<Lesson>(25)

    fun lesson(
        id: EntityID<Lesson>, subject: EntityID<Subject>, day: Weekday, start: String, end: String, type: LessonType?, timetable: EntityID<Timetable> = tt,
    ) = Lesson(
        id, Fixture.meta(), timetable, subject, LessonOccurrenceRule.every(day), LessonSlot.Time(time(start), time(end)), lessonType = type,
    )

    fun database(profile: UserProfile = UserProfile.university) = TabulaDatabase(
        settings = AppSettings(meta = EntityMeta.untouchedSingleton, profile = profile, activeTimetableID = tt),
        timetables = listOf(
            Timetable(tt, Fixture.meta(), "Uni", timeStructure = TimeStructure.FreeForm(90)),
            Timetable(other, Fixture.meta(), "Other", timeStructure = TimeStructure.FreeForm(45), sortIndex = 1),
        ),
        subjects = listOf(math to "Math", physics to "Physics", chemistry to "Chemistry").map { (id, name) ->
            Subject(id, Fixture.meta(), tt, name, color = ColorValue(40, 90, 160))
        },
        lessons = listOf(
            lesson(seminar, math, Weekday.monday, "08:00", "09:30", LessonType.seminar),
            lesson(lecture, math, Weekday.monday, "10:00", "11:30", LessonType.lecture),
            lesson(physicsLesson, physics, Weekday.tuesday, "08:00", "09:00", null),
            lesson(lab, chemistry, Weekday.wednesday, "08:00", "09:30", LessonType.lab),
        ),
        terms = listOf(Term(winter, Fixture.meta(), tt, "Winter", LocalDateRange(date("2026-09-21"), date("2027-01-31")))),
    )

    /** The instant of a Bratislava wall-clock time. */
    fun at(date: String, time: String): Instant = context.date(date(date), time(time))

    /** Marks through the recorder and stamps like the app's upsert. */
    fun mark(
        db: TabulaDatabase, lessonID: EntityID<Lesson>, date: String, clock: HybridLogicalClock, now: Instant = at("2027-06-30", "23:00"),
    ): TabulaDatabase {
        val record = AbsenceRecorder.markedRecord(lessonID, date(date), db, context, now) ?: return db
        val old = db.absences.firstOrNull { it.id == record.id }
        val stamped = MutationStamper.stamp(old, record, clock, now)
        return db.copy(absences = if (old == null) db.absences + stamped else db.absences.map { if (it.id == old.id) stamped else it })
    }

    fun clear(
        db: TabulaDatabase, lessonID: EntityID<Lesson>, date: String, clock: HybridLogicalClock, now: Instant = at("2027-06-30", "23:00"),
    ): TabulaDatabase {
        val ids = AbsenceRecorder.clearedRecordIDs(lessonID, date(date), db)
        return db.copy(absences = db.absences.map { if (it.id in ids) MutationStamper.delete(it, clock, now) else it })
    }

    fun marked(vararg marks: Pair<EntityID<Lesson>, String>, db: TabulaDatabase = database()): TabulaDatabase {
        val clock = HybridLogicalClock(1u)
        return marks.fold(db) { result, (lesson, date) -> mark(result, lesson, date, clock) }
    }

    fun summary(db: TabulaDatabase, timetable: EntityID<Timetable> = tt) = AbsenceCounter.summary(timetable, db, date("2026-11-02"), context)

    fun group(subject: EntityID<Subject>, type: LessonType?) = AbsenceGroup.of(subject, type)
    fun TabulaDatabase.lesson(index: Int, change: Lesson.() -> Lesson) = copy(lessons = lessons.with(index, change))
    fun TabulaDatabase.subject(index: Int, change: Subject.() -> Subject) = copy(subjects = subjects.with(index, change))
    fun TabulaDatabase.settings(change: AbsenceSettings.() -> AbsenceSettings) =
        copy(settings = settings.withAbsenceSettings(settings.absenceSettings.change()))
    fun EntityMeta.deleted() = copy(isDeleted = true)
}

class AbsenceModelTests {
    @Test fun idDerivesFromTheOccurrence() {
        val date = date("2026-10-05")
        val id = Absence.id(F.seminar, date)
        expect(id != Absence.id(F.seminar, date.adding(days = 7)) && id != Absence.id(F.lecture, date))
        val record = Absence(Fixture.meta(), F.tt, F.seminar, date, F.math)
        expect(record.id == id && record.hasDerivedID)
        record.occurrenceID shouldBe OccurrenceID.lesson(F.seminar, on = date)
        // Frozen derivation: a change would duplicate every synced record.
        Absence.id(SyncFixture.id(1), date("2026-01-01")).uuid shouldBe
            DerivedUUID.make("tabula.absence.v1|0000005E-0000-4000-8000-000000000001|2026-01-01")
    }

    @Test fun oldStoresDecodeUnchangedAndUnsetFieldsAreNotWritten() {
        val text = String(Fixture.fullDatabase().encoded())
        expect("absence" !in text) // no empty array, no settings keys, no subject maps
        val decoded = TabulaDatabase.decode(text.toByteArray())
        expect(decoded.absences.isEmpty() && decoded.settings.absenceSettingsCustomized == null)
        String(decoded.encoded()) shouldBe text
    }

    @Test fun everythingRoundTrips() = with(F) {
        val db = marked(seminar to "2026-10-05")
            .subject(0) { withAbsenceAllowance(3, LessonType.seminar).withAbsenceAllowance(0, null) }
            .settings {
                copy(mode = AbsenceMode.overall, period = AbsencePeriod.Range(LocalDateRange(date("2026-10-01"), date("2026-12-31"))))
                    .withTypeAllowance(4, LessonType.lab).withTracked(false, LessonType.lecture)
            }
        val text = String(db.encoded())
        for (part in listOf(
            """"absenceAllowances":{"":0,"seminar":3}""", """"absenceUntrackedTypes":["lecture"]""", """"absenceTypeAllowances":{"lab":4}""",
        )) expect(part in text, part)
        val decoded = TabulaDatabase.decode(text.toByteArray())
        decoded shouldBe db.canonicalized()
        decoded.settings.absenceSettings shouldBe db.settings.absenceSettings
        String(decoded.encoded()) shouldBe text
        for (period in listOf(
            AbsencePeriod.CurrentTerm, AbsencePeriod.SchoolYear, AbsencePeriod.Term(winter), AbsencePeriod.Unknown(jsonObject("kind" to "rolling", "days" to 30)),
        )) roundTrip(AbsencePeriod, period) shouldBe period
        expect(db.isValid)
    }

    /** An older build treats the new keys like any unknown key: kept and written back. */
    @Test fun olderBuildsKeepTheNewKeys() = with(F) {
        val db = marked(seminar to "2026-10-05").subject(0) { withAbsenceAllowance(3, LessonType.seminar) }.settings { this }
        val text = String(db.encoded()).replace("\"absences\":", "\"absencesNext\":").replace("\"absenceMode\":", "\"absenceModeNext\":")
            .replace("\"absenceAllowances\":", "\"absenceAllowancesNext\":")
        val resaved = String(TabulaDatabase.decode(text.toByteArray()).encoded())
        for (part in listOf(""""absencesNext":[{""", """"absenceModeNext":"perCourse"""", """"absenceAllowancesNext":{"seminar":3}""")) expect(part in resaved, part)
    }

    @Test fun validationReportsBadValues() = with(F) {
        val base = database().subject(0) { copy(absenceAllowances = mapOf("seminar" to -1)) }
        val db = base.copy(
            settings = base.settings.copy(
                absenceTypeAllowances = mapOf("lab" to 1000), absencePeriod = AbsencePeriod.Term(SyncFixture.id(99)), absenceMode = AbsenceMode("weekly"),
            ),
            absences = listOf(
                Absence(Fixture.meta(), tt, seminar, date("2026-10-05"), math).copy(id = SyncFixture.id(77)),
                Absence(Fixture.meta(), SyncFixture.id(98), lab, date("2026-10-07"), chemistry),
            ),
        )
        val found = db.validate().map { Triple(it.code, it.entityType, it.field) }
        for (expected in listOf(
            Triple(ValidationIssue.Code.invalidValue, EntityType.subject, "absenceAllowances"),
            Triple(ValidationIssue.Code.invalidValue, EntityType.settings, "absenceTypeAllowances"),
            Triple(ValidationIssue.Code.danglingReference, EntityType.settings, "absencePeriod"),
            Triple(ValidationIssue.Code.unknownValue, EntityType.settings, "absenceMode"),
            Triple(ValidationIssue.Code.invalidValue, EntityType.absence, "id"),
            Triple(ValidationIssue.Code.danglingReference, EntityType.absence, "timetableID"),
            Triple(ValidationIssue.Code.crossTimetableReference, EntityType.absence, "lessonID"),
        )) expect(expected in found, expected)
        val inverted = AbsencePeriod.Range(LocalDateRange(date("2026-10-02"), date("2026-10-01")))
        expect(db.copy(settings = db.settings.copy(absencePeriod = inverted)).validate().any { it.code == ValidationIssue.Code.invalidDateRange && it.field == "absencePeriod" })
    }

    @Test fun profileDefaultsApplyUntilTheUserChooses() {
        AbsenceSettings.defaults(UserProfile.university) shouldBe AbsenceSettings(true, AbsenceMode.perCourse, 2, AbsencePeriod.CurrentTerm)
        for (profile in listOf(UserProfile.elementary, UserProfile.secondary)) {
            AbsenceSettings.defaults(profile) shouldBe AbsenceSettings(false, AbsenceMode.overall, null, AbsencePeriod.SchoolYear)
        }
        for (profile in listOf(UserProfile.other, UserProfile("postdoc"))) expect(!AbsenceSettings.defaults(profile).isEnabled)
        // Nothing stored: the profile's defaults apply.
        val settings = AppSettings(meta = EntityMeta.untouchedSingleton, profile = UserProfile.university)
        settings.absenceSettings shouldBe AbsenceSettings.defaults(UserProfile.university)
        settings.copy(profile = UserProfile.secondary).absenceSettings shouldBe AbsenceSettings.defaults(UserProfile.secondary)
        // Once chosen, a later profile change keeps every value, including an explicitly unset allowance.
        val choice = settings.absenceSettings.copy(defaultAllowance = null).withTypeAllowance(3, LessonType.seminar)
        val chosen = settings.withAbsenceSettings(choice).copy(profile = UserProfile.elementary).absenceSettings
        chosen shouldBe choice
        expect(chosen.isEnabled && chosen.defaultAllowance == null)
    }

    @Test fun periodsResolveToDateRanges() {
        val winter = F.database().terms[0]
        val inWinter = date("2026-11-02")
        val between = date("2027-02-10")
        val year2026 = LocalDateRange(date("2026-09-01"), date("2027-08-31"))
        AbsencePeriod.CurrentTerm.dateRange(inWinter, listOf(winter)) shouldBe winter.range
        AbsencePeriod.CurrentTerm.dateRange(between, listOf(winter)) shouldBe year2026
        AbsencePeriod.CurrentTerm.dateRange(inWinter, listOf(winter.copy(meta = winter.meta.copy(isDeleted = true)))) shouldBe year2026
        AbsencePeriod.Term(F.winter).dateRange(between, listOf(winter)) shouldBe winter.range
        AbsencePeriod.Term(SyncFixture.id(5)).dateRange(inWinter, listOf(winter)) shouldBe winter.range
        AbsencePeriod.Unknown(JSONValue.Null).dateRange(inWinter, listOf(winter)) shouldBe year2026
        // School year boundaries: 31 August belongs to the year that started the September before.
        AbsencePeriod.schoolYear(date("2027-08-31")) shouldBe year2026
        AbsencePeriod.schoolYear(date("2026-09-01")) shouldBe year2026
        AbsencePeriod.schoolYear(date("2026-08-31")).start shouldBe date("2025-09-01")
        AbsencePeriod.schoolYear(date("2024-02-29")).end shouldBe date("2024-08-31")
        for (edge in listOf(LocalDate.earliest, LocalDate.latest)) AbsencePeriod.schoolYear(edge)
        // Overlapping terms: the earliest start wins, deterministically.
        val block = winter.copy(id = SyncFixture.id(31, 0xAB), range = LocalDateRange(date("2026-10-15"), date("2026-11-15")))
        AbsencePeriod.CurrentTerm.dateRange(inWinter, listOf(block, winter)) shouldBe winter.range
    }
}

class AbsenceAllowanceTests {
    @Test fun statesWithAnAllowanceOfTwo() {
        AbsenceState.of(0, 2) shouldBe AbsenceState.Under(2)
        AbsenceState.of(1, 2) shouldBe AbsenceState.Under(1)
        AbsenceState.of(2, 2) shouldBe AbsenceState.Reached
        AbsenceState.of(3, 2) shouldBe AbsenceState.Exceeded(1)
        AbsenceState.of(0, 0) shouldBe AbsenceState.Reached
        AbsenceState.of(1, 0) shouldBe AbsenceState.Exceeded(1)
        AbsenceState.of(5, null) shouldBe AbsenceState.NoAllowance
    }

    @Test fun stateIsConsistentForAllSmallInputs() {
        for (allowance in 0..12) for (count in 0..30) when (val state = AbsenceState.of(count, allowance)) {
            is AbsenceState.Under -> expect(state.remaining >= 1 && count + state.remaining == allowance)
            AbsenceState.Reached -> count shouldBe allowance
            is AbsenceState.Exceeded -> expect(state.by >= 1 && count - state.by == allowance)
            AbsenceState.NoAllowance -> expect(false, "allowance $allowance gave noAllowance")
        }
    }

    @Test fun resolutionOrder() {
        val seminar = LessonType.seminar
        val math = F.database().subjects[0]
        fun limit(n: Int) = AbsenceAllowance.Limit(n)
        var settings = AbsenceSettings(true, AbsenceMode.perCourse, null, AbsencePeriod.CurrentTerm)
        settings.allowance(seminar, math) shouldBe AbsenceAllowance.Unset
        settings = settings.copy(defaultAllowance = 2)
        settings.allowance(seminar, math) shouldBe limit(2)
        settings = settings.withTypeAllowance(4, seminar)
        settings.allowance(seminar, math) shouldBe limit(4)
        settings.allowance(LessonType.lab, math) shouldBe limit(2)
        settings = settings.withTracked(false, seminar)
        settings.allowance(seminar, math) shouldBe AbsenceAllowance.Untracked
        val own = math.withAbsenceAllowance(1, seminar).withAbsenceAllowance(0, null)
        settings.allowance(seminar, own) shouldBe limit(1) // the subject's own value wins
        settings.allowance(null, own) shouldBe limit(0)
        settings.allowance(LessonType(""), own) shouldBe limit(0) // "" = no type
        own.withAbsenceAllowance(null, seminar).withAbsenceAllowance(null, null).absenceAllowances shouldBe null
        settings.withTracked(true, seminar).untrackedTypes shouldBe emptySet()
    }
}

/** The recorder's refusal, or null when marking is allowed. */
private fun reject(
    lessonID: EntityID<Lesson>, date: String, now: Instant, db: TabulaDatabase, context: CalendarContext = F.context,
): AbsenceRecorder.Reason? = try {
    AbsenceRecorder.markedRecord(lessonID, date(date), db, context, now)
    null
} catch (error: AbsenceRecorder.Rejection) {
    error.reason
}

class AbsenceRecordingTests {
    private fun override(date: String, change: OverrideChange) = ScheduleOverride(SyncFixture.id(60), Fixture.meta(), F.tt, date(date), change)

    @Test fun onlyStartedOccurrencesCanBeMarked() = with(F) {
        val db = database()
        // Monday 2026-10-26 is the first day after the DST change (CET, UTC+1): 08:00 local = 07:00Z.
        at("2026-10-26", "08:00") shouldBe Fixture.utc("2026-10-26", "07:00")
        reject(seminar, "2026-10-26", at("2026-10-26", "07:59"), db) shouldBe AbsenceRecorder.Reason.notStarted
        reject(seminar, "2026-10-26", at("2026-10-26", "08:00"), db) shouldBe null // start == now
        reject(lecture, "2026-10-26", at("2026-10-26", "09:00"), db) shouldBe AbsenceRecorder.Reason.notStarted // later today
        reject(seminar, "2026-10-19", at("2026-10-26", "07:00"), db) shouldBe null // last week
        reject(seminar, "2026-10-27", at("2026-10-28", "12:00"), db) shouldBe AbsenceRecorder.Reason.notScheduled // a Tuesday
        reject(SyncFixture.id(404), "2026-10-26", at("2026-10-27", "12:00"), db) shouldBe AbsenceRecorder.Reason.lessonNotFound
        val deleted = db.lesson(0) { copy(meta = meta.deleted()) }
        reject(seminar, "2026-10-19", at("2026-10-27", "12:00"), deleted) shouldBe AbsenceRecorder.Reason.lessonNotFound
    }

    @Test fun cancelledOccurrencesCannotBeNewlyMarked() = with(F) {
        val now = at("2026-10-20", "12:00")
        val lessonOff = database().copy(overrides = listOf(override("2026-10-19", OverrideChange.CancelLesson(seminar))))
        reject(seminar, "2026-10-19", now, lessonOff) shouldBe AbsenceRecorder.Reason.cancelled
        val dayOff = database().copy(overrides = listOf(override("2026-10-19", OverrideChange.CancelDay(null))))
        reject(lecture, "2026-10-19", now, dayOff) shouldBe AbsenceRecorder.Reason.cancelled
    }

    @Test fun canMarkMatchesTheRecorder() = with(F) {
        val monday = ScheduleResolver.of(database(), tt, context)!!.day(date("2026-10-26")).entries
        val now = at("2026-10-26", "09:00")
        monday.map { AbsenceRecorder.canMark(it, now) } shouldBe listOf(true, false)
        expect(!AbsenceRecorder.canMark(monday[0].copy(source = ResolvedLesson.Source.OneOff(SyncFixture.id(70))), now))
        expect(!AbsenceRecorder.canMark(monday[0].copy(status = ResolvedLesson.Status.cancelled), now))
    }

    @Test fun markingIsIdempotentAndClearingTombstones() = with(F) {
        val clock = HybridLogicalClock(1u)
        val first = mark(database(), seminar, "2026-10-05", clock)
        mark(first, seminar, "2026-10-05", clock) shouldBe first
        first.absences.size shouldBe 1
        AbsenceRecorder.markedRecord(seminar, date("2026-10-05"), first, context, at("2026-10-06", "00:00")) shouldBe null
        val cleared = clear(first, seminar, "2026-10-05", clock)
        expect(cleared.absences.single().isDeleted && summary(cleared).total == 0)
        AbsenceRecorder.clearedRecordIDs(seminar, date("2026-10-05"), cleared) shouldBe emptyList()
        // Marking again restores the same record with a fresh snapshot.
        val again = mark(cleared.lesson(0) { copy(lessonType = LessonType.tutorial) }, seminar, "2026-10-05", clock).absences.single()
        expect(!again.isDeleted && again.lessonType == LessonType.tutorial && again.meta.updatedAt > first.absences[0].meta.updatedAt)
    }

    /** Clearing a record whose occurrence is now in the future, cancelled or gone is always possible. */
    @Test fun clearingIgnoresTheMarkingRules() = with(F) {
        val clock = HybridLogicalClock(1u)
        val db = mark(database(), seminar, "2026-10-05", clock).lesson(0) { copy(meta = meta.deleted()) }
        expect(clear(db, seminar, "2026-10-05", clock).absences[0].isDeleted)
    }
}

class AbsenceCountingTests {
    @Test fun perGroupCountsAllowancesAndTotal() = with(F) {
        val summary = summary(
            marked(seminar to "2026-10-05", seminar to "2026-10-12", seminar to "2026-10-19", lecture to "2026-10-05", physicsLesson to "2026-10-06"),
        )
        summary.period shouldBe LocalDateRange(date("2026-09-21"), date("2027-01-31"))
        expect(summary.total == 5 && summary.untrackedTotal == 0)
        fun count(subject: EntityID<Subject>, type: LessonType?) = summary.count(group(subject, type))!!.let { it.count to it.state }
        count(math, LessonType.seminar) shouldBe (3 to AbsenceState.Exceeded(1))
        count(math, LessonType.lecture) shouldBe (1 to AbsenceState.Under(1))
        count(physics, null) shouldBe (1 to AbsenceState.Under(1))
        count(chemistry, LessonType.lab) shouldBe (0 to AbsenceState.Under(2)) // zero-count groups of live lessons are listed too
        summary.groups.sumOf { it.count } shouldBe summary.total
        summary.groups shouldBe summary.groups.sortedBy { it.group }
    }

    @Test fun onlyRecordsInsideThePeriodAndTimetableCount() = with(F) {
        val marks = marked(seminar to "2026-09-14", seminar to "2026-09-21", seminar to "2027-02-01", seminar to "2026-10-05")
        summary(marks).total shouldBe 2 // 2026-09-14 is before the term, 2027-02-01 after it
        val year = marks.settings { AbsenceSettings(true, AbsenceMode.overall, null, AbsencePeriod.SchoolYear) }
        summary(year).total shouldBe 4
        AbsenceCounter.records(tt, year, AbsencePeriod.schoolYear(date("2026-11-02"))).map { it.date.isoString } shouldBe
            listOf("2026-09-14", "2026-09-21", "2026-10-05", "2027-02-01")
        // A record of another timetable is never counted here.
        val foreign = marked(
            extra to "2026-10-08", db = year.copy(lessons = year.lessons + lesson(extra, math, Weekday.thursday, "08:00", "09:00", null, other)),
        )
        summary(foreign).total shouldBe 4
        summary(foreign, other).total shouldBe 1
    }

    /** Lectures not tracked: no comparison and not listed, but the missed lecture is still a missed lesson in the total. */
    @Test fun untrackedTypesStayInTheTotalOnly() = with(F) {
        val db = marked(lecture to "2026-10-05", lecture to "2026-10-12", seminar to "2026-10-05").settings { withTracked(false, LessonType.lecture) }
        val summary = summary(db)
        expect(summary.total == 3 && summary.untrackedTotal == 2)
        summary.count(group(math, LessonType.lecture)) shouldBe null
        summary.count(group(math, LessonType.seminar))?.count shouldBe 1
        // The subject's own allowance tracks the group again for that subject.
        val tracked = summary(db.subject(0) { withAbsenceAllowance(3, LessonType.lecture) })
        tracked.untrackedTotal shouldBe 0
        tracked.count(group(math, LessonType.lecture))?.state shouldBe AbsenceState.Under(1)
    }

    @Test fun invalidDuplicatesNeverCountTwice() = with(F) {
        val db = marked(seminar to "2026-10-05")
        summary(db.copy(absences = db.absences + db.absences[0].copy(id = SyncFixture.id(88)))).total shouldBe 1
    }

    @Test fun termValidityDecidesWhichEmptyGroupsAreListed() = with(F) {
        fun lab(validity: LessonValidity) = summary(database().lesson(3) { copy(validity = validity) }).count(group(chemistry, LessonType.lab))
        lab(LessonValidity.Range(LocalDateRange(date("2027-02-15"), date("2027-06-30")))) shouldBe null
        expect(lab(LessonValidity.Terms(setOf(winter))) != null)
    }
}

/** Timetable edits never lose or duplicate absences. */
class AbsenceEditTests {
    private val base = F.marked(F.seminar to "2026-10-05", F.seminar to "2026-10-12")
    private fun count(db: TabulaDatabase, subject: EntityID<Subject> = F.math, type: LessonType? = LessonType.seminar) =
        F.summary(db).count(F.group(subject, type))?.count

    @Test fun renameRoomAndTimeChangesKeepRecords() = with(F) {
        count(base.subject(0) { copy(name = "Mathematics") }.lesson(0) { copy(room = "B204", slot = LessonSlot.Time(time("12:00"), time("13:30"))) }) shouldBe 2
    }

    /** A one-day move to another time keeps the occurrence identity and its mark. */
    @Test fun movedOccurrenceKeepsItsAbsence() = with(F) {
        val patch = LessonPatch(slot = LessonSlot.Time(time("15:00"), time("16:30")))
        val db = base.copy(
            overrides = listOf(ScheduleOverride(SyncFixture.id(62), Fixture.meta(), tt, date("2026-10-12"), OverrideChange.ModifyLesson(seminar, patch))),
        )
        val moved = ScheduleResolver.of(db, tt, context)!!.day(date("2026-10-12")).entries.first { it.startTime == time("15:00") }
        moved.id shouldBe db.absences.first { it.date == date("2026-10-12") }.occurrenceID
        expect(AbsenceCounter.record(seminar, moved.date, db) != null && count(db) == 2 && summary(db).cancelledRecordIDs.isEmpty())
    }

    @Test fun recurrenceChangeKeepsRecords() = with(F) {
        count(base.lesson(0) { copy(occurrence = LessonOccurrenceRule.every(Weekday.friday)) }) shouldBe 2
    }

    @Test fun typeAndSubjectChangesMoveTheCount() = with(F) {
        val lab = base.lesson(0) { copy(lessonType = LessonType.lab) }
        count(lab) shouldBe null
        count(lab, type = LessonType.lab) shouldBe 2
        val moved = lab.lesson(0) { copy(subjectID = physics) }
        expect(count(moved, physics, LessonType.lab) == 2 && summary(moved).total == 2)
        expect(moved.absences.all { it.subjectID == math && it.lessonType == LessonType.seminar })
    }

    @Test fun deletedLessonCountsUnderTheSnapshot() = with(F) {
        // Edited after marking, then deleted: the snapshot taken when marking decides, even when the lesson is gone entirely.
        val db = base.lesson(0) { copy(lessonType = LessonType.lab, meta = meta.deleted()) }
        expect(count(db) == 2 && summary(db).total == 2)
        count(db.copy(lessons = db.lessons.drop(1))) shouldBe 2
    }

    @Test fun deletedSubjectKeepsItsGroupAndAllowance() = with(F) {
        val db = base.subject(0) { withAbsenceAllowance(5, LessonType.seminar).let { it.copy(meta = it.meta.deleted()) } }
            .lesson(0) { copy(meta = meta.deleted()) }.lesson(1) { copy(meta = meta.deleted()) }
        val group = summary(db).count(group(math, LessonType.seminar))!!
        expect(group.count == 2 && group.allowance == 5)
    }

    @Test fun laterCancellationKeepsAndSurfacesTheRecord() = with(F) {
        val db = base.copy(
            overrides = listOf(ScheduleOverride(SyncFixture.id(63), Fixture.meta(), tt, date("2026-10-05"), OverrideChange.CancelLesson(seminar))),
        )
        summary(db).total shouldBe 2
        summary(db).cancelledRecordIDs shouldBe listOf(Absence.id(seminar, date("2026-10-05")))
    }
}

class AbsenceSyncTests {
    @Test fun twoDevicesMarkingOneOccurrenceConverge() = with(F) {
        val a = mark(database(), seminar, "2026-10-05", HybridLogicalClock(1u), at("2026-10-05", "12:00"))
        val b = mark(database(), seminar, "2026-10-05", HybridLogicalClock(2u), at("2026-10-05", "12:05"))
        val ab = SyncMerge.merge(a, b)
        ab shouldBe SyncMerge.merge(b, a)
        expect(ab.absences.size == 1 && summary(ab).total == 1 && ab.isValid)
    }

    @Test fun clearAndReMarkFollowTheTombstoneRule() = with(F) {
        val clockA = HybridLogicalClock(1u)
        val clockB = HybridLogicalClock(2u)
        val b = mark(database(), seminar, "2026-10-05", clockA, at("2026-10-05", "12:00"))
        val a = clear(b, seminar, "2026-10-05", clockA, at("2026-10-05", "13:00"))
        summary(SyncMerge.merge(a, b)).total shouldBe 0 // the clear wins over the older mark
        clockB.receive(a.latestTimestamp, at("2026-10-05", "14:00"))
        val remarked = mark(SyncMerge.merge(b, a), seminar, "2026-10-05", clockB, at("2026-10-05", "14:00"))
        val merged = SyncMerge.merge(a, remarked)
        expect(summary(merged).total == 1 && merged.absences.size == 1) // a later re-mark restores it
    }

    @Test fun backupsCarryAbsences() = with(F) {
        val db = marked(seminar to "2026-10-05")
        for (mode in BackupRestore.Mode.entries) {
            val restored = BackupRestore.apply(db, to = database(), mode, HybridLogicalClock(1u), at("2026-11-01", "12:00"))
            restored.absences.map { it.id } shouldBe db.absences.map { it.id }
            summary(restored).total shouldBe 1
        }
        BackupArchive.liveCounts(db)["absence"] shouldBe 1
        db.cloudRecords().filter { it.type == EntityType.absence }.map { it.name } shouldBe listOf(db.absences[0].id.uuidString)
    }

    /** Absences, allowances and absence settings never leave the device through an export (sharing: `AbsenceShareTests`). */
    @Test fun exportExcludesAbsences() = with(F) {
        val db = marked(seminar to "2026-10-05").subject(0) { withAbsenceAllowance(4, LessonType.seminar) }.settings { this }
        val range = LocalDateRange(date("2026-10-01"), date("2026-10-31"))
        val rows = ExportRows.build(db, tt, range, context)
        expect(rows.isNotEmpty() && rows == ExportRows.build(database(), tt, range, context))
    }

    /** Random marks and clears on two devices always merge to the same database, at most one record per occurrence, the newest operation wins. */
    @Test fun randomMarksAndClearsConverge() = with(F) {
        val occurrences = listOf(seminar to "2026-10-05", seminar to "2026-10-12", lecture to "2026-10-05", physicsLesson to "2026-10-06")
        val rng = TestRNG(0xAB5E_17CE)
        repeat(60) { round ->
            val states = MutableList(2) { database() }
            val clocks = listOf(HybridLogicalClock(1u), HybridLogicalClock(2u))
            val newest = HashMap<Pair<EntityID<Lesson>, String>, Pair<HLCTimestamp, Boolean>>()
            repeat(rng.nextInt(1, 13)) { step ->
                val occurrence = occurrences.random(rng)
                val (lesson, date) = occurrence
                val isMark = rng.nextBoolean()
                val now = at("2026-11-01", "12:00").plusSeconds(step.toLong())
                val device = rng.nextInt(2)
                val before = states[device]
                val after = if (isMark) mark(before, lesson, date, clocks[device], now) else clear(before, lesson, date, clocks[device], now)
                states[device] = after
                val record = after.absences.firstOrNull { it.lessonID == lesson && it.date == date(date) }
                if (record != null && record !in before.absences && (newest[occurrence]?.let { it.first <= record.meta.updatedAt } ?: true)) {
                    newest[occurrence] = record.meta.updatedAt to isMark
                }
                if (rng.nextInt(4) == 0) { // occasional sync in one direction
                    states[1 - device] = SyncMerge.merge(states[1 - device], after)
                    clocks[1 - device].receive(states[1 - device].latestTimestamp, now)
                }
            }
            val ab = SyncMerge.merge(states[0], states[1])
            ab shouldBe SyncMerge.merge(states[1], states[0])
            expect(ab.absences.map { it.occurrenceID }.toSet().size == ab.absences.size && ab.absences.all { it.hasDerivedID })
            expect(summary(ab).total == newest.values.count { it.second }, "round $round")
        }
    }
}

class AbsenceQAFollowUpTests {
    @Test fun malformedPeriodPayloadDecodesAsUnknown() {
        for (text in listOf("""{"kind":"range","range":"soon"}""", """{"kind":"term","termID":5}""", """{"kind":"range"}""", "\"weekly\"")) {
            val period = Fixture.decode(AbsencePeriod, text)
            expect(period is AbsencePeriod.Unknown, text)
            json(period) shouldBe text // kept verbatim
        }
        // The whole store still decodes (settings are its root), and validation reports the value.
        val base = F.database()
        val db = base.copy(settings = base.settings.copy(absencePeriod = AbsencePeriod.Unknown(jsonObject("kind" to "term", "termID" to 5))))
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded.settings.absencePeriod shouldBe db.settings.absencePeriod
        expect(decoded.validate().any { it.code == ValidationIssue.Code.unknownValue && it.field == "absencePeriod" })
    }

    @Test fun clearingAlsoRemovesForeignRecordsOfTheOccurrence() = with(F) {
        val db = marked(seminar to "2026-10-05")
        val foreign = db.absences[0].copy(id = SyncFixture.id(88))
        val both = db.copy(absences = db.absences + foreign)
        expect(AbsenceCounter.record(seminar, date("2026-10-05"), both)!!.hasDerivedID)
        val cleared = clear(both, seminar, "2026-10-05", HybridLogicalClock(1u))
        expect(cleared.absences.size == 2 && cleared.absences.all { it.isDeleted } && summary(cleared).total == 0)
        // A foreign record alone also counts as marked (no second record is created) and is cleared.
        val alone = db.copy(absences = listOf(foreign))
        AbsenceRecorder.markedRecord(seminar, date("2026-10-05"), alone, context, at("2026-10-06", "00:00")) shouldBe null
        AbsenceRecorder.clearedRecordIDs(seminar, date("2026-10-05"), alone) shouldBe listOf(foreign.id)
    }

    /** Marked on device B while device A deleted the timetable: the merged record is reported and listed for clean-up. */
    @Test fun recordsOfADeletedTimetableAreWarnedAndListed() = with(F) {
        val db = marked(seminar to "2026-10-05")
        AbsenceCounter.orphanedRecordIDs(db) shouldBe emptyList()
        val deleted = db.copy(timetables = db.timetables.with(0) { copy(meta = meta.deleted()) })
        AbsenceCounter.orphanedRecordIDs(deleted) shouldBe listOf(db.absences[0].id)
        expect(
            deleted.validate().any {
                it.code == ValidationIssue.Code.referencesDeletedEntity && it.entityType == EntityType.absence && it.field == "timetableID"
            },
        )
    }

    @Test fun validationFlagsMissingLessonAndSnapshotSubject() = with(F) {
        val date = date("2026-10-05")
        val normal = Absence(Fixture.meta(), tt, seminar, date, math)
        val db = database().subject(0) { copy(timetableID = other) } // the snapshot subject now belongs to another timetable
            .copy(absences = listOf(Absence(Fixture.meta(), tt, SyncFixture.id(404), date, SyncFixture.id(405)), normal))
        val found = db.validate().filter { it.entityType == EntityType.absence && it.severity == ValidationIssue.Severity.warning }.map { it.code to it.field }
        for (expected in listOf(
            ValidationIssue.Code.danglingReference to "lessonID", ValidationIssue.Code.danglingReference to "subjectID",
            ValidationIssue.Code.crossTimetableReference to "subjectID",
        )) expect(expected in found, expected)
        // A lesson whose subject changed after marking is normal (the count moves), so it is not flagged.
        val edited = database().lesson(0) { copy(subjectID = physics) }.copy(absences = listOf(normal))
        expect(edited.validate().none { it.entityType == EntityType.absence })
    }

    @Test fun deletedPeriodTermWarnsAndFallsBack() = with(F) {
        val db = database().settings { copy(period = AbsencePeriod.Term(winter)) }.let { it.copy(terms = it.terms.with(0) { copy(meta = meta.deleted()) }) }
        val issue = db.validate().first { it.field == "absencePeriod" }
        expect(issue.code == ValidationIssue.Code.referencesDeletedEntity && issue.severity == ValidationIssue.Severity.warning)
        // Fallback: current term → none left → the school year.
        summary(db).period shouldBe AbsencePeriod.schoolYear(date("2026-11-02"))
    }

    /** A timetable in a fixed zone (Bratislava) on a device in New York: "started" is judged in the timetable's zone. */
    @Test fun fixedZoneDiffersFromTheDeviceZone() = with(F) {
        val db = database().let { it.copy(settings = it.settings.copy(timeZoneMode = TimeZoneMode.Fixed("Europe/Bratislava"))) }
        val newYork = Fixture.zone("America/New_York")
        val settingsContext = CalendarContext(db.settings, newYork, Weekday.sunday)
        settingsContext.timeZone.id shouldBe "Europe/Bratislava"
        val start = Fixture.utc("2026-10-05", "06:00") // 08:00 CEST = 02:00 in New York
        reject(seminar, "2026-10-05", start, db, settingsContext) shouldBe null
        reject(seminar, "2026-10-05", start.minusSeconds(60), db, settingsContext) shouldBe AbsenceRecorder.Reason.notStarted
        // The device's own zone would place the lesson six hours later.
        reject(seminar, "2026-10-05", start, db, CalendarContext(newYork, Weekday.sunday)) shouldBe AbsenceRecorder.Reason.notStarted
    }

    /** Lessons at 02:30 on the spring-forward and the fall-back night: marking uses exactly the start instant the resolver shows. */
    @Test fun lessonsInTheDSTGapAndTheRepeatedHour() = with(F) {
        val base = database()
        val db = base.copy(
            timetables = base.timetables.with(0) { copy(enabledDays = Weekday.entries.toSet()) },
            lessons = base.lessons + lesson(night, physics, Weekday.sunday, "02:30", "03:15", null),
        )
        val resolver = ScheduleResolver.of(db, tt, context)!!
        // Spring forward: 02:30 resolves to 03:30 CEST = 01:30Z; fall back: the first 02:30 (CEST) = 00:30Z.
        for ((day, utc) in listOf("2026-03-29" to "01:30", "2026-10-25" to "00:30")) {
            val entry = resolver.day(date(day)).entries.first { it.source == ResolvedLesson.Source.Lesson(night) }
            expect(entry.start == at(day, "02:30") && entry.start == Fixture.utc(day, utc))
            reject(night, day, entry.start.minusSeconds(1), db) shouldBe AbsenceRecorder.Reason.notStarted
            reject(night, day, entry.start, db) shouldBe null
        }
    }
}
