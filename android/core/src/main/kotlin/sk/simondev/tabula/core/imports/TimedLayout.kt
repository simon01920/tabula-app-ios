package sk.simondev.tabula.core.imports

import kotlin.math.abs
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.support.asciiInt
import sk.simondev.tabula.core.support.prefixCharacters

object TimedLayout {
    private class Block(line: RecognizedLine, val cell: NormalizedRect?) {
        val lines = arrayListOf(line)
        var box = line.box
            private set
        val times = ImportBellInference.times(line.text).toMutableList()

        fun add(line: RecognizedLine) {
            lines += line
            box = box.union(line.box)
            times += ImportBellInference.times(line.text)
        }
    }

    private class Entry(
        val day: Weekday, val start: Int, val end: Int, val inferred: Boolean, val block: Block, val text: String,
        val guessed: Boolean = false,
    )

    private class DayLabel(val day: Weekday, val box: NormalizedRect)

    fun parse(lines: List<RecognizedLine>, options: ImportParserOptions, languages: List<String>): ImportCandidate? {
        val (labels, isWeek) = ImportVocabulary.dayLabels(lines)
        if (labels.isEmpty()) return null
        val days = resolve(labels)
        if (days.size <= 1 && isWeek) return null
        val entries = if (isWeek) week(lines, days) else agenda(lines, days)
        if (entries.isNullOrEmpty()) return null
        val orientation = if (isWeek) ImportOrientation.daysAsColumns else ImportOrientation.daysAsRows
        return candidate(entries, orientation, days.map { it.day }, options, languages)
    }

    private fun resolve(labels: List<RecognizedLine>): List<DayLabel> {
        fun week(first: Weekday): List<DayLabel> {
            var last = -1
            return labels.mapNotNull { label ->
                val rank = ImportVocabulary.days(label.text).map { (it.rawValue - first.rawValue + 7) % 7 }.filter { it > last }.minOrNull()
                    ?: return@mapNotNull null
                last = rank
                DayLabel(first.adding(rank), label.box)
            }
        }
        // "So" first is Saturday or Sunday: the reading that explains more labels wins.
        return ImportVocabulary.days(labels[0].text).sorted().map(::week).maxByOrNull { it.size }.orEmpty()
    }

    // Calendar week

    private fun week(lines: List<RecognizedLine>, days: List<DayLabel>): List<Entry>? {
        val centres = days.map { it.box.midX }
        val spacing = (centres.last() - centres.first()) / (centres.size - 1)
        val top = days.maxOf { it.box.maxY }
        val left = centres[0] - spacing / 2
        val below = lines.filter { it.box.midY > top && it.box.midX < centres.last() + spacing / 2 }
        // The hour scale: single times left of the first day, on open paper. Times in cells are a table's periods.
        val scale = below.mapNotNull { line ->
            if (line.box.midX >= left || line.cell != null || !ImportBellInference.isHeaderLike(line.text)) return@mapNotNull null
            val times = ImportBellInference.times(line.text)
            // "8", "9", "10": bare hours (period numbers start at 0 or 1).
            val hour = line.text.asciiInt()
            when {
                times.isEmpty() && hour != null && hour in 6..23 -> line.box.midY to hour * 60.0
                times.size == 1 -> line.box.midY to times[0].minuteOfDay.toDouble()
                else -> null
            }
        }
        val minute = fit(scale)

        val blocks = blocks(below.filter { it.box.midX >= left }, maxWidth = 1.2 * spacing)
            .filter { block -> !block.lines.all { ImportBellInference.isHeaderLike(it.text) } } // dates under the days
        if (blocks.isEmpty()) return null
        val entries = ArrayList<Entry>()
        var timed = 0
        for (block in blocks) {
            val x = (block.cell ?: block.box).midX
            val day = days.minBy { abs(it.box.midX - x) }.day
            val (range, text) = printedTimes(block.lines)
            if (range != null) {
                timed += 1
                entries += Entry(day, range.first, range.second, inferred = false, block, text)
            } else if (minute != null) {
                // Blocks are drawn a hair smaller than their time, hence the minute of slack.
                fun snap(y: Double, step: Double, slack: Double = 0.0): Int =
                    (Math.round((minute(y) + slack) / step) * step).coerceIn(0.0, 1439.0).toInt()
                val cell = block.cell
                if (cell != null && cell.width > 0.4 * spacing) {
                    timed += 1
                    entries += Entry(day, snap(cell.minY, 5.0, -1.0), snap(cell.maxY, 5.0, 1.0), inferred = true, block, text)
                } else {
                    val start = snap(block.box.minY, 30.0)
                    entries += Entry(day, start, minOf(start + 60, 1439), inferred = true, block, text, guessed = true)
                }
            }
        }
        // In a table the times stand in the margin, not in the cells: leave it to the grid parser.
        return if (timed * 5 >= blocks.size * 3) entries else null
    }

    /** The line through (y, minute) points, or null when they do not lie on one. */
    private fun fit(scale: List<Pair<Double, Double>>): ((Double) -> Double)? {
        if (scale.size < 3) return null
        val y = scale.sumOf { it.first } / scale.size
        val m = scale.sumOf { it.second } / scale.size
        val spread = scale.sumOf { (it.first - y) * (it.first - y) }
        if (!(spread > 0)) return null
        val slope = scale.sumOf { (it.first - y) * (it.second - m) } / spread
        if (!(slope > 0) || !scale.all { abs(m + slope * (it.first - y) - it.second) < 15 }) return null
        return { m + slope * (it - y) }
    }

    private fun blocks(lines: List<RecognizedLine>, maxWidth: Double): List<Block> {
        val result = ArrayList<Block>()
        for (line in lines.sortedWith(compareBy({ it.box.minY }, { it.box.minX }))) {
            val cell = line.cell?.takeIf { it.width <= maxWidth }
            val block = result.lastOrNull { block ->
                if (cell != null || block.cell != null) return@lastOrNull block.cell == cell
                val box = block.box
                line.box.minY - box.maxY < line.box.height && minOf(box.maxX, line.box.maxX) > maxOf(box.minX, line.box.minX)
            }
            if (block != null) block.add(line) else result += Block(line, cell)
        }
        return result
    }

    // Agenda

    private fun agenda(lines: List<RecognizedLine>, days: List<DayLabel>): List<Entry>? {
        // A day label with text beside it starts a table row, it is not a heading.
        val beside = days.count { day ->
            lines.any { it.box.midX > day.box.maxX && it.box.minY < day.box.midY && day.box.midY < it.box.maxY }
        }
        if (beside * 2 >= days.size) return null
        val headings = days.map { it.box }.toSet()
        val body = lines.filter { it.box.midY > days[0].box.maxY && it.box !in headings }
        val blocks = ArrayList<Block>()
        for (line in body.sortedWith(compareBy({ it.box.midY }, { it.box.minX }))) {
            val same = line.cell?.let { cell -> blocks.lastOrNull { it.cell == cell } }
            if (same != null) {
                same.add(line)
                continue
            }
            // Without borders a new entry starts at the next start time.
            val last = blocks.lastOrNull()
            if (line.cell == null && last != null && last.cell == null) {
                val times = ImportBellInference.times(line.text)
                val isEnd = last.times.size == 1 && times.size == 1 && last.times[0] < times[0] &&
                    line.box.minY - last.box.maxY < line.box.height
                if (times.isEmpty() || last.times.isEmpty() || isEnd) {
                    last.add(line)
                    continue
                }
            }
            blocks += Block(line, line.cell)
        }
        val entries = ArrayList<Entry>()
        for (block in blocks) {
            val day = days.lastOrNull { it.box.midY < block.box.midY }?.day ?: continue
            val (range, text) = printedTimes(block.lines)
            if (range != null) entries += Entry(day, range.first, range.second, inferred = false, block, text)
        }
        return if (entries.size * 5 >= blocks.size * 3) entries else null
    }

    // Shared

    /** Start and end minute printed in the block, if any, and the block's text without them. */
    private fun printedTimes(lines: List<RecognizedLine>): Pair<Pair<Int, Int>?, String> {
        val ordered = CellGrid.reading(lines)
        val header = ImportBellInference.header(
            lines.sortedWith(compareBy({ it.box.midY }, { it.box.minX }))
                .filter { ImportBellInference.times(it.text).isNotEmpty() }.joinToString("\n") { it.text },
        )
        if (header.start == null || header.end == null) return null to ordered.joinToString("\n") { it.text }
        val text = ordered.mapNotNull { line ->
            if (ImportBellInference.times(line.text).isEmpty()) line.text
            else ImportBellInference.withoutTimes(line.text).trim { it in " -–—•·|," }.ifEmpty { null }
        }
        return (header.start.minuteOfDay to header.end.minuteOfDay) to text.joinToString("\n")
    }

    private fun candidate(
        entries: List<Entry>, orientation: ImportOrientation, days: List<Weekday>, options: ImportParserOptions, languages: List<String>,
    ): ImportCandidate? {
        val lessons = ArrayList<ImportLesson>()
        for (entry in entries.sortedWith(compareBy({ it.day }, { it.start }, { it.end }))) {
            if (entry.start >= entry.end) continue
            val times = ImportTimes(LocalTime.of(entry.start) ?: continue, LocalTime.of(entry.end) ?: continue)
            for (part in ImportCellSplitter.split(entry.text.prefixCharacters(RecognizedTable.Bounds.maxText), options, languages)) {
                val confidence = entry.block.lines.minOf { it.confidence }
                val reasons = part.reasons + listOfNotNull(
                    ImportConfidenceReason.ocrLow.takeIf { confidence < ImportScoring.lowOCR },
                    ImportConfidenceReason.timeInferred.takeIf { entry.inferred },
                    ImportConfidenceReason.timeConflict.takeIf { entry.guessed },
                )
                lessons += ImportLesson(
                    lessons.size, entry.day, period = 1, times = times, cycleWeeks = part.weeks, subject = part.subject, room = part.room,
                    teacher = part.teacher, lessonType = part.lessonType, notes = part.notes.joinToString("\n").ifEmpty { null },
                    sourceText = entry.text, box = entry.block.box, ocrConfidence = confidence,
                    confidence = ImportScoring.confidence(confidence, reasons), reasons = reasons, alternatives = part.alternatives,
                )
            }
        }
        if (lessons.isEmpty()) return null
        val candidate = ImportCandidate(
            orientation, days, lessons = lessons, weekCycleLength = if (lessons.any { it.cycleWeeks != null }) 2 else null,
            languages = languages, isTimed = true,
        ).orderedByTimes()
        // The same times on every day, without overlaps, are a bell schedule.
        val ranges = lessons.mapNotNull { it.times }.distinct().sortedBy { it.start }
        if (ranges.size > ShareLimits.maxPeriodsPerSchedule || ranges.zipWithNext().any { (a, b) -> a.end > b.start }) return candidate
        return candidate.copy(lessons = candidate.lessons.map { it.copy(times = null) }, isTimed = false)
    }
}

/** Periods and period numbers made from the lessons' own times (Swift `orderByTimes`); unchanged when a lesson has none. */
fun ImportCandidate.orderedByTimes(): ImportCandidate {
    val times = lessons.mapNotNull { it.times }
    if (times.size != lessons.size) return this
    val starts = times.map { it.start }.distinct().sorted()
    return copy(
        periods = starts.mapIndexed { index, start ->
            val end = times.filter { it.start == start }.minOf { it.end }
            ImportPeriod(index + 1, start, starts.getOrNull(index + 1)?.let { minOf(end, it) } ?: end, ImportTimeSource.printed)
        },
        lessons = lessons.map { lesson ->
            val own = lesson.times!!
            lesson.copy(period = starts.indexOf(own.start) + 1, span = starts.count { own.start <= it && it < own.end })
        },
    )
}
