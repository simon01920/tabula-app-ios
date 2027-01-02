import Foundation

// A calendar file as a `SchoolSnapshot` (SCHOOL_SYNC_MAIS §1): the general part, used by MAIS exports and by refreshing calendar
// links. ICSImport's reader and expansion find the dated occurrences (repeats, exceptions, time zones); here they become weekly
// lessons with date ranges. A week without the lesson ends its range (the snapshot has no "No school" breaks), so the lessons
// resolve to exactly the file's occurrences. IDs come from the content, never from the UID, which is new in every export.

/// The text of one event that says what it is (already unescaped).
public struct ICSEventText: Hashable, Sendable {
    public var summary: String
    public var description: String
    public var location: String
    /// CATEGORIES, comma-separated.
    public var categories: String

    public init(summary: String, description: String = "", location: String = "", categories: String = "") {
        self.summary = summary
        self.description = description
        self.location = location
        self.categories = categories
    }
}

/// What an event is. `exam != nil` makes every date of it an exam instead of a lesson.
public struct ICSEventInfo: Hashable, Sendable {
    public var subject: String
    /// The subject's code at the school ("2619611"); it identifies the subject when given.
    public var code: String?
    public var lessonType: LessonType?
    /// The groups the event is for; empty = everybody.
    public var groups: [String]
    public var teacher: String?
    public var room: String?
    public var building: String?
    public var exam: ExamKind?
    /// The exam's title ("Priebežný test 2"); the subject's name when `nil`.
    public var examTitle: String?

    public init(subject: String, code: String? = nil, lessonType: LessonType? = nil, groups: [String] = [], teacher: String? = nil,
                room: String? = nil, building: String? = nil, exam: ExamKind? = nil, examTitle: String? = nil) {
        self.subject = subject
        self.code = code
        self.lessonType = lessonType
        self.groups = groups
        self.teacher = teacher
        self.room = room
        self.building = building
        self.exam = exam
        self.examTitle = examTitle
    }

    /// Any calendar: subject and type from SUMMARY as the calendar import reads them (else the type from CATEGORIES), the room
    /// from LOCATION, a group ("2. skupina") or a teacher ("Ing. …") from DESCRIPTION when it is clearly one, an exam when
    /// SUMMARY or CATEGORIES says so as a whole word.
    public static func standard(_ text: ICSEventText, languages: [String]) -> ICSEventInfo? {
        var (subject, type) = ICSExpansion.splitTitle(ICSExpansion.clean(text.summary), languages: languages)
        guard !subject.isEmpty else { return nil }
        if type == nil {
            type = text.categories.split(separator: ",").lazy
                .compactMap { ImportVocabulary.lessonType(String($0), bracketed: false, languages: languages) }.first
        }
        let room = ICSExpansion.clean(text.location)
        let exam = ICSSchoolText.examKind(text.summary) ?? ICSSchoolText.examKind(text.categories)
        return ICSEventInfo(subject: subject, lessonType: type, groups: ICSSchoolText.group(text.description).map { [$0] } ?? [],
                            teacher: ICSSchoolText.teacher(text.description), room: room.isEmpty ? nil : room, exam: exam,
                            examTitle: exam == nil ? nil : ICSExpansion.clean(text.summary))
    }
}

/// A snapshot made from a calendar file, with what was left out.
public struct ICSSchoolCalendarResult: Hashable, Sendable {
    public var snapshot: SchoolSnapshot
    /// Notices of the calendar import (left-out events, converted time zones, cut periods).
    public var notices: [ICSImportNotice]
    /// Events of other groups than the chosen one.
    public var otherGroups: Int
    /// **Pass this as `SchoolSyncPlanner.plan(previous:)`** (calendar links and MAIS; EduPage has no such result and passes its
    /// own last snapshot): the `previous` given to `snapshot`, or, on a phone without one, `snapshot` with the lessons recognised
    /// in `database` in place of the file's. The planner then treats the first sync of a second phone as a refresh: stored runs
    /// the file now splits differently end yesterday or go, instead of staying beside the new ones. `nil` = nothing known.
    public var plannerPrevious: SchoolSnapshot?

    /// No lesson and no exam: apply nothing and keep the previous snapshot.
    public var isEmpty: Bool { snapshot.timetable == nil && snapshot.exams == nil }

    /// Everything to show, in order.
    public var texts: [LocalizedText] {
        notices.map(\.text) + (otherGroups > 0 ? [LocalizedText(key: ICSSchoolCalendar.otherGroupsKey, args: [.integer(otherGroups)])] : [])
    }
}

/// A read calendar file: pick a group from `groups`, then make the snapshot.
public struct ICSSchoolCalendar: Sendable {
    static let otherGroupsKey = "schoolSync.calendar.notice.otherGroups"
    public static var allL10nKeys: [String] { [otherGroupsKey] }

    let file: ICSFile
    let infos: [ICSEventInfo?]
    /// Every group named in the file, in natural order ("2. skupina" before "10. skupina").
    public let groups: [String]
    /// Events in the file.
    public var eventCount: Int { file.events.count }

    /// Reads `data`; `describe` says what each event is (`nil` = not readable, counted as such).
    public static func read(_ data: Data, describe: (ICSEventText) -> ICSEventInfo?) throws(ICSImportError) -> ICSSchoolCalendar {
        let file = try ICSReader.read(data)
        let infos = file.events.map {
            describe(ICSEventText(summary: $0.summary, description: $0.description, location: $0.location, categories: $0.categories))
        }
        let names: Set<String> = Set(infos.flatMap { (info: ICSEventInfo?) -> [String] in info?.groups ?? [] })
        let groups = names.sorted { (a: String, b: String) -> Bool in
            let order = a.compare(b, options: [.numeric, .caseInsensitive])
            return order == .orderedSame ? a < b : order == .orderedAscending
        }
        return ICSSchoolCalendar(file: file, infos: infos, groups: groups)
    }

    /// The snapshot for `group` (`nil` = every event). Events for everybody are always in. `timeZone` is the zone of floating
    /// times and of the result; `today` fixes the imported period (`ICSImport.period`).
    ///
    /// `window`: the dates a feed covers when it holds only part of the timetable ("today and the next 14 days", one term);
    /// lessons and exams outside it are never deleted by the planner, and a lesson that left it keeps its earlier weeks.
    /// `nil` = the file is the whole timetable: whatever left it is gone.
    ///
    /// A calendar without any lesson or exam (holidays, an empty window) gives a snapshot with `timetable` and `exams` `nil`:
    /// it changes nothing, and the caller keeps its previous snapshot (`ICSSchoolCalendarResult.isEmpty`).
    ///
    /// `previous`: the last snapshot of this feed. A run that continues one of its lessons (same slot, overlapping or adjacent
    /// dates) keeps that lesson's external ID, so neither a moving window nor a dropped week renames a lesson (and loses the
    /// user's notes on it). Pass it on every refresh.
    ///
    /// `database`: without a saved `previous` (a second phone, a reinstall) the lessons the timetable already has are recognised by
    /// their derived IDs and used in its place, so they are not shown twice. **Pass it whenever `previous` is `nil`**, the first
    /// connect included (this phone cannot know whether another one connected the feed already): left out, every lesson another
    /// phone made is added a second time beside it (pinned by `aSecondPhoneRecognisesLessonsWhoseStartMovedLater`). Then plan with
    /// the result's `plannerPrevious`, not `previous`.
    public func snapshot(source: String, scope: String, name: String, group: String?, timeZone: TimeZone, today: LocalDate,
                         window: LocalDateRange? = nil, previous: SchoolSnapshot? = nil,
                         database: TabulaDatabase? = nil) throws(ICSImportError) -> ICSSchoolCalendarResult {
        // Each kept event's SUMMARY becomes the index of its info, so the expansion keeps what tells lessons apart.
        var kept = file
        kept.events = []
        var keys: [ICSEventInfo] = []
        var keyIndex: [ICSEventInfo: Int] = [:]
        var titles: [String: (subject: String, type: LessonType?)] = [:]
        var otherGroups = 0
        for (event, found) in zip(file.events, infos) {
            var event = event
            event.location = ""
            guard var info = found else {
                event.summary = ""
                kept.events.append(event)
                continue
            }
            if let group, !info.groups.isEmpty, !info.groups.contains(group) {
                otherGroups += 1
                continue
            }
            info.groups = []
            let index = keyIndex[info] ?? keys.count
            if index == keys.count {
                keys.append(info)
                keyIndex[info] = index
            }
            event.summary = String(index)
            titles[event.summary] = (event.summary, nil)
            kept.events.append(event)
        }
        var expansion = ICSExpansion(file: kept, timeZone: timeZone, period: ICSImport.period(today: today), languages: [], titles: titles)
        try expansion.run()
        guard !expansion.occurrences.isEmpty else {
            return ICSSchoolCalendarResult(snapshot: SchoolSnapshot(source: source, scope: scope, name: name), notices: expansion.notices,
                                           otherGroups: otherGroups)
        }

        let known = previous?.timetable?.lessons ?? database.map { database in
            let slots = Set(expansion.occurrences.compactMap { occurrence -> String? in
                let info = keys[Int(occurrence.subject)!]
                return info.exam != nil ? nil : Self.slotKey(Self.subjectID(info), info.lessonType, occurrence.date.weekday, occurrence.start,
                                                             occurrence.end, info.room, info.building)
            })
            return Self.recovered(from: database, source: source, scope: scope, subjects: keys.map(Self.subjectID), slots: slots)
        } ?? []
        let refreshing = previous != nil || !known.isEmpty
        var slots: [Slot: [LocalDate]] = [:]
        var exams: [String: SchoolExam] = [:]
        // The expansion is a Set: in file order (the key index), so two exams sharing an ID keep the first one's kind every run.
        for occurrence in expansion.occurrences.sorted(by: {
            (Int($0.subject)!, $0.date, $0.start, $0.end) < (Int($1.subject)!, $1.date, $1.start, $1.end)
        }) {
            let info = keys[Int(occurrence.subject)!]
            if let kind = info.exam {
                let id = [Self.subjectID(info), occurrence.date.isoString, occurrence.start.isoString, occurrence.end.isoString,
                          info.examTitle ?? ""].joined(separator: "|")
                guard exams[id] == nil else { continue }
                let notes = ["\(occurrence.start.isoString)–\(occurrence.end.isoString)", info.room, info.building].compactMap { $0 }
                exams[id] = SchoolExam(externalID: id, subjectID: Self.subjectID(info), title: info.examTitle ?? info.subject, kind: kind,
                                       date: occurrence.date, notes: notes.joined(separator: " · "))
            } else if !refreshing || occurrence.date >= today {
                // On a refresh the past is frozen (SCHOOL_SYNC §2): runs are built from today on, so a week dropped from the past
                // can neither split a run nor turn a weekly lesson into an A/B one.
                slots[Slot(key: Int(occurrence.subject)!, weekday: occurrence.date.weekday, start: occurrence.start, end: occurrence.end),
                      default: []].append(occurrence.date)
            }
        }

        let lessons = Self.lessons(slots, keys: keys, previous: known, today: today,
                                   anchor: previous?.timetable?.weekCycle?.anchorDate ?? database.flatMap { Self.cycleAnchor($0, source: source, scope: scope) })
        var subjects: [String: SchoolSubject] = [:]
        for info in keys.sorted(by: { ($0.subject, $0.code ?? "") < ($1.subject, $1.code ?? "") }) where subjects[Self.subjectID(info)] == nil {
            subjects[Self.subjectID(info)] = SchoolSubject(externalID: Self.subjectID(info), name: info.subject)
        }
        let used = Set(lessons.lessons.map(\.subjectID)).union(exams.values.map { $0.subjectID ?? "" })
        let snapshot = SchoolSnapshot(
            source: source, scope: scope, name: name,
            subjects: subjects.values.filter { used.contains($0.externalID) }.sorted { ($0.name, $0.externalID) < ($1.name, $1.externalID) },
            // Only exams in the file (an exam window): the lessons were not read, so they stay as they are.
            timetable: lessons.lessons.isEmpty ? nil : SchoolTimetable(periods: [], days: Weekday.workweek.union(lessons.lessons.map(\.weekday)),
                                                                       weekCycle: lessons.cycle, lessons: lessons.lessons, range: window),
            // No exam in the file: not read (an empty part would ask the user about a "suspicious" answer every time).
            exams: exams.isEmpty ? nil : SchoolPart(items: exams.values.sorted { ($0.date, $0.externalID) < ($1.date, $1.externalID) }, range: window))
        // What the stored timetable already has: its lessons, days and cycle (so a cycle found now is written).
        var recognised = snapshot
        recognised.timetable?.lessons = known
        let storedID = SchoolSyncPlanner.timetableID(source: source, scope: scope)
        if let stored = database?.timetables.first(where: { $0.id == storedID }) { recognised.timetable?.days = stored.enabledDays }
        recognised.timetable?.weekCycle = database.flatMap { Self.cycleAnchor($0, source: source, scope: scope) }
            .map { SchoolWeekCycle(length: 2, labels: nil, anchorDate: $0, anchorWeek: 1) }
        return ICSSchoolCalendarResult(snapshot: snapshot, notices: expansion.notices, otherGroups: otherGroups,
                                       plannerPrevious: previous ?? (known.isEmpty ? nil : recognised))
    }

    // MARK: Lessons

    private struct Slot: Hashable {
        var key: Int
        var weekday: Weekday
        var start: LocalTime
        var end: LocalTime
    }

    /// The lessons of this feed's timetable in `database`, with the external IDs they were made from: each candidate (slot, "ab",
    /// first date, "#2"…, "|again" generations) is hashed and compared with the lesson's ID. The first date is the lesson's start
    /// or up to 8 turns (7 or 14 days) before or after it: a run keeps its ID when the file drops its first weeks or adds weeks
    /// before them. Only lessons in one of
    /// `slots` (the file's) are tried. A lesson the user changed in room, building or time is not found (it stays; the feed's run
    /// is then added next to it), nor one whose start moved more than 8 turns.
    static func recovered(from database: TabulaDatabase, source: String, scope: String, subjects: [String],
                          slots: Set<String>) -> [SchoolLesson] {
        let timetableID = SchoolSyncPlanner.timetableID(source: source, scope: scope)
        let subjectByID = Dictionary(Set(subjects).map { (SchoolSyncPlanner.id("subject", $0, source: source, scope: scope) as Subject.ID, $0) },
                                     uniquingKeysWith: { first, _ in first })
        var result: [SchoolLesson] = []
        for lesson in database.lessons where !lesson.isDeleted && lesson.timetableID == timetableID {
            guard let subject = subjectByID[lesson.subjectID], case let .time(start, end) = lesson.slot, case .range(let range) = lesson.validity,
                  case .weekday(let weekday) = lesson.occurrence.day else { continue }
            let slot = slotKey(subject, lesson.lessonType, weekday, start, end, lesson.room, lesson.building)
            guard slots.contains(slot) else { continue }
            let step = lesson.occurrence.cycleWeeks == nil ? 7 : 14
            let bases = ([0] + (1...8).flatMap { [$0, -$0] }).map { slot + "|" + (step == 7 ? "" : "ab") + range.start.adding(days: -step * $0).isoString }
            let found = bases.lazy.flatMap { base in ([""] + (2...6).map { "#\($0)" }).map { base + $0 } }.first { external in
                ["", "|again", "|again|again"].contains { SchoolSyncPlanner.id("lesson", external + $0, source: source, scope: scope) == lesson.id }
            }
            guard let external = found else { continue }
            result.append(SchoolLesson(externalID: external, subjectID: subject, weekday: weekday, cycleWeeks: lesson.occurrence.cycleWeeks,
                                       start: start, end: end, validity: range, room: lesson.room, building: lesson.building,
                                       teacher: lesson.teacher, lessonType: lesson.lessonType))
        }
        return result.sorted { $0.externalID < $1.externalID }
    }

    /// Week 1 of the stored timetable's A/B cycle, so a second phone counts the same weeks.
    static func cycleAnchor(_ database: TabulaDatabase, source: String, scope: String) -> LocalDate? {
        let id = SchoolSyncPlanner.timetableID(source: source, scope: scope)
        guard let timetable = database.timetables.first(where: { $0.id == id && !$0.isDeleted }), case .weekCycle(let cycle) = timetable.rotation,
              case .referenceWeek(let date, 1) = cycle.anchor else { return nil }
        return date
    }

    static func slotKey(_ subject: String, _ type: LessonType?, _ weekday: Weekday, _ start: LocalTime?, _ end: LocalTime?, _ room: String?,
                        _ building: String?) -> String {
        [subject, type?.rawValue ?? "", String(weekday.rawValue), start?.isoString ?? "", end?.isoString ?? "", room ?? "", building ?? ""]
            .joined(separator: "|")
    }

    static func subjectID(_ info: ICSEventInfo) -> String {
        info.code.map { "code:" + $0 } ?? "name:" + ImportText.fold(info.subject)
    }

    /// Weekly lessons that resolve to exactly the dates of each slot: a run of every week, or of every second week (A/B, at
    /// least three dates), ends where a week is missing. Week 1 of the cycle is the week of the first lesson.
    ///
    /// The ID is the slot (subject, type, weekday, times, place) and the run's first date, so a lesson that moves or is renamed is
    /// a new one (the old one leaves). A run that continues a lesson of `previous` (the same slot, dates overlapping or within one
    /// step) keeps that lesson's ID instead: IDs never depend on where a window starts. When a dropped week split it, the ID goes
    /// to the run that reaches today, else to the run in the past (the planner keeps the past and adds no past-only lesson), else
    /// to the future run it overlaps most.
    /// `anchor`: week 1 of an A/B cycle found earlier, so the cycle does not move with a window (else the week of the first lesson).
    private static func lessons(_ slots: [Slot: [LocalDate]], keys: [ICSEventInfo], previous: [SchoolLesson],
                                today: LocalDate, anchor known: LocalDate?) -> (lessons: [SchoolLesson], cycle: SchoolWeekCycle?) {
        guard let first = slots.values.flatMap({ $0 }).min() else { return ([], nil) }
        let anchor = known ?? first.adding(days: -LocalDate.floorMod(first.weekday.rawValue - Weekday.monday.rawValue, 7))
        func cycleWeek(_ date: LocalDate) -> Int { LocalDate.floorMod(anchor.days(to: date) / 7, 2) + 1 }

        var lessons: [(lesson: SchoolLesson, teacher: String)] = []
        var isAlternating = false
        for (slot, dates) in slots {
            let info = keys[slot.key]
            var remaining = Set(dates)
            for date in dates.sorted() where remaining.contains(date) {
                func chain(_ step: Int) -> [LocalDate] {
                    var result = [date]
                    while remaining.contains(result.last!.adding(days: step)) { result.append(result.last!.adding(days: step)) }
                    return result
                }
                let weekly = chain(7), alternate = chain(14)
                let alternates = alternate.count > weekly.count && alternate.count >= 3
                let run = alternates ? alternate : weekly
                remaining.subtract(run)
                isAlternating = isAlternating || alternates
                // Every second week is another lesson than every week (the past of one must not turn into the other).
                let id = slotKey(subjectID(info), info.lessonType, slot.weekday, slot.start, slot.end, info.room, info.building)
                    + "|" + (alternates ? "ab" : "") + date.isoString
                lessons.append((SchoolLesson(externalID: id, subjectID: subjectID(info), weekday: slot.weekday,
                                             cycleWeeks: alternates ? [cycleWeek(date)] : nil, start: slot.start, end: slot.end,
                                             validity: LocalDateRange(start: date, end: run.last!), room: info.room,
                                             building: info.building, teacher: info.teacher, lessonType: info.lessonType), info.teacher ?? ""))
            }
        }
        // Lessons that differ only in the teacher share an ID: the later ones get "#2", "#3".
        lessons.sort { ($0.lesson.externalID, $0.teacher, $0.lesson.validity!.end) < ($1.lesson.externalID, $1.teacher, $1.lesson.validity!.end) }
        var seen: [String: Int] = [:]
        for index in lessons.indices {
            let id = lessons[index].lesson.externalID
            seen[id, default: 0] += 1
            if seen[id]! > 1 { lessons[index].lesson.externalID += "#\(seen[id]!)" }
        }
        // Continuations keep the ID they had: the best pairs of a lesson of `previous` and a run of the same slot go first.
        var carried = lessons.map(\.lesson)
        var taken = Set<String>(), carriedIndices = Set<Int>()
        var pairs: [(score: (Int, Int, LocalDate), old: String, index: Int)] = []
        for old in previous {
            guard let had = old.validity else { continue }
            let key = slotKey(old.subjectID, old.lessonType, old.weekday, old.start, old.end, old.room, old.building)
            let step = old.cycleWeeks == nil ? 7 : 14
            for index in carried.indices where carried[index].cycleWeeks == old.cycleWeeks {
                let lesson = carried[index]
                guard let range = lesson.validity,
                      slotKey(lesson.subjectID, lesson.lessonType, lesson.weekday, lesson.start, lesson.end, lesson.room, lesson.building) == key,
                      range.start.adding(days: -step) <= had.end, had.start.adding(days: -step) <= range.end else { continue }
                // A lesson that already took place continues only into a run that goes on from today (the planner joins the two;
                // a later run would make the weeks between show the lesson).
                if had.start < today, range.start >= today.adding(days: step) { continue }
                let overlap = max(range.start, had.start).days(to: min(range.end, had.end))
                pairs.append(((range.start < today ? 1 : 0, overlap, range.end), old.externalID, index))
            }
        }
        for pair in pairs.sorted(by: { a, b in
            (a.score.0, a.score.1, a.score.2, b.old, b.index) > (b.score.0, b.score.1, b.score.2, a.old, a.index)
        })
            where !taken.contains(pair.old) && !carriedIndices.contains(pair.index) {
            carried[pair.index].externalID = pair.old
            taken.insert(pair.old)
            carriedIndices.insert(pair.index)
        }
        // A fresh ID never takes one of `previous`: the planner would read that as the old lesson going on.
        var used = Set(previous.map(\.externalID))
        for index in carried.indices where !carriedIndices.contains(index) {
            var id = carried[index].externalID, counter = 2
            while used.contains(id) { id = carried[index].externalID + "#\(counter)"; counter += 1 }
            carried[index].externalID = id
            used.insert(id)
        }
        let sorted = carried.sorted {
            ($0.weekday, $0.start!, $0.end!, $0.validity!.start, $0.externalID) < ($1.weekday, $1.start!, $1.end!, $1.validity!.start, $1.externalID)
        }
        // A cycle found once stays: dropping it would make the past A/B lessons show every week.
        return (sorted, isAlternating || known != nil ? SchoolWeekCycle(length: 2, labels: nil, anchorDate: anchor, anchorWeek: 1) : nil)
    }
}

/// Small readers of event text shared by the calendar formats.
enum ICSSchoolText {
    /// "2. skupina", "skupina 2", "Group B", "1 sk." → the text as written; anything else → `nil`.
    static func group(_ text: String) -> String? {
        let line = ICSExpansion.clean(text)
        let words = ImportText.fold(line).split(whereSeparator: { $0 == " " || $0 == "." }).map(String.init)
        let names: Set<String> = ["skupina", "sk", "group", "gruppe", "grupa", "csoport", "kruzok"]
        guard words.count == 2, !text.contains("\n") else { return nil }
        let isNumber = { (word: String) in (1...3).contains(word.count) && word.allSatisfy(\.isNumber) }
        let isLabel = { (word: String) in (1...4).contains(word.count) && word.allSatisfy { $0.isLetter || $0.isNumber } }
        return isNumber(words[0]) && names.contains(words[1]) || names.contains(words[0]) && isLabel(words[1]) ? line : nil
    }

    /// One short line that starts with an academic title ("Ing. Jana Nováková, PhD.") → that line.
    static func teacher(_ text: String) -> String? {
        let line = ICSExpansion.clean(text)
        let words = line.split(separator: " ")
        guard let first = words.first, words.count <= 8, line.count <= 80, !text.contains("\n"), !line.contains(";"),
              ImportVocabulary.teacherTitles.contains(ImportText.fold(String(first)).trimmingCharacters(in: CharacterSet(charactersIn: ".,"))),
              words.count >= 2 else { return nil }
        return line
    }

    /// The exam kind a text names as a whole word ("Priebežný test 2", "Skúška"); `nil` when it names none.
    static func examKind(_ text: String) -> ExamKind? {
        let words = Set(ImportText.fold(text).split(whereSeparator: { !$0.isLetter }).map(String.init))
        let kinds: [(ExamKind, Set<String>)] = [
            (.quiz, ["kviz", "quiz"]),
            (.midterm, ["midterm"]),
            (.test, ["test", "pisomka", "previerka"]),
            (.oral, ["kolokvium", "colloquium"]),
            (.final, ["skuska", "zkouska", "exam", "examen", "prufung", "egzamin", "vizsga"]),
        ]
        return kinds.first { !$0.1.isDisjoint(with: words) }?.0
    }

    /// `examKind`, else more words of the app's languages that only **suggest** an exam in the calendar import's preview (the
    /// student confirms each, STUDENT_TOOLS.md §4.1); a calendar link files exams by itself and keeps `examKind`'s list.
    /// Words are whole words; the Japanese and Chinese ones, written without spaces, are found anywhere in the text.
    static func suggestedExamKind(_ text: String) -> ExamKind? {
        if let kind = examKind(text) { return kind }
        let folded = ImportText.fold(text)
        let words = Set(folded.split(whereSeparator: { !$0.isLetter }).map(String.init))
        return suggestionWords.first { !$0.words.isDisjoint(with: words) || $0.unspaced.contains { folded.contains($0) } }?.kind
    }

    private static let suggestionWords: [(kind: ExamKind, words: Set<String>, unspaced: [String])] = {
        let table: [(ExamKind, [String], [String])] = [
            (.quiz, ["kartkówka", "interro"], ["小テスト", "测验", "小测"]),
            (.midterm, ["partiel"], ["中間試験", "期中考试", "期中考試"]),
            (.test, ["zápočet", "písemka", "sprawdzian", "zaliczenie", "kolokwium", "zárthelyi", "dolgozat", "klassenarbeit", "залік",
                     "контрольна", "тест", "контролни", "kontrolni"], ["テスト"]),
            (.oral, ["colocviu", "колоквијум", "kolokvijum"], []),
            (.written, ["klausur"], []),
            (.final, ["examination", "іспит", "екзамен", "испит", "ispit"], ["試験", "考试", "考試", "期末"]),
        ]
        return table.map { entry in (entry.0, Set(entry.1.map(ImportText.fold)), entry.2.map(ImportText.fold)) }
    }()
}
