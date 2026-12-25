import Foundation

/// Timetables without period columns: a calendar week (days across, an hour scale down the side, coloured blocks) or an
/// agenda (a heading per day, then "08:30–09:20 Maths" entries). Every lesson carries its own clock times.
enum TimedLayout {
    private struct Block {
        private(set) var lines: [RecognizedLine]
        let cell: NormalizedRect?
        /// Around all lines, and the times they print; kept up to date because every new line asks for them.
        private(set) var box: NormalizedRect
        private(set) var times: [LocalTime]

        init(_ line: RecognizedLine, cell: NormalizedRect?) {
            (lines, self.cell, box, times) = ([line], cell, line.box, ImportBellInference.times(in: line.text))
        }

        mutating func add(_ line: RecognizedLine) {
            lines.append(line)
            box = box.union(line.box)
            times += ImportBellInference.times(in: line.text)
        }
    }

    private struct Entry {
        var day: Weekday
        var start: Int
        var end: Int
        /// Read from the hour scale, not printed.
        var inferred: Bool
        /// Only the start could be estimated; the user must check it.
        var guessed = false
        var block: Block
        var text: String
    }

    /// The candidate, or `nil` when the page is not laid out this way.
    static func parse(_ lines: [RecognizedLine], options: ImportParserOptions, languages: [String]) -> ImportCandidate? {
        let (labels, isWeek) = ImportVocabulary.dayLabels(lines)
        guard !labels.isEmpty else { return nil }
        let days = resolve(labels)
        guard days.count > 1 || !isWeek else { return nil }
        let entries = isWeek ? week(lines, days: days) : agenda(lines, days: days)
        guard let entries, !entries.isEmpty else { return nil }
        return candidate(entries, orientation: isWeek ? .daysAsColumns : .daysAsRows, days: days.map(\.day), options: options, languages: languages)
    }

    /// The labels' weekdays in week order, whichever day the week starts on.
    private static func resolve(_ labels: [RecognizedLine]) -> [(day: Weekday, box: NormalizedRect)] {
        func week(from first: Weekday) -> [(day: Weekday, box: NormalizedRect)] {
            var last = -1
            return labels.compactMap { label in
                let ranked = ImportVocabulary.days(in: label.text).map { (rank: ($0.rawValue - first.rawValue + 7) % 7, day: $0) }
                guard let next = ranked.filter({ $0.rank > last }).min(by: { $0.rank < $1.rank }) else { return nil }
                last = next.rank
                return (next.day, label.box)
            }
        }
        // "So" first is Saturday or Sunday: the reading that explains more labels wins.
        return ImportVocabulary.days(in: labels[0].text).sorted().map(week).reduce([]) { $1.count > $0.count ? $1 : $0 }
    }

    // MARK: Calendar week

    private static func week(_ lines: [RecognizedLine], days: [(day: Weekday, box: NormalizedRect)]) -> [Entry]? {
        let centres = days.map(\.box.midX)
        let spacing = (centres.last! - centres.first!) / Double(centres.count - 1)
        let top = days.map(\.box.maxY).max()!, left = centres[0] - spacing / 2
        let below = lines.filter { $0.box.midY > top && $0.box.midX < centres.last! + spacing / 2 }
        // The hour scale: single times left of the first day, on open paper. Times in cells are a table's periods.
        let scale = below.compactMap { line -> (y: Double, minute: Double)? in
            guard line.box.midX < left, line.cell == nil, ImportBellInference.isHeaderLike(line.text) else { return nil }
            let times = ImportBellInference.times(in: line.text)
            // "8", "9", "10": bare hours (period numbers start at 0 or 1).
            if times.isEmpty, let hour = Int(line.text), (6...23).contains(hour) { return (line.box.midY, Double(hour * 60)) }
            return times.count == 1 ? (line.box.midY, Double(times[0].minuteOfDay)) : nil
        }
        let minute = fit(scale)
        let blocks = blocks(of: below.filter { $0.box.midX >= left }, maxWidth: 1.2 * spacing)
            .filter { block in !block.lines.allSatisfy { ImportBellInference.isHeaderLike($0.text) } } // dates under the days
        guard !blocks.isEmpty else { return nil }
        var entries: [Entry] = []
        var timed = 0
        for block in blocks {
            let x = (block.cell ?? block.box).midX
            let day = days.min { abs($0.box.midX - x) < abs($1.box.midX - x) }!.day
            let (range, text) = printedTimes(block.lines)
            if let range {
                timed += 1
                entries.append(Entry(day: day, start: range.0, end: range.1, inferred: false, block: block, text: text))
            } else if let minute {
                // Blocks are drawn a hair smaller than their time, hence the minute of slack.
                func snap(_ y: Double, to step: Double, _ slack: Double = 0) -> Int { Int(min(max(((minute(y) + slack) / step).rounded() * step, 0), 1439)) }
                if let cell = block.cell, cell.width > 0.4 * spacing {
                    timed += 1
                    entries.append(Entry(day: day, start: snap(cell.minY, to: 5, -1), end: snap(cell.maxY, to: 5, 1), inferred: true, block: block, text: text))
                } else {
                    let start = snap(block.box.minY, to: 30)
                    entries.append(Entry(day: day, start: start, end: min(start + 60, 1439), inferred: true, guessed: true, block: block, text: text))
                }
            }
        }
        // In a table the times stand in the margin, not in the cells: leave it to the grid parser.
        return timed * 5 >= blocks.count * 3 ? entries : nil
    }

    /// Minutes as a straight line through the hour labels (least squares); `nil` without three rising labels.
    private static func fit(_ scale: [(y: Double, minute: Double)]) -> ((Double) -> Double)? {
        guard scale.count >= 3 else { return nil }
        let n = Double(scale.count), y = scale.map(\.y).reduce(0, +) / n, m = scale.map(\.minute).reduce(0, +) / n
        let spread = scale.map { ($0.y - y) * ($0.y - y) }.reduce(0, +)
        guard spread > 0 else { return nil }
        let slope = scale.map { ($0.y - y) * ($0.minute - m) }.reduce(0, +) / spread
        guard slope > 0, scale.allSatisfy({ abs(m + slope * ($0.y - y) - $0.minute) < 15 }) else { return nil }
        return { m + slope * ($0 - y) }
    }

    /// Lines in one cell are one block; loose lines join the block right above them.
    private static func blocks(of lines: [RecognizedLine], maxWidth: Double) -> [Block] {
        var result: [Block] = []
        for line in lines.sorted(by: { ($0.box.minY, $0.box.minX) < ($1.box.minY, $1.box.minX) }) {
            let cell = line.cell.flatMap { $0.width <= maxWidth ? $0 : nil }
            if let index = result.lastIndex(where: { block in
                if cell != nil || block.cell != nil { return block.cell == cell }
                let box = block.box
                return line.box.minY - box.maxY < line.box.height && min(box.maxX, line.box.maxX) > max(box.minX, line.box.minX)
            }) {
                result[index].add(line)
            } else {
                result.append(Block(line, cell: cell))
            }
        }
        return result
    }

    // MARK: Agenda

    private static func agenda(_ lines: [RecognizedLine], days: [(day: Weekday, box: NormalizedRect)]) -> [Entry]? {
        // A day label with text beside it starts a table row, it is not a heading.
        let beside = days.filter { day in
            lines.contains { $0.box.midX > day.box.maxX && $0.box.minY < day.box.midY && day.box.midY < $0.box.maxY }
        }
        guard beside.count * 2 < days.count else { return nil }
        let headings = Set(days.map(\.box))
        let body = lines.filter { $0.box.midY > days[0].box.maxY && !headings.contains($0.box) }
        var blocks: [Block] = []
        for line in body.sorted(by: { ($0.box.midY, $0.box.minX) < ($1.box.midY, $1.box.minX) }) {
            if let cell = line.cell, let index = blocks.lastIndex(where: { $0.cell == cell }) {
                blocks[index].add(line)
                continue
            }
            // Without borders a new entry starts at the next start time.
            let times = ImportBellInference.times(in: line.text)
            if line.cell == nil, let known = blocks.last?.times, let above = blocks.last?.box, blocks.last?.cell == nil {
                if times.isEmpty || known.isEmpty || (known.count == 1 && times.count == 1 && known[0] < times[0]
                                                      && line.box.minY - above.maxY < line.box.height) {
                    blocks[blocks.count - 1].add(line)
                    continue
                }
            }
            blocks.append(Block(line, cell: line.cell))
        }
        var entries: [Entry] = []
        for block in blocks {
            guard let day = days.last(where: { $0.box.midY < block.box.midY })?.day else { continue }
            let (range, text) = printedTimes(block.lines)
            if let range { entries.append(Entry(day: day, start: range.0, end: range.1, inferred: false, block: block, text: text)) }
        }
        return entries.count * 5 >= blocks.count * 3 ? entries : nil
    }

    // MARK: Shared

    /// The block's printed start and end (minutes), and its text without them.
    private static func printedTimes(_ lines: [RecognizedLine]) -> ((Int, Int)?, String) {
        let ordered = CellGrid.reading(lines)
        let header = ImportBellInference.header(lines.sorted { ($0.box.midY, $0.box.minX) < ($1.box.midY, $1.box.minX) }
            .filter { !ImportBellInference.times(in: $0.text).isEmpty }.map(\.text).joined(separator: "\n"))
        guard let start = header.start, let end = header.end else { return (nil, ordered.map(\.text).joined(separator: "\n")) }
        let text = ordered.compactMap { line -> String? in
            guard !ImportBellInference.times(in: line.text).isEmpty else { return line.text }
            let rest = ImportBellInference.withoutTimes(line.text).trimmingCharacters(in: CharacterSet(charactersIn: " -–—•·|,"))
            return rest.isEmpty ? nil : rest
        }
        return ((start.minuteOfDay, end.minuteOfDay), text.joined(separator: "\n"))
    }

    private static func candidate(_ entries: [Entry], orientation: ImportOrientation, days: [Weekday], options: ImportParserOptions,
                                  languages: [String]) -> ImportCandidate? {
        var lessons: [ImportLesson] = []
        for entry in entries.sorted(by: { ($0.day.rawValue, $0.start, $0.end) < ($1.day.rawValue, $1.start, $1.end) }) {
            guard entry.start < entry.end, let start = LocalTime(minuteOfDay: entry.start), let end = LocalTime(minuteOfDay: entry.end) else { continue }
            for part in ImportCellSplitter.split(String(entry.text.prefix(RecognizedTable.Bounds.maxText)), options: options, languages: languages) {
                var reasons = part.reasons
                let confidence = entry.block.lines.map(\.confidence).min() ?? 1
                if confidence < ImportScoring.lowOCR { reasons.insert(.ocrLow) }
                if entry.inferred { reasons.insert(.timeInferred) }
                if entry.guessed { reasons.insert(.timeConflict) }
                lessons.append(ImportLesson(
                    id: lessons.count, day: entry.day, period: 1, times: ImportTimes(start: start, end: end), cycleWeeks: part.weeks,
                    subject: part.subject, room: part.room, teacher: part.teacher, lessonType: part.lessonType,
                    notes: part.notes.isEmpty ? nil : part.notes.joined(separator: "\n"), sourceText: entry.text, box: entry.block.box,
                    ocrConfidence: confidence, confidence: ImportScoring.confidence(ocr: confidence, reasons: reasons),
                    reasons: reasons, alternatives: part.alternatives))
            }
        }
        guard !lessons.isEmpty else { return nil }
        var candidate = ImportCandidate(orientation: orientation, days: days, lessons: lessons,
                                        weekCycleLength: lessons.contains { $0.cycleWeeks != nil } ? 2 : nil, languages: languages)
        candidate.isTimed = true
        candidate.orderByTimes()
        // The same times on every day, without overlaps, are a bell schedule.
        let ranges = Set(lessons.map { [$0.times!.start, $0.times!.end] }).sorted { $0[0] < $1[0] }
        if zip(ranges, ranges.dropFirst()).allSatisfy({ $0[1] <= $1[0] }), ranges.count <= ShareLimits.maxPeriodsPerSchedule {
            for index in candidate.lessons.indices { candidate.lessons[index].times = nil }
            candidate.isTimed = false
        }
        return candidate
    }
}

extension ImportCandidate {
    /// Rebuilds `periods` (one per distinct start) and each lesson's position from the lessons' own times.
    public mutating func orderByTimes() {
        let times = lessons.compactMap(\.times)
        guard times.count == lessons.count else { return }
        let starts = Array(Set(times.map(\.start))).sorted()
        periods = starts.enumerated().map { index, start in
            let end = times.filter { $0.start == start }.map(\.end).min()!
            return ImportPeriod(number: index + 1, start: start, end: index + 1 < starts.count ? min(end, starts[index + 1]) : end, timeSource: .printed)
        }
        for index in lessons.indices {
            let own = lessons[index].times!
            lessons[index].period = starts.firstIndex(of: own.start)! + 1
            lessons[index].span = starts.count { own.start <= $0 && $0 < own.end }
        }
    }
}
