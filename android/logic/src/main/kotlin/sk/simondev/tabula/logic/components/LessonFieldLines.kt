package sk.simondev.tabula.logic.components

import sk.simondev.tabula.core.model.FieldVisibility
import sk.simondev.tabula.core.model.LessonField
import sk.simondev.tabula.core.model.ResolvedLesson
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.theme.AppSymbol

/** One optional field of a lesson, ready to display: icon + value. [symbol] is decorative (TalkBack reads `LessonAccessibilityLabel`). */
sealed class LessonFieldLine(val field: LessonField, val symbol: AppSymbol) {
    data class Room(val value: String) : LessonFieldLine(LessonField.room, AppSymbol.room)
    data class Building(val value: String) : LessonFieldLine(LessonField.building, AppSymbol.building)
    data class Teacher(val value: String) : LessonFieldLine(LessonField.teacher, AppSymbol.teacher)
    data class LessonType(val value: sk.simondev.tabula.core.model.LessonType) : LessonFieldLine(LessonField.lessonType, AppSymbol.lessonType)
    data class Notes(val value: String) : LessonFieldLine(LessonField.notes, AppSymbol.notes)
    /** Non-empty bring list (user order). */
    data class Bring(val items: List<String>) : LessonFieldLine(LessonField.bringList, AppSymbol.bringList)

    val id: String get() = this.field.rawValue
    val symbolName: String get() = symbol.rawValue

    /** The value text. The bring list is a locale list ("A, B and C"). */
    fun text(renderer: LocalizedTextRenderer): String = when (this) {
        is Room -> value
        is Building -> value
        is Teacher -> value
        is Notes -> value
        is LessonType -> VisibleLessonFields.name(value, renderer)
        is Bring -> renderer.formatter.list(items)
    }
}

/** Builds field lines in a fixed reading order. */
object LessonFieldLines {
    /** Every visible, non-empty field, optionally restricted to [only] (e.g. a compact tile shows room + teacher). */
    fun make(fields: VisibleLessonFields, only: Set<LessonField>? = null): List<LessonFieldLine> = listOfNotNull(
        fields.room?.let(LessonFieldLine::Room),
        fields.building?.let(LessonFieldLine::Building),
        fields.teacher?.let(LessonFieldLine::Teacher),
        fields.lessonType?.let(LessonFieldLine::LessonType),
        fields.notes?.let(LessonFieldLine::Notes),
        fields.bringList.ifEmpty { null }?.let(LessonFieldLine::Bring),
    ).filter { only == null || it.field in only }

    /** The lines of [lesson] under [visibility]. */
    fun make(lesson: ResolvedLesson, visibility: FieldVisibility, only: Set<LessonField>? = null): List<LessonFieldLine> =
        make(VisibleLessonFields.of(lesson, visibility), only)
}
