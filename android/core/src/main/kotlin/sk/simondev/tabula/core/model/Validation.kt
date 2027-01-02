package sk.simondev.tabula.core.model

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.support.*
import java.util.UUID

/**
 * A problem found by `TabulaDatabase.validate()`. Validation never mutates or rejects data; callers decide. "Passes validation"
 * means **no `error` issues**.
 */
data class ValidationIssue(
    val severity: Severity,
    val code: Code,
    /** The entity that has the problem. */
    val entityType: EntityType,
    val entityID: UUID,
    /** The child record/period concerned, if any. */
    val childID: UUID? = null,
    /** JSON field name concerned, if any (e.g. `"subjectID"`). */
    val field: String? = null,
    /** The other entity involved (the missing/deleted target, the overlapping period, …), if any. */
    val relatedID: UUID? = null,
    /** The offending value in text form, if useful. */
    val value: String? = null,
) {
    enum class Severity {
        /** Worth knowing (e.g. an enabled day without lessons, a value from a newer app version). */
        info,
        /** Suspicious but usable (e.g. overlapping periods, a reference to a deleted entity). */
        warning,
        /** Broken data (dangling reference, duplicate ID, end ≤ start, out-of-range value). */
        error,
    }

    /** Kind of issue. The names are stable (l10n keys and logs). */
    enum class Code {
        /** `schemaVersion` differs from the current one. */
        unsupportedSchemaVersion,
        /** The same UUID is used twice (entities, or children/periods within their parent). */
        duplicateID,
        /** A referenced entity/period does not exist. */
        danglingReference,
        /** A live entity references a tombstoned one. */
        referencesDeletedEntity,
        /** A reference points into a different timetable than the referencing entity's. */
        crossTimetableReference,
        /** End is not after start (periods, lessons, exams) or an empty quiet-hours window. */
        invalidTimeRange,
        /** A date range ends before it starts. */
        invalidDateRange,
        /** Two periods of one bell schedule overlap. */
        overlappingPeriods,
        /** A value is out of its allowed range or inconsistent with its timetable. */
        invalidValue,
        /** A cycle week outside 1…length of the timetable's week cycle: the override or lesson can never apply as intended. */
        cycleWeekOutOfRange,
        /**
         * A day cycle's `schoolDays` and the timetable's `enabledDays` disagree: a school day that is not shown silently consumes
         * a cycle day, and a shown day that is not a school day never has lessons.
         */
        schoolDaysMismatch,
        /** A value from an open vocabulary / open union this version does not know (preserved as is). */
        unknownValue,
        /** An enabled weekday (or cycle day) has no lessons. */
        emptyScheduleDay;

        val l10nKey: String get() = "validation.$name"
    }

    /**
     * Localisable message without arguments, so no translated noun is ever inserted into a sentence. Show [entityTypeName] as a
     * separate label; [field]/[value] are technical (debug screen only).
     */
    val message: LocalizedText get() = LocalizedText(code.l10nKey)
    val entityTypeName: LocalizedText get() = LocalizedText(entityType.l10nKey)

    /** Debug rendering. */
    override fun toString(): String = listOfNotNull(
        "$severity $code $entityType ${entityID.uuidString}",
        childID?.let { "child=${it.uuidString}" }, field?.let { "field=$it" },
        relatedID?.let { "related=${it.uuidString}" }, value?.let { "value=$it" },
    ).joinToString(" ")

    internal companion object {
        private val sortKeys: List<(ValidationIssue) -> String> = listOf(
            { it.entityType.name }, { it.entityID.uuidString }, { it.field ?: "" }, { it.code.name },
            { it.childID?.uuidString ?: "" }, { it.relatedID?.uuidString ?: "" }, { it.value ?: "" },
        )

        /** [issues] in the deterministic order of `validate()`. Each key is built once per issue, not per comparison. */
        fun canonicallyOrdered(issues: List<ValidationIssue>): List<ValidationIssue> =
            issues.map { issue -> sortKeys.map { it(issue) } to issue }.sortedWith { a, b ->
                a.first.indices.firstNotNullOfOrNull { i -> compareScalars(a.first[i], b.first[i]).takeIf { it != 0 } } ?: 0
            }.map { it.second }
    }
}

/**
 * Checks referential integrity and invariants. Deterministic: the same database yields the same issues in the same order.
 * Tombstoned entities are skipped (except for duplicate-ID and metadata checks).
 */
fun TabulaDatabase.validate(): List<ValidationIssue> =
    ValidationIssue.canonicallyOrdered(Validator(this).apply { run() }.issues)

/** True when `validate()` reports no `error` issue. */
val TabulaDatabase.isValid: Boolean get() = validate().none { it.severity == ValidationIssue.Severity.error }

private class Validator(private val db: TabulaDatabase) {
    val issues = ArrayList<ValidationIssue>()

    private class Owner(val type: EntityType, val id: UUID)

    private val timetables = index(db.timetables)
    private val subjects = index(db.subjects)
    private val bellSchedules = index(db.bellSchedules)
    private val lessons = index(db.lessons)
    private val terms = index(db.terms)
    private val exams = index(db.exams)

    /** The first entity per ID wins. */
    private fun <T : SyncEntity> index(items: List<T>): Map<UUID, T> = items.asReversed().associateBy { it.id.uuid }

    fun run() {
        checkSchemaVersion()
        checkDuplicateIDs()
        checkMetadata()
        checkSettings()
        db.timetables.live().forEach(::check)
        for (subject in db.subjects.live()) reference(subject.timetableID, timetables, owner(subject), "timetableID")
        db.bellSchedules.live().forEach(::check)
        db.lessons.live().forEach(::check)
        for (term in db.terms.live()) {
            reference(term.timetableID, timetables, owner(term), "timetableID")
            if (term.range.isEmpty) add(error, Code.invalidDateRange, owner(term), "range")
        }
        db.breaks.live().forEach(::check)
        db.overrides.live().forEach(::check)
        db.tasks.live().forEach(::check)
        db.exams.live().forEach(::check)
        db.reminderRules.live().forEach(::check)
        checkAbsences()
        db.grades.live().forEach(::check)
    }

    // Helpers

    private val info = ValidationIssue.Severity.info
    private val warning = ValidationIssue.Severity.warning
    private val error = ValidationIssue.Severity.error

    private fun <T : SyncEntity> List<T>.live() = filter { !it.isDeleted }

    private fun owner(entity: SyncEntity) = Owner(entity.entityType, entity.id.uuid)

    private fun add(
        severity: ValidationIssue.Severity, code: Code, owner: Owner, field: String? = null, child: EntityID<*>? = null,
        related: EntityID<*>? = null, value: Any? = null,
    ) {
        issues += ValidationIssue(severity, code, owner.type, owner.id, child?.uuid, field, related?.uuid, value?.toString())
    }

    /** Checks that [id] exists, is live and (optionally) belongs to [timetable]. */
    private fun <T : SyncEntity> reference(
        id: EntityID<T>, index: Map<UUID, T>, owner: Owner, field: String, timetable: EntityID<Timetable>? = null,
        timetableOf: (T) -> EntityID<Timetable>? = { null },
    ) {
        val target = index[id.uuid]
        when {
            target == null -> add(error, Code.danglingReference, owner, field, related = id)
            target.isDeleted -> add(warning, Code.referencesDeletedEntity, owner, field, related = id)
            timetable != null && (timetableOf(target) ?: timetable) != timetable ->
                add(warning, Code.crossTimetableReference, owner, field, related = id)
        }
    }

    private fun unknown(value: OpenVocabulary?, owner: Owner, field: String, child: EntityID<*>? = null) {
        if (value != null && !value.isKnown) add(info, Code.unknownValue, owner, field, child, value = value.rawValue)
    }

    // Database-wide

    private fun checkSchemaVersion() {
        if (db.schemaVersion != TabulaDatabase.currentSchemaVersion) {
            add(error, Code.unsupportedSchemaVersion, owner(db.settings), "schemaVersion", value = db.schemaVersion)
        }
    }

    private fun checkDuplicateIDs() {
        val seen = HashSet<UUID>()
        for (entity in db.allEntities) if (!seen.add(entity.id.uuid)) add(error, Code.duplicateID, owner(entity), "id")
        for (task in db.tasks) {
            val children = HashSet<UUID>()
            for (child in task.subtasks + task.attachments) {
                if (!children.add(child.id.uuid)) add(error, Code.duplicateID, owner(task), "id", child.id)
            }
        }
        for (schedule in db.bellSchedules) {
            val periods = HashSet<UUID>()
            for (period in schedule.periods) {
                if (!periods.add(period.id.uuid)) add(error, Code.duplicateID, owner(schedule), "periods", period.id)
            }
        }
    }

    private fun checkMetadata() {
        fun check(meta: EntityMeta, owner: Owner, child: EntityID<*>? = null) {
            if (meta.updatedAt < meta.createdAt) add(warning, Code.invalidValue, owner, "meta.updatedAt", child)
            if (meta.fieldClocks.values.any { it > meta.updatedAt || it < meta.createdAt }) {
                add(warning, Code.invalidValue, owner, "meta.fieldClocks", child)
            }
        }
        for (entity in db.allEntities) {
            check(entity.meta, owner(entity))
            if (entity is TaskItem) for (child in entity.subtasks + entity.attachments) check(child.meta, owner(entity), child.id)
        }
    }

    // Settings

    private fun checkSettings() {
        val settings = db.settings
        val me = owner(settings)
        if (settings.id != AppSettings.singletonID) add(warning, Code.invalidValue, me, "id")
        if (settings.isDeleted) add(error, Code.invalidValue, me, "meta.isDeleted")
        settings.activeTimetableID?.let { reference(it, timetables, me, "activeTimetableID") }
        val zone = settings.timeZoneMode
        if (zone is TimeZoneMode.Fixed && timeZone(zone.identifier) == null) {
            add(warning, Code.invalidValue, me, "timeZoneMode", value = zone.identifier)
        }
        unknown(settings.palettePackID, me, "palettePackID")
        unknown(settings.profile, me, "profile")
        unknown(settings.hourCycle, me, "hourCycle")
        unknown(settings.appearance, me, "appearance")
        unknown(settings.gridLayout, me, "gridLayout")
        unknown(settings.absenceMode, me, "absenceMode")
        allowances(settings.absenceDefaultAllowance?.let { mapOf("" to it) }, me, "absenceDefaultAllowance")
        allowances(settings.absenceTypeAllowances, me, "absenceTypeAllowances")
        when (val period = settings.absencePeriod) {
            is AbsencePeriod.Range -> if (period.range.isEmpty) add(error, Code.invalidDateRange, me, "absencePeriod")
            is AbsencePeriod.Term -> reference(period.termID, terms, me, "absencePeriod")
            is AbsencePeriod.Unknown -> add(info, Code.unknownValue, me, "absencePeriod")
            else -> {}
        }
        settings.globalQuietHours?.let {
            if (it.start == it.end) add(warning, Code.invalidTimeRange, me, "globalQuietHours")
        }
        if (settings.timeSensitivePolicy.maxLeadMinutes < 0) {
            add(error, Code.invalidValue, me, "timeSensitivePolicy", value = settings.timeSensitivePolicy.maxLeadMinutes)
        }
    }

    // Absences

    private fun allowances(map: Map<String, Int>?, owner: Owner, field: String) {
        for ((key, value) in map.orEmpty()) {
            if (value !in 0..AbsenceSettings.maxAllowance) {
                add(error, Code.invalidValue, owner, field, value = if (key.isEmpty()) value else "$key=$value")
            }
        }
    }

    private fun checkAbsences() {
        for (subject in db.subjects.live()) {
            allowances(subject.absenceAllowances, owner(subject), "absenceAllowances")
            subject.creditsHundredths?.takeIf { it !in SubjectCredits.range }?.let {
                add(error, Code.invalidValue, owner(subject), "creditsHundredths", value = it.toString())
            }
        }
        for (absence in db.absences.live()) {
            val me = owner(absence)
            // Records outlive their lesson and subject (tombstones stay, the snapshot groups them), so a deleted lesson or subject
            // is fine. Reported: a missing timetable (error); a deleted timetable, whose records sync cleans up; a lesson or
            // snapshot subject that is not in the database at all, or belongs to another timetable.
            val timetable = timetables[absence.timetableID.uuid]
            if (timetable == null) {
                add(error, Code.danglingReference, me, "timetableID", related = absence.timetableID)
            } else if (timetable.isDeleted) {
                add(warning, Code.referencesDeletedEntity, me, "timetableID", related = absence.timetableID)
            }
            val lesson = lessons[absence.lessonID.uuid]
            if (lesson == null) {
                add(warning, Code.danglingReference, me, "lessonID", related = absence.lessonID)
            } else if (lesson.timetableID != absence.timetableID) {
                add(warning, Code.crossTimetableReference, me, "lessonID", related = absence.lessonID)
            }
            val subject = subjects[absence.subjectID.uuid]
            if (subject == null) {
                add(warning, Code.danglingReference, me, "subjectID", related = absence.subjectID)
            } else if (subject.timetableID != absence.timetableID) {
                add(warning, Code.crossTimetableReference, me, "subjectID", related = absence.subjectID)
            }
            // Duplicates are impossible through the app: the ID derives from (lessonID, date).
            if (!absence.hasDerivedID) add(error, Code.invalidValue, me, "id")
            unknown(absence.lessonType, me, "lessonType")
        }
    }

    // Grades

    /**
     * Like an absence: a missing timetable is an error; a missing or deleted subject and a missing or deleted exam are warnings, so one
     * record that arrives before its subject cannot make a whole sync merge fail.
     */
    private fun check(grade: Grade) {
        val me = owner(grade)
        reference(grade.timetableID, timetables, me, "timetableID")
        softReference(grade.subjectID, subjects, me, "subjectID")
        val subject = subjects[grade.subjectID.uuid]
        if (subject != null && !subject.isDeleted && subject.timetableID != grade.timetableID) {
            add(warning, Code.crossTimetableReference, me, "subjectID", related = grade.subjectID)
        }
        grade.examID?.let { softReference(it, exams, me, "examID") }
        if (grade.valueHundredths !in Grade.valueRange) add(error, Code.invalidValue, me, "valueHundredths", value = grade.valueHundredths)
        if (grade.weightHundredths !in Grade.weightRange) add(error, Code.invalidValue, me, "weightHundredths", value = grade.weightHundredths)
    }

    /** [reference], but a missing target is only a warning. */
    private fun <T : SyncEntity> softReference(id: EntityID<T>, index: Map<UUID, T>, owner: Owner, field: String) {
        val target = index[id.uuid]
        if (target == null) add(warning, Code.danglingReference, owner, field, related = id)
        else if (target.isDeleted) add(warning, Code.referencesDeletedEntity, owner, field, related = id)
    }

    // Timetable

    private fun check(timetable: Timetable) {
        val me = owner(timetable)
        if (timetable.enabledDays.isEmpty()) add(warning, Code.invalidValue, me, "enabledDays")
        unknown(timetable.density, me, "density")
        when (val rotation = timetable.rotation) {
            RotationScheme.None -> {}
            is RotationScheme.WeekCycle -> {
                val cycle = rotation.cycle
                if (cycle.length !in WeekCycle.validLengths) add(error, Code.invalidValue, me, "rotation", value = cycle.length)
                checkLabels(cycle.labels, cycle.length, me)
                when (val anchor = cycle.anchor) {
                    is WeekCycleAnchor.ReferenceWeek -> if (anchor.cycleWeek !in 1..maxOf(1, cycle.length)) {
                        add(error, Code.invalidValue, me, "rotation.anchor", value = anchor.cycleWeek)
                    }
                    is WeekCycleAnchor.IsoWeekParity -> unknown(anchor.policy, me, "rotation.anchor.policy")
                }
            }
            is RotationScheme.DayCycle -> {
                val cycle = rotation.cycle
                if (cycle.length !in DayCycle.validLengths) add(error, Code.invalidValue, me, "rotation", value = cycle.length)
                if (cycle.anchorIndex !in 1..maxOf(1, cycle.length)) {
                    add(error, Code.invalidValue, me, "rotation.anchorIndex", value = cycle.anchorIndex)
                }
                if (cycle.schoolDays.isEmpty()) add(error, Code.invalidValue, me, "rotation.schoolDays")
                checkSchoolDays(cycle, timetable)
                checkLabels(cycle.labels, cycle.length, me)
            }
        }
        when (val structure = timetable.timeStructure) {
            is TimeStructure.BellSchedule -> for (id in structure.referencedBellScheduleIDs) {
                reference(id, bellSchedules, me, "timeStructure", timetable.id) { it.timetableID }
            }
            is TimeStructure.FreeForm -> if (structure.defaultDurationMinutes !in 1 until LocalTime.minutesPerDay) {
                add(error, Code.invalidValue, me, "timeStructure", value = structure.defaultDurationMinutes)
            }
        }
        for (field in timetable.fieldVisibility.visibleFields) unknown(field, me, "fieldVisibility")
        unknown(timetable.defaultView, me, "defaultView")
        unknown(timetable.palettePackID, me, "palettePackID")
        checkEmptyDays(timetable)
    }

    private fun checkLabels(labels: List<String>?, length: Int, owner: Owner) {
        if (labels != null && labels.size != length) add(warning, Code.invalidValue, owner, "rotation.labels", value = labels.size)
    }

    /** One warning per weekday that is a school day but not enabled, or enabled but not a school day. */
    private fun checkSchoolDays(cycle: DayCycle, timetable: Timetable) {
        if (cycle.schoolDays.isEmpty() || timetable.enabledDays.isEmpty()) return
        val me = owner(timetable)
        for (day in cycle.schoolDays - timetable.enabledDays) {
            add(warning, Code.schoolDaysMismatch, me, "rotation.schoolDays", value = day.rawValue)
        }
        for (day in timetable.enabledDays - cycle.schoolDays) {
            add(warning, Code.schoolDaysMismatch, me, "enabledDays", value = day.rawValue)
        }
    }

    private fun checkEmptyDays(timetable: Timetable) {
        val keys = db.lessons.live().filter { it.timetableID == timetable.id }.mapTo(HashSet()) { it.occurrence.day }
        val rotation = timetable.rotation
        if (rotation is RotationScheme.DayCycle) {
            if (rotation.cycle.length !in DayCycle.validLengths) return
            for (index in 1..rotation.cycle.length) {
                if (DayKey.CycleDay(index) !in keys) add(info, Code.emptyScheduleDay, owner(timetable), "rotation", value = index)
            }
        } else {
            for (day in timetable.enabledDays) {
                if (DayKey.Weekday(day) !in keys) add(info, Code.emptyScheduleDay, owner(timetable), "enabledDays", value = day.rawValue)
            }
        }
    }

    // Bell schedule

    private fun check(schedule: BellSchedule) {
        val me = owner(schedule)
        reference(schedule.timetableID, timetables, me, "timetableID")
        for (period in schedule.periods) {
            if (period.end <= period.start) add(error, Code.invalidTimeRange, me, "periods", period.id)
            unknown(period.kind, me, "periods.kind", period.id)
        }
        val valid = schedule.periods.filter { it.end > it.start }
        for ((i, a) in valid.withIndex()) {
            for (b in valid.drop(i + 1)) {
                if (a.start < b.end && b.start < a.end) {
                    val (first, second) = if (compareValuesBy(a, b, Period::start, Period::id) <= 0) a to b else b to a
                    add(warning, Code.overlappingPeriods, me, "periods", second.id, related = first.id)
                }
            }
        }
    }

    // Lesson

    private fun check(lesson: Lesson) {
        val me = owner(lesson)
        reference(lesson.timetableID, timetables, me, "timetableID")
        reference(lesson.subjectID, subjects, me, "subjectID", lesson.timetableID) { it.timetableID }
        val timetable = timetables[lesson.timetableID.uuid]
        if (timetable != null) {
            val day = lesson.occurrence.day
            checkDayKey(day, timetable, me, "occurrence")
            if (day is DayKey.Weekday && day.weekday !in timetable.enabledDays) {
                add(warning, Code.invalidValue, me, "occurrence", value = day.weekday.rawValue)
            }
            lesson.occurrence.cycleWeeks?.let { checkCycleWeeks(it, timetable, me) }
        }
        checkSlot(lesson.slot, timetable, me, "slot")
        // Never shown or opened when it fails; a warning, so a damaged link never blocks anything.
        if (lesson.link != null && OnlineLessonLink.validated(lesson.link) == null) add(warning, Code.invalidValue, me, "link")
        when (val validity = lesson.validity) {
            LessonValidity.Always -> {}
            is LessonValidity.Terms -> {
                if (validity.termIDs.isEmpty()) add(warning, Code.invalidValue, me, "validity")
                for (id in validity.termIDs) reference(id, terms, me, "validity", lesson.timetableID) { it.timetableID }
            }
            is LessonValidity.Range -> if (validity.range.isEmpty) add(error, Code.invalidDateRange, me, "validity")
            // Warning, not info: the lesson is hidden on every date until the app is updated.
            is LessonValidity.Unknown -> add(warning, Code.unknownValue, me, "validity", value = validity.raw["kind"]?.stringValue)
        }
        unknown(lesson.lessonType, me, "lessonType")
    }

    private fun checkDayKey(key: DayKey, timetable: Timetable, owner: Owner, field: String) {
        val cycle = (timetable.rotation as? RotationScheme.DayCycle)?.cycle
        when (key) {
            is DayKey.Weekday -> if (cycle != null) add(error, Code.invalidValue, owner, field, value = "weekday")
            is DayKey.CycleDay -> if (cycle == null || key.index !in 1..maxOf(1, cycle.length)) {
                add(error, Code.invalidValue, owner, field, value = key.index)
            }
        }
    }

    private fun checkCycleWeeks(weeks: Set<Int>, timetable: Timetable, owner: Owner) {
        val cycle = (timetable.rotation as? RotationScheme.WeekCycle)?.cycle
        if (cycle == null || weeks.isEmpty()) add(warning, Code.invalidValue, owner, "occurrence.cycleWeeks")
        if (cycle == null) return
        for (week in weeks) {
            if (week !in 1..maxOf(1, cycle.length)) {
                add(error, Code.cycleWeekOutOfRange, owner, "occurrence.cycleWeeks", value = week)
            }
        }
    }

    private fun checkSlot(slot: LessonSlot, timetable: Timetable?, owner: Owner, field: String) {
        when (slot) {
            is LessonSlot.Time -> if (slot.end <= slot.start) add(error, Code.invalidTimeRange, owner, field)
            is LessonSlot.Period -> {
                if (slot.span < 1) add(error, Code.invalidValue, owner, field, value = slot.span)
                if (timetable == null) return
                val structure = timetable.timeStructure
                if (structure !is TimeStructure.BellSchedule) {
                    return add(warning, Code.invalidValue, owner, field, value = "freeForm")
                }
                if (db.bellSchedules.none { !it.isDeleted && it.timetableID == timetable.id && it.period(slot.periodID) != null }) {
                    return add(error, Code.danglingReference, owner, field, related = slot.periodID)
                }
                val defaultSchedule = bellSchedules[structure.defaultID.uuid] ?: return
                val period = defaultSchedule.period(slot.periodID) ?: return
                if (period.kind != PeriodKind.lesson) {
                    return add(warning, Code.invalidValue, owner, field, value = period.kind.rawValue)
                }
                val lessonPeriods = defaultSchedule.lessonPeriods
                // Not `index + span`: a hostile span would overflow.
                if (slot.span >= 1 && slot.span > lessonPeriods.size - lessonPeriods.indexOfFirst { it.id == slot.periodID }) {
                    add(warning, Code.invalidValue, owner, field, value = slot.span)
                }
            }
        }
    }

    // Break / override

    private fun check(item: CalendarBreak) {
        val me = owner(item)
        item.timetableID?.let { reference(it, timetables, me, "timetableID") }
        if (item.range.isEmpty) add(error, Code.invalidDateRange, me, "range")
        unknown(item.kind, me, "kind")
    }

    private fun check(item: ScheduleOverride) {
        val me = owner(item)
        reference(item.timetableID, timetables, me, "timetableID")
        val timetable = timetables[item.timetableID.uuid]
        when (val change = item.change) {
            is OverrideChange.CancelLesson -> reference(change.lessonID, lessons, me, "change", item.timetableID) { it.timetableID }
            is OverrideChange.ModifyLesson -> {
                reference(change.lessonID, lessons, me, "change", item.timetableID) { it.timetableID }
                change.patch.subjectID?.let { id ->
                    reference(id, subjects, me, "change.patch.subjectID", item.timetableID) { it.timetableID }
                }
                change.patch.slot?.let { checkSlot(it, timetable, me, "change.patch.slot") }
                unknown(change.patch.lessonType, me, "change.patch.lessonType")
            }
            is OverrideChange.AddLesson -> {
                reference(change.lesson.subjectID, subjects, me, "change.lesson.subjectID", item.timetableID) { it.timetableID }
                checkSlot(change.lesson.slot, timetable, me, "change.lesson.slot")
                unknown(change.lesson.lessonType, me, "change.lesson.lessonType")
            }
            is OverrideChange.CancelDay -> {}
            is OverrideChange.UseBellSchedule ->
                reference(change.bellScheduleID, bellSchedules, me, "change", item.timetableID) { it.timetableID }
            is OverrideChange.FollowDay -> if (timetable != null) {
                checkDayKey(change.day, timetable, me, "change.day")
                val week = change.cycleWeek ?: return
                val cycle = (timetable.rotation as? RotationScheme.WeekCycle)?.cycle
                if (cycle == null) {
                    add(warning, Code.invalidValue, me, "change.cycleWeek", value = week)
                } else if (week !in 1..maxOf(1, cycle.length)) {
                    add(error, Code.cycleWeekOutOfRange, me, "change.cycleWeek", value = week)
                }
            }
            is OverrideChange.Unknown -> add(info, Code.unknownValue, me, "change", value = change.raw["kind"]?.stringValue)
        }
    }

    // Task / exam / rule

    private fun check(task: TaskItem) {
        val me = owner(task)
        task.subjectID?.let { reference(it, subjects, me, "subjectID") }
        task.timetableID?.let { reference(it, timetables, me, "timetableID") }
        task.linkedLesson?.let { reference(it.lessonID, lessons, me, "linkedLesson") }
        task.examID?.let { softReference(it, exams, me, "examID") }
        task.durationMinutes?.let { if (it !in TaskItem.studyDurations) add(error, Code.invalidValue, me, "durationMinutes", value = it) }
        unknown(task.kind, me, "kind")
        (task.due as? TaskDue.Unknown)?.let { add(info, Code.unknownValue, me, "due", value = it.raw["kind"]?.stringValue) }
        task.repeatRule?.let {
            if (it.interval < 1) add(error, Code.invalidValue, me, "repeatRule", value = it.interval)
            unknown(it.frequency, me, "repeatRule.frequency")
        }
        for (attachment in task.attachments) {
            if (!attachment.meta.isDeleted) unknown(attachment.kind, me, "attachments.kind", attachment.id)
        }
        task.reminderOverride?.let { checkOverride(it, me) }
    }

    private fun check(exam: Exam) {
        val me = owner(exam)
        exam.subjectID?.let { reference(it, subjects, me, "subjectID") }
        exam.timetableID?.let { reference(it, timetables, me, "timetableID") }
        if (exam.start != null && exam.end != null && exam.end <= exam.start) add(error, Code.invalidTimeRange, me, "end")
        unknown(exam.kind, me, "kind")
        exam.reminderOverride?.let { checkOverride(it, me) }
    }

    private fun check(rule: ReminderRule) {
        val me = owner(rule)
        unknown(rule.target, me, "target")
        if (rule.offsets.isEmpty()) add(warning, Code.invalidValue, me, "offsets")
        checkOffsets(rule.offsets, me, "offsets")
        rule.followUp?.let { checkFollowUp(it, me, "followUp") }
        unknown(rule.tier, me, "tier")
        rule.quietHours?.let { if (it.start == it.end) add(warning, Code.invalidTimeRange, me, "quietHours") }
        if (rule.origin == RuleOrigin.preset && rule.tier == DeliveryTier.alarm) {
            add(warning, Code.invalidValue, me, "tier", value = rule.tier.rawValue)
        }
    }

    private fun checkOverride(override: ReminderOverride, owner: Owner) {
        override.offsets?.let { checkOffsets(it, owner, "reminderOverride.offsets") }
        unknown(override.tier, owner, "reminderOverride.tier")
        (override.followUp as? FollowUpOverride.Custom)?.let { checkFollowUp(it.followUp, owner, "reminderOverride.followUp") }
    }

    private fun checkFollowUp(followUp: FollowUp, owner: Owner, field: String) {
        when (followUp) {
            is FollowUp.AfterMinutes -> if (followUp.minutes <= 0) add(error, Code.invalidValue, owner, field, value = followUp.minutes)
            is FollowUp.NextMorning -> {}
            is FollowUp.Unknown -> add(info, Code.unknownValue, owner, field, value = followUp.raw["kind"]?.stringValue)
        }
    }

    private fun checkOffsets(offsets: List<ReminderOffset>, owner: Owner, field: String) {
        for (offset in offsets) {
            when (offset) {
                is ReminderOffset.MinutesBefore -> if (offset.minutes < 0) add(error, Code.invalidValue, owner, field, value = offset.minutes)
                is ReminderOffset.DaysBefore -> if (offset.days < 0) add(error, Code.invalidValue, owner, field, value = offset.days)
                is ReminderOffset.Unknown -> add(info, Code.unknownValue, owner, field, value = offset.raw["kind"]?.stringValue)
            }
        }
    }
}

private typealias Code = ValidationIssue.Code
