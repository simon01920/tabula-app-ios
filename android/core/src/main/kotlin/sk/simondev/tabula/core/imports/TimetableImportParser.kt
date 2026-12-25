package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.WeekCycle
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.trimBlank

object TimetableImportParser {
    fun parse(input: RecognizedTable, options: ImportParserOptions = ImportParserOptions()): ImportCandidate {
        val language = options.language
        val table = if (language == null) input else input.copy(languages = listOf(language) + input.languages.filter { it != language })
        if (table.cells.isEmpty()) {
            TimedLayout.parse(RecognizedTable.Bounds.lines(table.lines), options, table.languages)?.let { return it }
        }
        val cells = table.gridCells.filter { it.text.trimBlank().isNotEmpty() }
        if (cells.isEmpty()) return ImportCandidate(notices = listOf(ImportNotice.emptyInput), languages = table.languages)
        // Day labels lead their row (days as rows) or column (days as columns): only the first non-header cell of
        // each row or column counts, so one-letter lessons ("K", "P") never outvote the label column.
        val (column, columnHits) = bestAxis(cells, RecognizedCell::row, RecognizedCell::column)
        val (row, rowHits) = bestAxis(cells, RecognizedCell::column, RecognizedCell::row)
        if (maxOf(columnHits, rowHits) == 0) return ImportCandidate(notices = listOf(ImportNotice.noDaysFound), languages = table.languages)
        return if (columnHits >= rowHits) {
            parseDaysAsRows(cells, column, options, table.languages)
        } else {
            parseDaysAsRows(cells.map(::transposed), row, options, table.languages).copy(orientation = ImportOrientation.daysAsColumns)
        }
    }

    /** The index holding the most day labels among the leading cells of each [line], and how many. */
    private fun bestAxis(cells: List<RecognizedCell>, line: (RecognizedCell) -> Int, at: (RecognizedCell) -> Int): Pair<Int, Int> {
        val first = HashMap<Int, RecognizedCell>()
        for (cell in cells) {
            if (ImportBellInference.isHeaderLike(cell.text)) continue
            val current = first[line(cell)]
            if (current == null || at(current) > at(cell)) first[line(cell)] = cell
        }
        return first.values.filter { ImportVocabulary.days(it.text).isNotEmpty() }.groupingBy(at).eachCount()
            .maxWithOrNull(compareBy({ it.value }, { -it.key }))?.toPair() ?: (0 to 0)
    }

    private fun transposed(cell: RecognizedCell) =
        cell.copy(row = cell.column, column = cell.row, rowSpan = cell.columnSpan, columnSpan = cell.rowSpan)

    private class DayGroup(val rows: MutableSet<Int>, val day: Weekday, val block: Int, val unknown: Boolean)

    private fun parseDaysAsRows(
        cells: List<RecognizedCell>, dayColumn: Int, options: ImportParserOptions, languages: List<String>,
    ): ImportCandidate {
        val labels = cells.filter { it.column == dayColumn }.distinctBy { it.row }.associateBy { it.row }
        val dayRows = labels.values.filter { ImportVocabulary.days(it.text).isNotEmpty() }.map { it.row }
        val firstDayRow = dayRows.min()
        val rowCount = cells.maxOf { it.row + maxOf(1, it.rowSpan) }
        // A text across three or more days ("Pause", "Lunch") is a break, not a lesson.
        val content = cells.filter { cell ->
            cell.column > dayColumn && cell.row >= firstDayRow && dayRows.count { it in cell.row until cell.row + cell.rowSpan } < 3
        }
        val contentByRow = content.groupBy { it.row }

        // Day groups, resolved in order.
        val groups = ArrayList<DayGroup>()
        var previous = 0
        var block = 0
        var covered = -1
        for (row in firstDayRow until rowCount) {
            val hasLessons = contentByRow[row].orEmpty().any { !ImportBellInference.isHeaderLike(it.text) }
            val label = labels[row]
            val days = label?.let { ImportVocabulary.days(it.text) }.orEmpty()
            if (label != null && days.isNotEmpty()) {
                val day = days.filter { it.rawValue > previous }.minOrNull() ?: run {
                    if (!(groups.size == 1 && previous == 7)) block += 1 // a week may start on Sunday
                    days.min()
                }
                previous = day.rawValue
                covered = row + maxOf(1, label.rowSpan) - 1
                groups += DayGroup((row..covered).toMutableSet(), day, block, unknown = false)
            } else if (row <= covered || !hasLessons) {
                continue
            } else if (label == null && groups.isNotEmpty()) {
                groups.last().rows += row // second row of the day above
            } else {
                if (previous >= 7) continue
                previous += 1
                groups += DayGroup(mutableSetOf(row), Weekday.of(previous)!!, block, unknown = true)
            }
        }

        // Period columns: every grid column right of the labels up to the last one with a header or content
        // (empty columns in between are periods nobody has, e.g. period 5 when the header row is missing).
        val headerCells = cells.filter { it.row < firstDayRow && it.column > dayColumn && ImportBellInference.isHeaderLike(it.text) }
        val lastColumn = (headerCells + content).maxOfOrNull { it.column + maxOf(1, it.columnSpan) - 1 } ?: dayColumn
        // At most the share format's periods per schedule; cells further right are not imported.
        val allColumns = (dayColumn + 1..lastColumn).take(ShareLimits.maxPeriodsPerSchedule)
        val headerOf = allColumns.associateWith { column ->
            ImportBellInference.header(
                headerCells.filter { column in it.column until it.column + maxOf(1, it.columnSpan) }
                    .sortedBy { it.row }.joinToString("\n") { it.text },
            )
        }
        // Most columns have a header: one without header and without a lesson of its own is a break between periods.
        val own = content.filter { it.columnSpan <= 1 }.map { it.column }.toSet()
        val headed = allColumns.filter { headerOf[it] != ImportBellInference.Header() }.toSet()
        val periodColumns = if (headed.size * 2 > allColumns.size) allColumns.filter { it in headed || it in own } else allColumns
        val headers = periodColumns.map(headerOf::getValue)
        // Numbers: printed when ascending, else the next number.
        val numbers = ArrayList<Int>()
        val unnumbered = HashSet<Int>()
        for ((index, header) in headers.withIndex()) {
            val last = numbers.lastOrNull() ?: header.number?.let { it - 1 } ?: 0
            if (header.number != null && (header.number > last || numbers.isEmpty())) {
                numbers += header.number
            } else {
                numbers += last + 1
                unnumbered += periodColumns[index]
            }
        }
        val (periods, notices) = ImportBellInference.periods(numbers, headers)
        val numberOfColumn = periodColumns.zip(numbers).toMap()
        val assumed = periods.filter { it.timeSource == ImportTimeSource.assumed }.map { it.number }.toSet()

        // Lessons.
        val lessons = ArrayList<ImportLesson>()
        val blocks = (groups.maxOfOrNull { it.block } ?: 0) + 1
        val groupOfRow = HashMap<Int, DayGroup>()
        for (group in groups) for (row in group.rows) groupOfRow[row] = group
        for (cell in content.sortedWith(compareBy(RecognizedCell::row, RecognizedCell::column))) {
            val group = groupOfRow[cell.row] ?: continue
            if (ImportBellInference.isHeaderLike(cell.text)) continue
            val columns = periodColumns.filter { it in cell.column until cell.column + maxOf(1, cell.columnSpan) }
            val number = numberOfColumn[columns.firstOrNull() ?: continue] ?: continue
            for (part in ImportCellSplitter.split(cell.text, options, languages)) {
                lessons += ImportLesson(
                    lessons.size, group.day, number, span = columns.size,
                    cycleWeeks = part.weeks ?: if (blocks > 1) setOf(group.block + 1) else null, subject = part.subject, room = part.room,
                    teacher = part.teacher, lessonType = part.lessonType, notes = part.notes.joinToString("\n").ifEmpty { null },
                    sourceText = cell.text, box = cell.box, ocrConfidence = cell.confidence,
                    reasons = part.reasons + listOfNotNull(
                        ImportConfidenceReason.ocrLow.takeIf { cell.confidence < ImportScoring.lowOCR },
                        ImportConfidenceReason.unknownDay.takeIf { group.unknown },
                        ImportConfidenceReason.unknownPeriod.takeIf { columns.any(unnumbered::contains) },
                        ImportConfidenceReason.timeInferred.takeIf { columns.any { numberOfColumn[it] in assumed } },
                    ),
                    alternatives = part.alternatives,
                )
            }
        }
        val conflicts = conflicts(lessons)
        var cycle = lessons.mapNotNull { it.cycleWeeks }.flatten().maxOrNull()?.let { maxOf(2, it) }
        val keepsWeeks = cycle == null || cycle in WeekCycle.validLengths
        if (!keepsWeeks) cycle = null
        val scored = lessons.mapIndexed { index, lesson ->
            val reasons = if (index in conflicts) lesson.reasons + ImportConfidenceReason.timeConflict else lesson.reasons
            lesson.copy(
                reasons = reasons, confidence = ImportScoring.confidence(lesson.ocrConfidence, reasons),
                cycleWeeks = lesson.cycleWeeks.takeIf { keepsWeeks },
            )
        }
        return ImportCandidate(
            days = groups.map { it.day }.distinct(), periods = periods, lessons = scored, weekCycleLength = cycle,
            notices = if (blocks > 1 && cycle != null) notices + ImportNotice.weekRotationDetected else notices, languages = languages,
        )
    }

    /** Indices of lessons that overlap another one of the same day and week. */
    private fun conflicts(lessons: List<ImportLesson>): Set<Int> {
        val result = HashSet<Int>()
        val order = lessons.indices.sortedWith(compareBy({ lessons[it].day }, { lessons[it].period }, { it }))
        for ((position, a) in order.withIndex()) {
            val x = lessons[a]
            for (next in position + 1 until order.size) {
                val b = order[next]
                val y = lessons[b]
                if (y.day != x.day || y.period >= x.period + x.span) break
                if (x.cycleWeeks == null || y.cycleWeeks == null || x.cycleWeeks.any { it in y.cycleWeeks }) {
                    result += a
                    result += b
                }
            }
        }
        return result
    }
}
