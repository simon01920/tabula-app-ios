package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.model.OverrideChange
import sk.simondev.tabula.core.model.TabulaDatabase

/**
 * The `-TabulaSeed` scenarios in another app language: every user-text field is mapped through a per-language table keyed by the Slovak
 * text ([ScenarioTranslations]). IDs, dates, times and structure are untouched, so every language shows the same moments; `sk` returns the
 * database unchanged. The onboarding sample is separate.
 */
object ScenarioLocalization {
    /** The table language for an app language ("de", "sr-Latn", "en-GB" …): the tag itself, else its language part, else `en`. */
    fun language(tag: String?): String {
        if (tag == null) return "en"
        return listOf(tag, tag.substringBefore('-').substringBefore('_')).firstOrNull { it == "sk" || it in ScenarioTranslations.tables } ?: "en"
    }

    /** [database] with its user text in [language] (resolved with [ScenarioLocalization.language]). */
    fun localized(database: TabulaDatabase, language: String?): TabulaDatabase {
        val table = ScenarioTranslations.tables[language(language)] ?: return database
        return mapText(database) { table[it] ?: it }
    }

    /** Every user-text field of [database] passed through [text]. */
    internal fun mapText(database: TabulaDatabase, text: (String) -> String): TabulaDatabase {
        fun opt(value: String?): String? = value?.let(text)
        return database.copy(
            timetables = database.timetables.map { it.copy(name = text(it.name)) },
            subjects = database.subjects.map {
                it.copy(
                    name = text(it.name), shortName = opt(it.shortName), defaultRoom = opt(it.defaultRoom),
                    defaultBuilding = opt(it.defaultBuilding), defaultTeacher = opt(it.defaultTeacher), notes = opt(it.notes),
                )
            },
            bellSchedules = database.bellSchedules.map { bell ->
                bell.copy(name = text(bell.name), periods = bell.periods.map { it.copy(label = opt(it.label)) })
            },
            lessons = database.lessons.map {
                it.copy(
                    room = opt(it.room), building = opt(it.building), teacher = opt(it.teacher), notes = opt(it.notes),
                    bringList = it.bringList.map(text),
                )
            },
            terms = database.terms.map { it.copy(name = text(it.name)) },
            breaks = database.breaks.map { it.copy(name = text(it.name)) },
            overrides = database.overrides.map { override ->
                val change = when (val change = override.change) {
                    is OverrideChange.ModifyLesson -> change.copy(
                        patch = change.patch.copy(
                            room = opt(change.patch.room), building = opt(change.patch.building), teacher = opt(change.patch.teacher),
                            notes = opt(change.patch.notes), bringList = change.patch.bringList?.map(text),
                        ),
                    )
                    is OverrideChange.AddLesson -> change.copy(
                        lesson = change.lesson.copy(
                            room = opt(change.lesson.room), building = opt(change.lesson.building), teacher = opt(change.lesson.teacher),
                            notes = opt(change.lesson.notes), bringList = change.lesson.bringList.map(text),
                        ),
                    )
                    is OverrideChange.CancelDay -> OverrideChange.CancelDay(opt(change.note))
                    else -> change
                }
                override.copy(change = change)
            },
            tasks = database.tasks.map { task ->
                task.copy(title = text(task.title), notes = opt(task.notes), subtasks = task.subtasks.map { it.copy(title = text(it.title)) })
            },
            grades = database.grades.map { it.copy(title = text(it.title)) },
            exams = database.exams.map {
                it.copy(
                    title = text(it.title), room = opt(it.room), building = opt(it.building), topics = it.topics.map(text), notes = opt(it.notes),
                )
            },
        )
    }
}
