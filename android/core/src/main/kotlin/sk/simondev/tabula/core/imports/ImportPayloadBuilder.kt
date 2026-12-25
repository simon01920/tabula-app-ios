package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.support.trimBlank
import sk.simondev.tabula.core.theme.PalettePack

object ImportPayloadBuilder {
    /** The reviewed candidate as a share payload, so that it goes in the same checked way as someone's share code. */
    fun payload(from: ImportCandidate, name: String, bellScheduleName: String, emoji: String? = null): SharePayloadV1 {
        val lessons = from.lessons.filter { it.subject.trimBlank().isNotEmpty() }
        val names = lessons.map { it.subject }.distinct()
        val colors = PalettePack.classic.colors
        val subjects = names.mapIndexed { index, subject ->
            val color = colors[index % colors.size]
            ShareSubject(subject, color = color.value, colorName = TextValue.Key(color.nameKey), sortIndex = index)
        }
        val subjectIndex = names.withIndex().associate { (index, subject) -> subject to index }
        // Lessons with their own times (a calendar week) need no bell schedule.
        val commonLength = lessons.mapNotNull { it.times }.filter { from.isTimed }.groupingBy { it.start.minutes(it.end) }.eachCount()
            .maxWithOrNull(compareBy({ it.value }, { -it.key }))?.key ?: 60
        val shareLessons = lessons.map { lesson ->
            ShareLesson(
                subjectIndex.getValue(lesson.subject), DayKey.Weekday(lesson.day),
                lesson.cycleWeeks.takeIf { from.weekCycleLength != null },
                lesson.times?.takeIf { from.isTimed }?.let { ShareLessonSlot.Time(it.start, it.end) }
                    ?: ShareLessonSlot.Period(lesson.period, maxOf(1, lesson.span)),
                room = lesson.room, building = lesson.building, teacher = lesson.teacher, lessonType = lesson.lessonType,
                notes = lesson.notes,
            )
        }
        val payload = SharePayloadV1(
            ShareTimetable(
                name, emoji, (from.days + lessons.map { it.day }).toSet().ifEmpty { Weekday.workweek },
                from.weekCycleLength?.let {
                    RotationScheme.WeekCycle(WeekCycle(it, WeekCycleAnchor.IsoWeekParity(ISOWeekParityPolicy.strict, 0)))
                } ?: RotationScheme.None,
                timeStructure = if (from.isTimed) ShareTimeStructure.FreeForm(commonLength) else ShareTimeStructure.BellSchedule(0),
                fieldVisibility = setOfNotNull(
                    LessonField.room.takeIf { lessons.any { it.room != null } },
                    LessonField.teacher.takeIf { lessons.any { it.teacher != null } },
                    LessonField.building.takeIf { lessons.any { it.building != null } },
                    LessonField.lessonType.takeIf { lessons.any { it.lessonType != null } },
                    LessonField.notes.takeIf { lessons.any { it.notes != null } },
                ),
            ),
            subjects,
            if (from.isTimed) emptyList() else listOf(ShareBellSchedule(
                bellScheduleName, from.periods.map { SharePeriod(it.number, it.number.toString(), it.start, it.end) },
            )),
            shareLessons,
        )
        payload.validate()
        return payload
    }
}
