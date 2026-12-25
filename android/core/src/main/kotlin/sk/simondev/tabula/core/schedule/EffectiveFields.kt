package sk.simondev.tabula.core.schedule

import sk.simondev.tabula.core.model.Lesson
import sk.simondev.tabula.core.model.LessonPatch
import sk.simondev.tabula.core.model.LessonType
import sk.simondev.tabula.core.model.OneOffLesson
import sk.simondev.tabula.core.model.Subject
import sk.simondev.tabula.core.support.isSpaceOrNewline

data class EffectiveFields(
    val room: String?,
    val building: String?,
    val teacher: String?,
    val lessonType: LessonType?,
    val notes: String?,
    val bringList: List<String>,
) {
    fun differences(to: EffectiveFields): List<ModificationReason> = listOfNotNull(
        ModificationReason.roomChanged.takeIf { room != to.room },
        ModificationReason.buildingChanged.takeIf { building != to.building },
        ModificationReason.teacherChanged.takeIf { teacher != to.teacher },
        ModificationReason.lessonTypeChanged.takeIf { lessonType != to.lessonType },
        ModificationReason.notesChanged.takeIf { notes != to.notes },
        ModificationReason.bringListChanged.takeIf { bringList != to.bringList },
    )

    companion object {
        /** Patch, else the lesson's own value, else the subject's default. A blank patch clears the field. */
        fun of(lesson: Lesson, subject: Subject?, patch: LessonPatch? = null) = EffectiveFields(
            resolve(lesson.room, subject?.defaultRoom, patch?.room),
            resolve(lesson.building, subject?.defaultBuilding, patch?.building),
            resolve(lesson.teacher, subject?.defaultTeacher, patch?.teacher),
            (patch?.lessonType ?: lesson.lessonType)?.takeUnless { isBlank(it.rawValue) },
            resolve(lesson.notes, null, patch?.notes),
            (patch?.bringList ?: lesson.bringList).filterNot(::isBlank),
        )

        fun of(oneOff: OneOffLesson, subject: Subject?) = EffectiveFields(
            resolve(oneOff.room, subject?.defaultRoom, null),
            resolve(oneOff.building, subject?.defaultBuilding, null),
            resolve(oneOff.teacher, subject?.defaultTeacher, null),
            oneOff.lessonType?.takeUnless { isBlank(it.rawValue) },
            resolve(oneOff.notes, null, null),
            oneOff.bringList.filterNot(::isBlank),
        )

        fun resolve(own: String?, subjectDefault: String?, patch: String?): String? =
            if (patch != null) patch.takeUnless(::isBlank)
            else own?.takeUnless(::isBlank) ?: subjectDefault?.takeUnless(::isBlank)

        fun isBlank(text: String): Boolean = text.all(::isSpaceOrNewline)
    }
}

/** This patch with every field that [later] sets replaced. */
fun LessonPatch.merging(later: LessonPatch): LessonPatch = LessonPatch(
    later.subjectID ?: subjectID, later.slot ?: slot, later.room ?: room, later.building ?: building, later.teacher ?: teacher,
    later.lessonType ?: lessonType, later.notes ?: notes, later.bringList ?: bringList,
)
