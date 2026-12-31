import Foundation

// A MAIS "Export do iCal" file → `SchoolSnapshot`, on the general calendar part (`ICSSchoolCalendar`). Shapes seen in public
// exports (2026-12-31): SUMMARY "Name (code) - Type" (TUKE, UNIPO, SZU, APZ), "Name (code), Name (code) - Type" for a joint
// lecture, AOS "Name, topic group, group - C"; LOCATION "Street 1, name (room)"; DESCRIPTION "2. skupina" (UNIPO) or a teacher.
// Times are floating, Europe/Bratislava.

public enum MAISCalendar {
    /// The zone of MAIS's floating times.
    public static let timeZone = TimeZone(identifier: "Europe/Bratislava")!

    /// Reads an export. A file without events (BISLA today) is `emptyTimetable`.
    public static func read(_ data: Data) throws(MAISError) -> ICSSchoolCalendar {
        guard isCalendar(data) else { throw data.isEmpty ? .emptyAnswer : .notACalendar }
        let calendar: ICSSchoolCalendar
        do {
            calendar = try ICSSchoolCalendar.read(data, describe: describe)
        } catch {
            throw map(error)
        }
        guard calendar.eventCount > 0 else { throw .emptyTimetable }
        return calendar
    }

    /// The snapshot of the chosen `group` of the file (`nil` = every event).
    /// `connection`: the app's stable key of the connection (`MAISChoice.scope`).
    public static func snapshot(_ calendar: ICSSchoolCalendar, university: MAISUniversity, choice: MAISChoice, connection: String,
                                name: String, group: String?, today: LocalDate) throws(MAISError) -> ICSSchoolCalendarResult {
        let result: ICSSchoolCalendarResult
        do {
            result = try calendar.snapshot(source: "mais", scope: choice.scope(university: university, connection: connection), name: name, group: group,
                                           timeZone: timeZone, today: today)
        } catch {
            throw map(error)
        }
        guard !result.isEmpty else { throw .emptyTimetable }
        return result
    }

    private static func map(_ error: ICSImportError) -> MAISError {
        switch error {
        case .tooLarge: .tooLarge
        case .notACalendar: .notACalendar
        case .damaged: .damaged
        case .noLessons: .emptyTimetable
        }
    }

    /// The file starts with "BEGIN:VCALENDAR" (after a byte-order mark and white space); MAIS sends it as `application/plain`.
    static func isCalendar(_ data: Data) -> Bool {
        var bytes = data.prefix(64)[...]
        if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { bytes = bytes.dropFirst(3) }
        let text = String(decoding: bytes.drop { [9, 10, 13, 32].contains($0) }, as: UTF8.self)
        return text.uppercased().hasPrefix("BEGIN:VCALENDAR")
    }

    // MARK: Event text

    static func describe(_ text: ICSEventText) -> ICSEventInfo? {
        let summary = ICSExpansion.clean(text.summary)
        guard !summary.isEmpty else { return nil }
        var head = summary, typeText = ""
        var type: LessonType?
        if let dash = summary.range(of: " - ", options: .backwards) {
            let tail = String(summary[dash.upperBound...])
            // AOS also has codes Tabula has no type for ("PZ", "V", "Proj"): they go, the type stays empty.
            let isCode = tail.count <= 4 && (tail == tail.uppercased() || ImportText.fold(tail) == "proj") && tail.allSatisfy(\.isLetter)
            let known = lessonType(tail)
            if known != nil || isCode {
                type = known
                typeText = tail
                head = String(summary[..<dash.lowerBound])
            }
        }
        // A joint lecture names its subjects one after another: the first one names it.
        if let joint = head.range(of: "), ") { head = String(head[..<joint.lowerBound]) + ")" }
        var name = head, code: String?, topic: String?, groups: [String] = []
        if head.hasSuffix(")"), let open = head.lastIndex(of: "("), open > head.startIndex {
            let inner = head[head.index(after: open)..<head.index(before: head.endIndex)].trimmingCharacters(in: .whitespaces)
            if !inner.isEmpty {
                code = inner
                name = head[..<open].trimmingCharacters(in: .whitespaces)
            }
        } else {
            // AOS: "Name[, topic] G1, G2, …" — the groups are codes with a digit ("B11aBOŠ"), the first one after a space.
            var parts = head.components(separatedBy: ", ")
            while parts.count > 1, let last = parts.last, isGroupCode(last) { groups.insert(parts.removeLast(), at: 0) }
            var words = parts[parts.count - 1].split(separator: " ").map(String.init)
            if words.count > 1, isGroupCode(words[words.count - 1]) {
                groups.insert(words.removeLast(), at: 0)
                parts[parts.count - 1] = words.joined(separator: " ")
            }
            name = parts[0]
            topic = parts.count > 1 ? parts.dropFirst().joined(separator: ", ") : nil
        }
        guard !name.isEmpty else { return nil }
        groups += ICSSchoolText.group(text.description).map { [$0] } ?? []
        let exam = ICSSchoolText.examKind(topic ?? "") ?? ICSSchoolText.examKind(typeText)
        let place = place(text.location)
        return ICSEventInfo(subject: name, code: code, lessonType: type, groups: groups, teacher: ICSSchoolText.teacher(text.description),
                            room: place.room, building: place.building, exam: exam, examTitle: exam == nil ? nil : topic ?? typeText)
    }

    /// "Prednáška", "Cvičenie laboratórne" (lab), "Seminár", AOS's letters "P", "C".
    static func lessonType(_ text: String) -> LessonType? {
        let words = text.split(separator: " ").map(String.init)
        guard (1...3).contains(words.count) else { return nil }
        if words.dropFirst().contains(where: { ImportVocabulary.lessonType($0, bracketed: false, languages: ["sk"]) == .lab }) { return .lab }
        return ImportVocabulary.lessonType(words[0], bracketed: true, languages: ["sk"])
    }

    static func isGroupCode(_ word: String) -> Bool {
        (3...20).contains(word.count) && !word.contains(" ") && word.contains(where: \.isNumber) && word.contains(where: \.isLetter)
            && !word.contains("/")
    }

    /// "Street 1, name (room)" → room and building; "4109" → room; "Neuvedená 0, …" is "not given".
    static func place(_ location: String) -> (room: String?, building: String?) {
        let text = ICSExpansion.clean(location)
        guard !text.isEmpty else { return (nil, nil) }
        guard text.hasSuffix(")"), let open = text.lastIndex(of: "(") else { return (text, nil) }
        let room = text[text.index(after: open)..<text.index(before: text.endIndex)].trimmingCharacters(in: .whitespaces)
        guard !room.isEmpty else { return (text, nil) }
        let before = text[..<open]
        let building = before.range(of: ", ").map { before[..<$0.lowerBound].trimmingCharacters(in: .whitespaces) }
        return (room, building.flatMap { $0.isEmpty || ImportText.fold($0).hasPrefix("neuveden") ? nil : $0 })
    }
}
