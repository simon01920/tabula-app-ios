package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.support.OpenVocabulary
import sk.simondev.tabula.core.support.OpenVocabularyType

// Open vocabularies (see `OpenVocabulary`). Raw values are persisted: never rename one. Where a type has `effective`,
// that is what this version applies for a value it does not know.

/** Kind of teaching session (university-style "Type" field). Open. */
@JvmInline
value class LessonType(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<LessonType>(::LessonType) {
        val lecture = LessonType("lecture")
        val seminar = LessonType("seminar")
        val lab = LessonType("lab")
        val tutorial = LessonType("tutorial")
        override val knownValues = listOf(lecture, seminar, lab, tutorial)
    }
}

/** Optional per-lesson fields that a timetable can show or hide. Open. */
@JvmInline
value class LessonField(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<LessonField>(::LessonField) {
        val room = LessonField("room")
        val building = LessonField("building")
        val teacher = LessonField("teacher")
        val lessonType = LessonField("lessonType")
        val notes = LessonField("notes")
        val bringList = LessonField("bringList")
        override val knownValues = listOf(room, building, teacher, lessonType, notes, bringList)
    }
}

/** The views a timetable can open in. Open. */
@JvmInline
value class TimetableViewKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<TimetableViewKind>(::TimetableViewKind) {
        /** Classic periods × days grid. */
        val grid = TimetableViewKind("grid")
        /** Weekly proportional time blocks. */
        val timeBlocks = TimetableViewKind("timeBlocks")
        /** Single day list. */
        val day = TimetableViewKind("day")
        /** Big vertical tiles. */
        val tiles = TimetableViewKind("tiles")
        /** Agenda / Now & Next. */
        val agenda = TimetableViewKind("agenda")
        override val knownValues = listOf(grid, timeBlocks, day, tiles, agenda)
    }
}

/** Kind of a bell-schedule period. Open (deviation from the plan's closed list: safer for growth). */
@JvmInline
value class PeriodKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<PeriodKind>(::PeriodKind) {
        val lesson = PeriodKind("lesson")
        /** A short break. Raw value `"break"`. */
        val breakTime = PeriodKind("break")
        val lunch = PeriodKind("lunch")
        override val knownValues = listOf(lesson, breakTime, lunch)
    }
}

/** Kind of a calendar break (holiday range). Open. */
@JvmInline
value class BreakKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<BreakKind>(::BreakKind) {
        val holiday = BreakKind("holiday")
        val vacation = BreakKind("vacation")
        val examPeriod = BreakKind("examPeriod")
        val noSchool = BreakKind("noSchool")
        override val knownValues = listOf(holiday, vacation, examPeriod, noSchool)
    }
}

/** Kind of a task. Open. */
@JvmInline
value class TaskKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<TaskKind>(::TaskKind) {
        val homework = TaskKind("homework")
        val assignment = TaskKind("assignment")
        val todo = TaskKind("todo")
        /** A revision session for an exam; made by the planner, never offered in a picker. */
        val study = TaskKind("study")
        override val knownValues = listOf(homework, assignment, todo, study)
        /** The kinds a user can choose for a task. */
        val selectableValues = listOf(homework, assignment, todo)
    }
}

/** Kind of an exam. Open. */
@JvmInline
value class ExamKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<ExamKind>(::ExamKind) {
        val written = ExamKind("written")
        val oral = ExamKind("oral")
        val test = ExamKind("test")
        val quiz = ExamKind("quiz")
        val practical = ExamKind("practical")
        val midterm = ExamKind("midterm")
        val final = ExamKind("final")
        override val knownValues = listOf(written, oral, test, quiz, practical, midterm, final)
    }
}

/** Kind of a task attachment. Open. */
@JvmInline
value class AttachmentKind(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<AttachmentKind>(::AttachmentKind) {
        val photo = AttachmentKind("photo")
        val file = AttachmentKind("file")
        val link = AttachmentKind("link")
        val voiceNote = AttachmentKind("voiceNote")
        override val knownValues = listOf(photo, file, link, voiceNote)
    }
}

/** What a reminder rule applies to. Open. */
@JvmInline
value class ReminderTarget(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<ReminderTarget>(::ReminderTarget) {
        val homework = ReminderTarget("homework")
        val assignment = ReminderTarget("assignment")
        val exam = ReminderTarget("exam")
        val lesson = ReminderTarget("lesson")
        /** Evening reminder to pack the next school day's bring-list. */
        val packTonight = ReminderTarget("packTonight")
        val todo = ReminderTarget("todo")
        override val knownValues = listOf(homework, assignment, exam, lesson, packTonight, todo)
    }
}

/** How often a task repeats. Open. */
@JvmInline
value class RepeatFrequency(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<RepeatFrequency>(::RepeatFrequency) {
        val daily = RepeatFrequency("daily")
        val weekly = RepeatFrequency("weekly")
        val monthly = RepeatFrequency("monthly")
        override val knownValues = listOf(daily, weekly, monthly)
    }
}

/** Identifier of a palette pack (see `PalettePack`). Open. */
@JvmInline
value class PalettePackID(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue

    companion object : OpenVocabularyType<PalettePackID>(::PalettePackID) {
        val classic = PalettePackID("classic")
        val ocean = PalettePackID("ocean")
        val sunset = PalettePackID("sunset")
        val pastel = PalettePackID("pastel")
        override val knownValues = listOf(classic, ocean, sunset, pastel)
    }
}

/** Visual density of timetable views. Open; an unknown value is applied as `.comfortable` (`effective`). */
@JvmInline
value class Density(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: Density get() = if (isKnown) this else comfortable

    companion object : OpenVocabularyType<Density>(::Density) {
        val compact = Density("compact")
        val comfortable = Density("comfortable")
        override val knownValues = listOf(compact, comfortable)
    }
}

/** Who the user is; drives onboarding presets. Open; an unknown profile uses the `.other` presets (`effective`). */
@JvmInline
value class UserProfile(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: UserProfile get() = if (isKnown) this else other

    companion object : OpenVocabularyType<UserProfile>(::UserProfile) {
        val elementary = UserProfile("elementary")
        val secondary = UserProfile("secondary")
        val university = UserProfile("university")
        val other = UserProfile("other")
        override val knownValues = listOf(elementary, secondary, university, other)
    }
}

/** 12/24-hour clock preference. Open; an unknown value follows the locale like `.auto` (`effective`). */
@JvmInline
value class HourCycle(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: HourCycle get() = if (isKnown) this else auto

    companion object : OpenVocabularyType<HourCycle>(::HourCycle) {
        /** Follow the locale. */
        val auto = HourCycle("auto")
        val h12 = HourCycle("h12")
        val h24 = HourCycle("h24")
        override val knownValues = listOf(auto, h12, h24)
    }
}

/**
 * How the Grid view arranges a week (human decision 2026-11-01). Open; an unknown value is shown as `.daysAsRows`
 * (`effective`).
 */
@JvmInline
value class GridLayoutStyle(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: GridLayoutStyle get() = if (isKnown) this else daysAsRows

    companion object : OpenVocabularyType<GridLayoutStyle>(::GridLayoutStyle) {
        /** Rows are days, columns are periods (the Slovak aSc layout). The default. */
        val daysAsRows = GridLayoutStyle("daysAsRows")
        /** Rows are periods, columns are days (the classic layout up to Phase 8). */
        val periodsAsRows = GridLayoutStyle("periodsAsRows")
        override val knownValues = listOf(daysAsRows, periodsAsRows)
    }
}

/** Light/dark appearance preference. Open; an unknown value follows the system like `.auto` (`effective`). */
@JvmInline
value class Appearance(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: Appearance get() = if (isKnown) this else auto

    companion object : OpenVocabularyType<Appearance>(::Appearance) {
        /** Follow the system. */
        val auto = Appearance("auto")
        val light = Appearance("light")
        val dark = Appearance("dark")
        override val knownValues = listOf(auto, light, dark)
    }
}

/**
 * Notification delivery tier, ordered `standard < timeSensitive < alarm`. Open.
 * 
 * `alarm` = AlarmKit loud alarm. Presets never use it; only user-created rules may (NOTIFICATIONS.md).
 * An unknown tier (from a newer app version) is preserved and **planned as `.standard`** (`effective`): the
 * quietest delivery, so an older app never escalates a reminder it does not understand.
 * Order: by the rank of `effective`, ties by raw value (a total order consistent with `==`).
 */
@JvmInline
value class DeliveryTier(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: DeliveryTier get() = if (isKnown) this else standard

    private val rank: Int get() = Companion.knownValues.indexOf(effective)

    override fun compareTo(other: OpenVocabulary): Int {
        val byRank = rank - DeliveryTier(other.rawValue).rank
        return if (byRank != 0) byRank else super.compareTo(other)
    }

    companion object : OpenVocabularyType<DeliveryTier>(::DeliveryTier) {
        val standard = DeliveryTier("standard")
        val timeSensitive = DeliveryTier("timeSensitive")
        val alarm = DeliveryTier("alarm")
        override val knownValues = listOf(standard, timeSensitive, alarm)
    }
}

/** How absences are summarised. Open; an unknown value is treated as `.perCourse` (`effective`). */
@JvmInline
value class AbsenceMode(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: AbsenceMode get() = if (isKnown) this else perCourse

    companion object : OpenVocabularyType<AbsenceMode>(::AbsenceMode) {
        /** Per subject × lesson type, compared with allowances (university). */
        val perCourse = AbsenceMode("perCourse")
        /** One total of missed lessons (schools). */
        val overall = AbsenceMode("overall")
        override val knownValues = listOf(perCourse, overall)
    }
}

/**
 * What happens to ISO-week parity across a 53-week ISO year (2026, 2032 …). Open vocabulary (opened
 * pre-freeze): an unknown policy round-trips and is applied as `.strict` (`effective`), the literal reading of
 * the printed week number (DOMAIN_MODEL §4.3, §5).
 */
@JvmInline
value class ISOWeekParityPolicy(override val rawValue: String) : OpenVocabulary {
    override val knownValues get() = Companion.knownValues
    override fun toString() = rawValue
    val effective: ISOWeekParityPolicy get() = if (isKnown) this else strict

    companion object : OpenVocabularyType<ISOWeekParityPolicy>(::ISOWeekParityPolicy) {
        /** Use the ISO week number literally: W53 and the following W01 are both odd, so the cycle repeats a week. */
        val strict = ISOWeekParityPolicy("strict")
        /** Keep alternating across the year boundary as if weeks were counted continuously (no repeated week). */
        val continuous = ISOWeekParityPolicy("continuous")
        override val knownValues = listOf(strict, continuous)
    }
}

// Closed enums: adding a case requires a schema version bump.

/** Task priority, ordered `low < normal < high < urgent`. */
enum class TaskPriority { low, normal, high, urgent }

/** Whether a reminder rule came from a profile preset or was created/edited by the user. */
enum class RuleOrigin { preset, user }
