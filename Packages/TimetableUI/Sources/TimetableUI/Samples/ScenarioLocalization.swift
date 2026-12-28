// The `-TabulaSeed` scenarios in the launch language (DEBUG screenshots: marketing site, all 13 app languages). The
// scenarios are written in Slovak; every user-text field (names, short codes, rooms, teachers, notes, bring lists,
// tasks, subtasks, exams, topics, breaks, terms) is mapped through a per-language table keyed by the Slovak text
// (ScenarioTranslations.swift). IDs, dates, times and structure are untouched, so every language shows the same
// moments; `sk` returns the database unchanged (byte-identical). The onboarding "Just look around" sample
// (TimetableCore SampleData) is separate and not affected.
import Foundation
import TimetableCore

/// Seed data in another language.
public enum ScenarioLocalization {
    #if DEBUG
    /// The table language for an app localization id ("de", "sr-Latn", "zh-Hans", "en-GB" …): the id itself, else its
    /// language part, else `en`. `sk` is the scenarios' own language.
    public static func language(for id: String?) -> String {
        guard let id else { return "en" }
        let base = String(id.prefix { $0 != "-" && $0 != "_" })
        for candidate in [id, base] where candidate == "sk" || ScenarioTranslations.tables[candidate] != nil {
            return candidate
        }
        return "en"
    }
    #endif

    /// `database` with its user text in `language` (an app localization id, resolved with `language(for:)`).
    public static func localized(_ database: TabulaDatabase, language: String?) -> TabulaDatabase {
        #if DEBUG
        guard let table = ScenarioTranslations.tables[self.language(for: language)] else { return database }
        return mapText(database) { table[$0] ?? $0 }
        #else
        return database // Release: no translation tables (DEBUG screenshots only)
        #endif
    }

    #if DEBUG
    /// Every user-text field of `database` passed through `text`.
    static func mapText(_ database: TabulaDatabase, _ text: (String) -> String) -> TabulaDatabase {
        func opt(_ value: String?) -> String? { value.map(text) }
        var db = database
        for i in db.timetables.indices { db.timetables[i].name = text(db.timetables[i].name) }
        for i in db.subjects.indices {
            db.subjects[i].name = text(db.subjects[i].name)
            db.subjects[i].shortName = opt(db.subjects[i].shortName)
            db.subjects[i].defaultRoom = opt(db.subjects[i].defaultRoom)
            db.subjects[i].defaultBuilding = opt(db.subjects[i].defaultBuilding)
            db.subjects[i].defaultTeacher = opt(db.subjects[i].defaultTeacher)
            db.subjects[i].notes = opt(db.subjects[i].notes)
        }
        for i in db.bellSchedules.indices {
            db.bellSchedules[i].name = text(db.bellSchedules[i].name)
            for p in db.bellSchedules[i].periods.indices {
                db.bellSchedules[i].periods[p].label = opt(db.bellSchedules[i].periods[p].label)
            }
        }
        for i in db.lessons.indices {
            db.lessons[i].room = opt(db.lessons[i].room)
            db.lessons[i].building = opt(db.lessons[i].building)
            db.lessons[i].teacher = opt(db.lessons[i].teacher)
            db.lessons[i].notes = opt(db.lessons[i].notes)
            db.lessons[i].bringList = db.lessons[i].bringList.map(text)
        }
        for i in db.terms.indices { db.terms[i].name = text(db.terms[i].name) }
        for i in db.breaks.indices { db.breaks[i].name = text(db.breaks[i].name) }
        for i in db.overrides.indices {
            switch db.overrides[i].change {
            case .modifyLesson(let id, var patch):
                patch.room = opt(patch.room); patch.building = opt(patch.building); patch.teacher = opt(patch.teacher)
                patch.notes = opt(patch.notes); patch.bringList = patch.bringList?.map(text)
                db.overrides[i].change = .modifyLesson(id, patch)
            case .addLesson(var lesson):
                lesson.room = opt(lesson.room); lesson.building = opt(lesson.building); lesson.teacher = opt(lesson.teacher)
                lesson.notes = opt(lesson.notes); lesson.bringList = lesson.bringList.map(text)
                db.overrides[i].change = .addLesson(lesson)
            case .cancelDay(let note):
                db.overrides[i].change = .cancelDay(note: opt(note))
            case .cancelLesson, .useBellSchedule, .followDay, .unknown:
                break
            }
        }
        for i in db.tasks.indices {
            db.tasks[i].title = text(db.tasks[i].title)
            db.tasks[i].notes = opt(db.tasks[i].notes)
            for s in db.tasks[i].subtasks.indices { db.tasks[i].subtasks[s].title = text(db.tasks[i].subtasks[s].title) }
        }
        for i in db.grades.indices { db.grades[i].title = text(db.grades[i].title) }
        for i in db.exams.indices {
            db.exams[i].title = text(db.exams[i].title)
            db.exams[i].room = opt(db.exams[i].room)
            db.exams[i].building = opt(db.exams[i].building)
            db.exams[i].topics = db.exams[i].topics.map(text)
            db.exams[i].notes = opt(db.exams[i].notes)
        }
        return db
    }
    #endif
}
