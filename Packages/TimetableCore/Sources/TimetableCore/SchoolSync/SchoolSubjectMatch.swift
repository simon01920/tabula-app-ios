import Foundation

/// Where the school's subjects go when grades, tasks and exams are synced into the user's own timetable (SCHOOL_SYNC §2). For
/// each school subject, in this order:
/// 1. the subject the connection kept from the last time or the student chose (`matches`), also a deleted one (it stays deleted),
///    or the derived ID itself ("none of mine": a subject of its own, made when missing). When rule 2 finds the stored items on
///    another subject of the student: right after the student picked (`corrected`) they move there (`movesFrom`), so a second
///    phone then finds the chosen one too; otherwise the kept match gives way to rule 2, so two phones with different maps settle
///    on where the items are instead of moving them back and forth;
/// 2. the subject the stored items of that school subject are on (the derived item IDs find them on a second phone or after a
///    reinstall too, and keep the match when the user renames the subject or adds another of the same name);
/// 3. the subject the sync made for it earlier, while it is live (so a subject of the same name added later takes nothing over);
/// 4. the user's one live subject whose short name or name is the school's code ("Algebra (KX/ALG1)" too);
/// 5. the user's one live subject with the same name (case, accents, a trailing "(…)" and the short name ignored);
/// 6. else a subject of its own with the derived ID.
/// Two candidates in 4 or 5 are no match. Deterministic: every device with the same data comes to the same result.
struct SchoolSubjectMatch: Sendable {
    /// Every school subject named in `current` or `previous` → its subject.
    let targets: [String: Subject.ID]
    /// The derived IDs of those school subjects (the subjects the sync makes itself).
    let derived: Set<Subject.ID>
    /// A school subject whose items sit on another subject than the one the student chose: that subject (rule 2's winner).
    let movesFrom: [String: Subject.ID]
    /// A live item of this connection, or a live subject it made that this run would use, is in another live timetable (a
    /// deleted timetable takes nothing with it).
    let isElsewhere: Bool

    init(previous: SchoolSnapshot?, current: SchoolSnapshot, database: TabulaDatabase, timetableID: Timetable.ID,
         matches: [String: Subject.ID], corrected: Set<String> = []) {
        func id<E>(_ kind: String, _ external: String) -> EntityID<E> {
            SchoolSyncPlanner.id(kind, external, source: current.source, scope: current.scope)
        }
        let snapshots = [current] + (previous.map { [$0] } ?? [])
        var names: [String: SchoolSubject] = [:]
        for subject in snapshots.flatMap(\.subjects) where names[subject.externalID] == nil { names[subject.externalID] = subject }
        // Which stored item says which subject: grades, tasks, exams, tombstones too (they keep their subject).
        var votes: [String: [Subject.ID: Int]] = [:]
        func vote(_ external: String?, _ subject: Subject.ID?) {
            guard let external, let subject else { return }
            votes[external, default: [:]][subject, default: 0] += 1
        }
        let grades = Dictionary(database.grades.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let tasks = Dictionary(database.tasks.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let exams = Dictionary(database.exams.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var externals = Set(names.keys)
        var elsewhere = false
        let live = Set(database.timetables.filter { !$0.isDeleted }.map(\.id))
        func note(_ external: String?, _ subject: Subject.ID?, _ timetable: Timetable.ID?, _ isDeleted: Bool) {
            if timetable == timetableID { vote(external, subject) } else if !isDeleted, let timetable, live.contains(timetable) { elsewhere = true }
        }
        for snapshot in snapshots {
            for item in snapshot.grades?.items ?? [] {
                externals.insert(item.subjectID)
                if let stored = grades[id("grade", item.externalID)] { note(item.subjectID, stored.subjectID, stored.timetableID, stored.isDeleted) }
            }
            for item in snapshot.tasks?.items ?? [] {
                if let subject = item.subjectID { externals.insert(subject) }
                if let stored = tasks[id("task", item.externalID)] { note(item.subjectID, stored.subjectID, stored.timetableID, stored.isDeleted) }
            }
            for item in snapshot.exams?.items ?? [] {
                if let subject = item.subjectID { externals.insert(subject) }
                if let stored = exams[id("exam", item.externalID)] { note(item.subjectID, stored.subjectID, stored.timetableID, stored.isDeleted) }
            }
        }
        let derived = Set(externals.map { id("subject", $0) as Subject.ID })
        let own = database.subjects.filter { $0.timetableID == timetableID }
        let byID = Dictionary(own.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let users = own.filter { !$0.isDeleted && !derived.contains($0.id) }

        var targets: [String: Subject.ID] = [:], movesFrom: [String: Subject.ID] = [:]
        for external in externals.sorted() {
            let made: Subject.ID = id("subject", external)
            let winner = votes[external]?.filter({ byID[$0.key] != nil && !derived.contains($0.key) })
                .max(by: { ($0.value, $1.key) < ($1.value, $0.key) })?.key
            if let chosen = matches[external], chosen == made || byID[chosen] != nil,
               winner == nil || winner == chosen || corrected.contains(external) {
                targets[external] = chosen
                if let winner, winner != chosen { movesFrom[external] = winner }
            } else if let found = winner {
                targets[external] = found
            } else if byID[made].map({ !$0.isDeleted }) == true {
                targets[external] = made
            } else if let one = Self.only(users, Self.codeKeys(external)) ?? Self.only(users, Self.nameKeys(names[external])) {
                targets[external] = one
            } else {
                targets[external] = made
            }
        }
        self.targets = targets
        self.derived = derived
        self.movesFrom = movesFrom
        // A subject the sync made in another live timetable counts only when this run would use it; an unused one is deleted.
        let used = Set(targets.values)
        isElsewhere = elsewhere || database.subjects.contains { used.contains($0.id) && derived.contains($0.id) && !$0.isDeleted && $0.timetableID != timetableID && live.contains($0.timetableID) }
    }

    /// The one subject with a key in `keys`, `nil` for none or several.
    static func only(_ subjects: [Subject], _ keys: Set<String>) -> Subject.ID? {
        guard !keys.isEmpty else { return nil }
        let found = subjects.filter { !keys.isDisjoint(with: Self.keys($0)) }
        return found.count == 1 ? found[0].id : nil
    }

    /// A subject's folded name, the name without a trailing "(…)", its code in that bracket, its short name.
    static func keys(_ subject: Subject) -> Set<String> {
        var keys = [ImportText.fold(subject.name), stripped(subject.name)]
        if let code = bracket(subject.name) { keys.append(code) }
        if let short = subject.shortName { keys.append(ImportText.fold(short)) }
        return Set(keys.filter { !$0.isEmpty })
    }

    /// "code:KX/ALG1" → "kx/alg1".
    static func codeKeys(_ external: String) -> Set<String> {
        let code = external.hasPrefix("code:") ? ImportText.fold(String(external.dropFirst(5))) : ""
        return code.isEmpty ? [] : [code]
    }

    static func nameKeys(_ subject: SchoolSubject?) -> Set<String> {
        guard let subject else { return [] }
        return Set([ImportText.fold(subject.name), stripped(subject.name), ImportText.fold(subject.shortName ?? "")].filter { !$0.isEmpty })
    }

    /// "Algebra 1 (KX/ALG1)" → "algebra 1".
    static func stripped(_ name: String) -> String {
        let text = name.trimmingCharacters(in: .whitespaces)
        guard text.hasSuffix(")"), let open = text.lastIndex(of: "("), open > text.startIndex else { return ImportText.fold(text) }
        return ImportText.fold(String(text[..<open]))
    }

    /// "Algebra 1 (KX/ALG1)" → "kx/alg1".
    static func bracket(_ name: String) -> String? {
        let text = name.trimmingCharacters(in: .whitespaces)
        guard text.hasSuffix(")"), let open = text.lastIndex(of: "(") else { return nil }
        let inner = ImportText.fold(String(text[text.index(after: open)..<text.index(before: text.endIndex)]))
        return inner.isEmpty ? nil : inner
    }
}
