package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.support.OpenVocabulary
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.theme.PalettePack

/** Checks every rule of the format; throws the first [ShareError], else returns what is odd but allowed. */
fun SharePayloadV1.validate(): List<ShareWarning> = ShareValidator(this).run()

object SharePalette {
    val colorKeys: Set<String> = PalettePack.all.flatMap { pack -> pack.colors.map { it.nameKey } }.toSet()
}

internal class ShareValidator(private val payload: SharePayloadV1) {
    private val warnings = ArrayList<ShareWarning>()
    private val seenUnknown = HashSet<String>()
    private val periodKeys = HashSet<Int>()

    fun run(): List<ShareWarning> {
        checkCounts()
        checkTimetable()
        payload.subjects.forEachIndexed { index, subject -> checkSubject(subject, "s[$index]", index) }
        payload.bellSchedules.forEachIndexed { index, schedule -> checkSchedule(schedule, "b[$index]", index) }
        payload.terms.forEachIndexed { index, term ->
            name(term.name) { "r[$index].n" }
            checkRange(term.range, "r[$index]")
        }
        payload.breaks.forEachIndexed { index, item ->
            name(item.name) { "h[$index].n" }
            checkRange(item.range, "h[$index]")
            vocabulary(item.kind, "breakKind") { "h[$index].t" }
        }
        payload.lessons.forEachIndexed { index, lesson -> checkLesson(lesson, "l[$index]") }
        if (payload.lessons.isEmpty()) warnings += ShareWarning.NoLessons
        val disabled = payload.lessons.count { (it.day as? DayKey.Weekday)?.weekday?.let { day -> day !in payload.timetable.enabledDays } == true }
        if (disabled > 0) warnings += ShareWarning.LessonsOnDisabledDays(disabled)
        payload.tasks.forEachIndexed { index, task -> checkTask(task, "k[$index]") }
        payload.exams.forEachIndexed { index, exam -> checkExam(exam, "x[$index]") }
        return warnings
    }

    private fun checkCounts() {
        if (!payload.includesTasks && !(payload.tasks.isEmpty() && payload.exams.isEmpty())) throw ShareError.InvalidValue("k")
        val counts = listOf(
            ShareCollection.subjects to payload.subjects.size, ShareCollection.lessons to payload.lessons.size,
            ShareCollection.bellSchedules to payload.bellSchedules.size, ShareCollection.terms to payload.terms.size,
            ShareCollection.breaks to payload.breaks.size, ShareCollection.tasks to payload.tasks.size,
            ShareCollection.exams to payload.exams.size,
        )
        for ((collection, count) in counts) if (count > collection.limit) throw ShareError.TooMany(collection, count)
    }

    // Timetable

    private fun checkTimetable() {
        val timetable = payload.timetable
        name(timetable.name) { "t.n" }
        timetable.emoji?.let { checkEmoji(it, "t.e") }
        checkRotation(timetable.rotation)
        when (val structure = timetable.timeStructure) {
            is ShareTimeStructure.BellSchedule -> {
                if (structure.defaultIndex !in payload.bellSchedules.indices) throw ShareError.DanglingReference("t.ts.d")
                structure.perWeekday.keys.sorted().firstOrNull { structure.perWeekday[it] !in payload.bellSchedules.indices }
                    ?.let { throw ShareError.DanglingReference("t.ts.w.${it.rawValue}") }
            }
            is ShareTimeStructure.FreeForm -> require(structure.defaultDurationMinutes in 1..1439) { "t.ts.m" }
        }
        for (field in timetable.fieldVisibility.sorted()) vocabulary(field, "lessonField") { "t.fv" }
        vocabulary(timetable.defaultView, "timetableView") { "t.dv" }
        vocabulary(timetable.density, "density") { "t.de" }
        timetable.palettePackID?.let { pack -> vocabulary(pack, "palettePack") { "t.pp" } }
    }

    private fun checkRotation(rotation: RotationScheme) {
        when (rotation) {
            RotationScheme.None -> {}
            is RotationScheme.WeekCycle -> {
                val cycle = rotation.cycle
                require(cycle.length in WeekCycle.validLengths) { "t.ro.n" }
                when (val anchor = cycle.anchor) {
                    is WeekCycleAnchor.IsoWeekParity -> {
                        require(anchor.offset in 0 until cycle.length) { "t.ro.a.o" }
                        vocabulary(anchor.policy, "parityPolicy") { "t.ro.a.p" }
                    }
                    is WeekCycleAnchor.ReferenceWeek -> {
                        checkDate(anchor.date) { "t.ro.a.d" }
                        require(anchor.cycleWeek in 1..cycle.length) { "t.ro.a.w" }
                    }
                }
                checkLabels(cycle.labels)
            }
            is RotationScheme.DayCycle -> {
                val cycle = rotation.cycle
                require(cycle.length in DayCycle.validLengths) { "t.ro.n" }
                checkDate(cycle.anchorDate) { "t.ro.d" }
                require(cycle.anchorIndex in 1..cycle.length) { "t.ro.i" }
                require(cycle.schoolDays.isNotEmpty()) { "t.ro.sd" }
                checkLabels(cycle.labels)
            }
        }
    }

    private fun checkLabels(labels: List<String>?) {
        if (labels == null) return
        // A label count different from the length is tolerated (the persisted model only warns), but bounded.
        require(labels.size <= DayCycle.validLengths.last) { "t.ro.lb" }
        labels.forEachIndexed { index, label -> name(label) { "t.ro.lb[$index]" } }
    }

    // Subjects and schedules

    private fun checkSubject(subject: ShareSubject, path: String, index: Int) {
        name(subject.name) { "$path.n" }
        name(subject.shortName) { "$path.sn" }
        when (val colorName = subject.colorName) {
            is TextValue.Key -> {
                require(colorName.value.length in 1..ShareLimits.maxNameLength && colorName.value.all(ShareText::isKeyCharacter)) { "$path.ck" }
                if (colorName.value !in SharePalette.colorKeys) warnings += ShareWarning.UnknownColorName(index)
            }
            is TextValue.Literal -> name(colorName.value) { "$path.cl" }
            null -> {}
        }
        when (val symbol = subject.symbol) {
            is SubjectSymbol.Emoji -> checkEmoji(symbol.value, "$path.se")
            is SubjectSymbol.SystemImage -> require(ShareText.isValidSystemImage(symbol.value)) { "$path.si" }
            null -> {}
        }
        name(subject.defaultRoom) { "$path.r" }
        name(subject.defaultBuilding) { "$path.bd" }
        name(subject.defaultTeacher) { "$path.te" }
        notes(subject.notes) { "$path.no" }
        if (subject.sortIndex != null) require(subject.sortIndex in 0 until ShareLimits.maxSubjects) { "$path.o" }
        if (subject.creditsHundredths != null) require(subject.creditsHundredths in SubjectCredits.range) { "$path.cr" }
    }

    private fun checkSchedule(schedule: ShareBellSchedule, path: String, index: Int) {
        name(schedule.name) { "$path.n" }
        if (schedule.periods.size > ShareLimits.maxPeriodsPerSchedule) {
            throw ShareError.TooMany(ShareCollection.periods, schedule.periods.size)
        }
        val keys = HashSet<Int>()
        schedule.periods.forEachIndexed { periodIndex, period ->
            val periodPath = "$path.p[$periodIndex]"
            require(period.key in 0 until maxPeriodKey) { "$periodPath.k" }
            if (!keys.add(period.key)) throw ShareError.Duplicate("$periodPath.k")
            name(period.label) { "$periodPath.l" }
            if (period.end <= period.start) throw ShareError.InvalidTimeRange(periodPath)
            vocabulary(period.kind, "periodKind") { "$periodPath.t" }
        }
        periodKeys += keys
        val sorted = schedule.periods.sortedWith(compareBy(SharePeriod::start, SharePeriod::end))
        if (sorted.zipWithNext().any { (a, b) -> b.start < a.end }) warnings += ShareWarning.OverlappingPeriods(index)
    }

    // Lessons

    private fun checkLesson(lesson: ShareLesson, path: String) {
        if (lesson.subject !in payload.subjects.indices) throw ShareError.DanglingReference("$path.s")
        val rotation = payload.timetable.rotation
        when (val day = lesson.day) {
            is DayKey.Weekday -> require(rotation !is RotationScheme.DayCycle) { "$path.w" }
            is DayKey.CycleDay -> require(rotation is RotationScheme.DayCycle && day.index in 1..rotation.cycle.length) { "$path.c" }
        }
        lesson.cycleWeeks?.let { weeks ->
            val maxWeek = (rotation as? RotationScheme.WeekCycle)?.cycle?.length ?: WeekCycle.validLengths.last
            require(weeks.all { it in 1..maxWeek }) { "$path.cw" }
        }
        when (val slot = lesson.slot) {
            is ShareLessonSlot.Period -> {
                if (slot.key !in periodKeys) throw ShareError.DanglingReference("$path.p")
                require(slot.span in 1..ShareLimits.maxSpan) { "$path.n" }
            }
            is ShareLessonSlot.Time -> if (slot.end <= slot.start) throw ShareError.InvalidTimeRange(path)
        }
        when (val validity = lesson.validity) {
            ShareValidity.Always -> {}
            is ShareValidity.Terms ->
                if (!validity.terms.all { it in payload.terms.indices }) throw ShareError.DanglingReference("$path.vt")
            is ShareValidity.Range -> checkRange(validity.range, "$path.vr")
        }
        name(lesson.room) { "$path.r" }
        name(lesson.building) { "$path.bd" }
        name(lesson.teacher) { "$path.te" }
        lesson.lessonType?.let { type -> vocabulary(type, "lessonType") { "$path.ty" } }
        notes(lesson.notes) { "$path.no" }
        checkList(lesson.bringList, ShareCollection.bringList, "$path.br")
    }

    // Tasks and exams

    private fun checkTask(task: ShareTask, path: String) {
        name(task.title) { "$path.n" }
        vocabulary(task.kind, "taskKind") { "$path.t" }
        if (task.subject != null && task.subject !in payload.subjects.indices) throw ShareError.DanglingReference("$path.s")
        task.due?.date?.let { date -> checkDate(date) { "$path.dd" } }
        task.linkedLesson?.let { link ->
            if (link.lesson !in payload.lessons.indices) throw ShareError.DanglingReference("$path.ll")
            checkDate(link.date) { "$path.ll.d" }
        }
        notes(task.notes) { "$path.no" }
        task.repeatRule?.let { rule ->
            vocabulary(rule.frequency, "repeatFrequency") { "$path.rp.f" }
            require(rule.interval in 1..ShareLimits.maxRepeatInterval) { "$path.rp.i" }
            rule.until?.let { until -> checkDate(until) { "$path.rp.u" } }
        }
        checkList(task.subtasks, ShareCollection.subtasks, "$path.st")
    }

    private fun checkExam(exam: ShareExam, path: String) {
        name(exam.title) { "$path.n" }
        vocabulary(exam.kind, "examKind") { "$path.t" }
        if (exam.subject != null && exam.subject !in payload.subjects.indices) throw ShareError.DanglingReference("$path.s")
        checkDate(exam.date) { "$path.d" }
        if (exam.start != null && exam.end != null && exam.end <= exam.start) throw ShareError.InvalidTimeRange(path)
        name(exam.room) { "$path.r" }
        name(exam.building) { "$path.bd" }
        checkList(exam.topics, ShareCollection.topics, "$path.tp")
        notes(exam.notes) { "$path.no" }
    }

    // Helpers

    /** [ShareError.InvalidValue] at the path unless [condition]. */
    private inline fun require(condition: Boolean, path: () -> String) {
        if (!condition) throw ShareError.InvalidValue(path())
    }

    private inline fun name(text: String?, path: () -> String) {
        if (text != null) ShareText.check(text, ShareLimits.maxNameLength, path = path)
    }

    private inline fun notes(text: String?, path: () -> String) {
        if (text != null) ShareText.check(text, ShareLimits.maxNotesLength, ShareText.Kind.multiLine, path)
    }

    private fun checkList(items: List<String>, collection: ShareCollection, path: String) {
        if (items.size > collection.limit) throw ShareError.TooMany(collection, items.size)
        items.forEachIndexed { index, item -> ShareText.check(item, ShareLimits.maxListItemLength) { "$path[$index]" } }
    }

    private fun checkEmoji(emoji: String, path: String) {
        ShareText.check(emoji, ShareLimits.maxEmojiLength) { path }
        require(emoji.isNotEmpty()) { path }
    }

    private inline fun checkDate(date: LocalDate, path: () -> String) = require(date.year in validYears, path)

    private fun checkRange(range: LocalDateRange, path: String) {
        checkDate(range.start) { "$path.a" }
        checkDate(range.end) { "$path.z" }
        if (range.isEmpty) throw ShareError.InvalidDateRange(path)
    }

    /** Warns once per field and value when this version does not know the value. Unknown values are kept. */
    private inline fun vocabulary(value: OpenVocabulary, field: String, path: () -> String) {
        require(ShareText.isValidVocabulary(value.rawValue), path)
        if (!value.isKnown && seenUnknown.add("$field=${value.rawValue}")) warnings += ShareWarning.UnknownValue(field, value.rawValue)
    }

    companion object {
        val validYears = 1970..2199
        const val maxPeriodKey = ShareLimits.maxBellSchedules * ShareLimits.maxPeriodsPerSchedule
    }
}
