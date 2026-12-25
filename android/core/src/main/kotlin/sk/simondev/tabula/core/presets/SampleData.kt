package sk.simondev.tabula.core.presets

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.PalettePack
import java.time.Instant

/**
 * "Use sample data" content for a freshly onboarded timetable. Sample text is defined as catalog keys and turned into ordinary, editable user
 * text through the injected `localize`. Rooms/buildings are language-neutral codes ("101", "A1.02").
 */
object SampleData {
    /** The generated entities. */
    data class Content(
        val subjects: List<Subject>,
        val lessons: List<Lesson>,
        /** One sample homework. */
        val tasks: List<TaskItem>,
        /** One sample exam. */
        val exams: List<Exam>,
    ) {
        /** [into] with this content appended. */
        fun merged(into: TabulaDatabase): TabulaDatabase = into.copy(
            subjects = into.subjects + subjects, lessons = into.lessons + lessons, tasks = into.tasks + tasks, exams = into.exams + exams,
        )
    }

    /** Sample subjects per profile: catalog key suffix after `sample.subject.` to an emoji. */
    internal fun seeds(profile: UserProfile): List<Pair<String, String>> = when (profile.effective) {
        UserProfile.elementary -> listOf(
            "mathematics" to "📐", "nativeLanguage" to "📖", "foreignLanguage" to "🗣️", "science" to "🔬", "art" to "🎨", "music" to "🎵",
            "physicalEducation" to "⚽",
        )
        UserProfile.secondary -> listOf(
            "mathematics" to "📐", "nativeLanguage" to "📖", "foreignLanguage" to "🗣️", "physics" to "⚛️", "chemistry" to "🧪",
            "biology" to "🧬", "history" to "🏛️", "geography" to "🌍", "informatics" to "💻", "physicalEducation" to "⚽",
        )
        UserProfile.university -> listOf(
            "calculus" to "📈", "linearAlgebra" to "🧮", "programming" to "💻", "databases" to "🗄️", "statistics" to "📊",
            "academicWriting" to "✍️",
        )
        else -> listOf(
            "mathematics" to "📐", "nativeLanguage" to "📖", "foreignLanguage" to "🗣️", "history" to "🏛️", "physicalEducation" to "⚽",
        )
    }

    /** Catalog key of a sample subject name. */
    internal fun subjectKey(name: String): String = "sample.subject.$name"
    internal const val homeworkTitleKey = "sample.task.homework"
    internal const val examTitleKey = "sample.exam.title"
    /** The bring-list item for physical education. */
    internal const val sportsKitKey = "sample.bring.sportsKit"

    /** Every catalog key [make] may request, sorted. */
    val allKeys: List<String>
        get() = (UserProfile.knownValues.flatMap(::seeds).map { subjectKey(it.first) } + homeworkTitleKey + examTitleKey + sportsKitKey)
            .distinct().sorted()

    /** Lessons per school day in the sample timetable. */
    internal fun lessonsPerDay(profile: UserProfile): Int = when (profile.effective) {
        UserProfile.secondary -> 6
        UserProfile.university -> 3
        else -> 5
    }

    /**
     * Builds sample subjects, a week of lessons, one homework (due on the next school day) and one exam (a week later) for [timetable].
     *
     * [bellSchedule]: the timetable's default bell schedule when it uses one; null → explicit times based on the free-form default duration.
     * [palette]: colours for the subjects, assigned in order. [localize] resolves a catalog key into user text in the current language.
     */
    fun make(
        profile: UserProfile, timetable: Timetable, bellSchedule: BellSchedule?, palette: PalettePack = PalettePack.classic,
        today: LocalDate, localize: (LocalizedText) -> String, ids: IDGenerator, clock: TimestampClock, now: Instant,
    ): Content {
        val isUniversity = profile == UserProfile.university
        fun meta() = EntityMeta.created(at = clock.tick(now))
        val seeds = seeds(profile)
        val subjects = seeds.mapIndexed { index, (name, symbol) ->
            val color = palette.colors[index % palette.colors.size]
            val building = if (index % 2 == 0) "A" else "B"
            Subject(
                id = ids.next(), meta = meta(), timetableID = timetable.id, name = localize(LocalizedText(subjectKey(name))),
                color = color.value, colorName = TextValue.Key(color.nameKey), symbol = SubjectSymbol.Emoji(symbol),
                defaultRoom = if (isUniversity) "${building}1.0${index + 1}" else "${101 + index}",
                defaultBuilding = if (isUniversity) building else null, sortIndex = index,
            )
        }

        val rotation = timetable.rotation
        val days: List<DayKey> = if (rotation is RotationScheme.DayCycle) (1..maxOf(1, rotation.cycle.length)).map(DayKey::CycleDay)
        else timetable.enabledDays.sorted().map(DayKey::Weekday)
        val slots = makeSlots(profile, timetable, bellSchedule)
        val lessonTypes = listOf(LessonType.lecture, LessonType.seminar, LessonType.lab)
        val lessons = days.flatMapIndexed { dayIndex, day ->
            slots.mapIndexed { slotIndex, slot ->
                val seedIndex = (dayIndex * 2 + slotIndex) % seeds.size
                Lesson(
                    id = ids.next(), meta = meta(), timetableID = timetable.id, subjectID = subjects[seedIndex].id,
                    occurrence = LessonOccurrenceRule(day), slot = slot,
                    lessonType = if (isUniversity) lessonTypes[(dayIndex + slotIndex) % lessonTypes.size] else null,
                    bringList = if (seeds[seedIndex].first == "physicalEducation") listOf(localize(LocalizedText(sportsKitKey))) else emptyList(),
                )
            }
        }

        val schoolDays = timetable.enabledDays.ifEmpty { Weekday.workweek }
        val task = TaskItem(
            id = ids.next(), meta = meta(), title = localize(LocalizedText(homeworkTitleKey)),
            kind = if (isUniversity) TaskKind.assignment else TaskKind.homework, subjectID = subjects.first().id,
            timetableID = timetable.id, due = TaskDue.Date(nextSchoolDay(today, schoolDays)),
        )
        val exam = Exam(
            id = ids.next(), meta = meta(), timetableID = timetable.id, subjectID = subjects[1].id,
            title = localize(LocalizedText(examTitleKey)), kind = if (isUniversity) ExamKind.written else ExamKind.test,
            date = nextSchoolDay(today.adding(days = 6), schoolDays),
        )
        return Content(subjects, lessons, listOf(task), listOf(exam))
    }

    /** The first date after [after] whose weekday is in [days] (the next day if [days] is empty). */
    internal fun nextSchoolDay(after: LocalDate, days: Set<Weekday>): LocalDate =
        (1..7).map(after::adding).let { week -> week.firstOrNull { it.weekday in days } ?: week.first() }

    private fun makeSlots(profile: UserProfile, timetable: Timetable, bellSchedule: BellSchedule?): List<LessonSlot> {
        val count = lessonsPerDay(profile)
        val periods = bellSchedule?.lessonPeriods.orEmpty()
        if (periods.isNotEmpty()) return periods.take(count).map { LessonSlot.Period(it.id, span = 1) }
        val duration = (timetable.timeStructure as? TimeStructure.FreeForm)?.defaultDurationMinutes
            ?.takeIf { it in 1 until LocalTime.minutesPerDay } ?: 90
        return (0 until count).mapNotNull { index ->
            val start = LocalTime.of(8 * 60 + index * (duration + 15))
            start?.adding(minutes = duration)?.let { end -> LessonSlot.Time(start, end) }
        }
    }
}
