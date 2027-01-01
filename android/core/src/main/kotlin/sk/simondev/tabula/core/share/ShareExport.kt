package sk.simondev.tabula.core.share

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.support.OpenVocabulary
import sk.simondev.tabula.core.support.TextValue

data class ShareExportResult(val payload: SharePayloadV1, val warnings: List<ShareWarning>)

object ShareExport {
    fun makePayload(db: TabulaDatabase, timetableID: EntityID<Timetable>, includeTasks: Boolean): ShareExportResult {
        val source = db.timetables.firstOrNull { it.id == timetableID && !it.isDeleted } ?: throw ShareError.TimetableNotFound
        val builder = Builder(db, source, includeTasks)
        val payload = builder.build()
        payload.validate()
        return ShareExportResult(payload, builder.warnings())
    }

    fun encode(db: TabulaDatabase, timetableID: EntityID<Timetable>, includeTasks: Boolean): Pair<ShareEnvelope, List<ShareWarning>> {
        val result = makePayload(db, timetableID, includeTasks)
        return ShareCodec.encode(result.payload) to result.warnings
    }

    private class Builder(val db: TabulaDatabase, val source: Timetable, val includeTasks: Boolean) {
        private val sanitizer = Sanitizer()
        private var skippedLessons = 0

        fun warnings(): List<ShareWarning> = sanitizer.warnings(skippedLessons)

        fun build(): SharePayloadV1 {
            val ttID = source.id
            // ID order everywhere: the same timetable gives the same bytes on every device.
            fun <E : SyncEntity> own(items: List<E>, belongs: (E) -> Boolean) =
                items.filter { !it.isDeleted && belongs(it) }.sortedBy { it.id }
            val subjects = own(db.subjects) { it.timetableID == ttID }
            val schedules = own(db.bellSchedules) { it.timetableID == ttID }
            val terms = own(db.terms) { it.timetableID == ttID }
            val breaks = own(db.breaks) { it.timetableID == null || it.timetableID == ttID }
            val lessons = own(db.lessons) { it.timetableID == ttID }
            limit(ShareCollection.subjects, subjects)
            limit(ShareCollection.bellSchedules, schedules)
            limit(ShareCollection.terms, terms)
            limit(ShareCollection.breaks, breaks)
            limit(ShareCollection.lessons, lessons)
            val subjectIndex = indexMap(subjects)
            val subjectRanks = SubjectOrder.denseRanks(subjects)
            val scheduleIndex = indexMap(schedules)
            val termIndex = indexMap(terms)

            // Period keys: first appearance over schedules (ID order) and periods (start, end, ID).
            val periodKey = HashMap<EntityID<Period>, Int>()
            val sharedSchedules = schedules.map { schedule ->
                val periods = schedule.periods.sortedWith(compareBy(Period::start, Period::end, Period::id)).map { period ->
                    val key = periodKey.getOrPut(period.id) { periodKey.size }
                    SharePeriod(
                        key, sanitizer.optionalName(period.label), period.start, period.end,
                        sanitizer.vocabulary(period.kind) ?: PeriodKind.lesson,
                    )
                }
                ShareBellSchedule(sanitizer.name(schedule.name), periods)
            }

            val lessonIndex = HashMap<EntityID<Lesson>, Int>()
            val sharedLessons = ArrayList<ShareLesson>()
            for (lesson in lessons) {
                val subject = subjectIndex[lesson.subjectID]
                val slot = when (val slot = lesson.slot) {
                    is LessonSlot.Period -> periodKey[slot.periodID]?.let { ShareLessonSlot.Period(it, slot.span) }
                    is LessonSlot.Time -> ShareLessonSlot.Time(slot.start, slot.end)
                }
                if (subject == null || slot == null) { skippedLessons += 1; continue }
                val validity = when (val validity = lesson.validity) {
                    LessonValidity.Always -> ShareValidity.Always
                    is LessonValidity.Terms -> ShareValidity.Terms(validity.termIDs.mapNotNull { termIndex[it] }.toSet())
                    is LessonValidity.Range -> ShareValidity.Range(validity.range)
                    // A validity kind from a newer version cannot be expressed in v1 and must not widen to
                    // "always": the lesson is left out (counted in `ValuesDropped`).
                    is LessonValidity.Unknown -> { sanitizer.dropped += 1; continue }
                }
                lessonIndex[lesson.id] = sharedLessons.size
                sharedLessons += ShareLesson(
                    subject, lesson.occurrence.day, lesson.occurrence.cycleWeeks, slot, validity,
                    sanitizer.optionalName(lesson.room), sanitizer.optionalName(lesson.building), sanitizer.optionalName(lesson.teacher),
                    lesson.lessonType?.let { sanitizer.vocabulary(it) }, sanitizer.optionalNotes(lesson.notes),
                    sanitizer.list(lesson.bringList, ShareLimits.maxBringListItems),
                )
            }

            val timeStructure = when (val structure = source.timeStructure) {
                // A missing schedule maps to an out-of-range index, which validation reports.
                is TimeStructure.BellSchedule -> ShareTimeStructure.BellSchedule(
                    scheduleIndex[structure.defaultID] ?: -1, structure.perWeekday.mapValues { scheduleIndex[it.value] ?: -1 },
                )
                is TimeStructure.FreeForm -> ShareTimeStructure.FreeForm(structure.defaultDurationMinutes)
            }
            val payload = SharePayloadV1(
                ShareTimetable(
                    sanitizer.name(source.name), source.emoji?.let(sanitizer::emoji), source.enabledDays, sanitizer.rotation(source.rotation),
                    source.rotationWeekStart, timeStructure,
                    source.fieldVisibility.visibleFields.mapNotNull { sanitizer.vocabulary(it) }.toSet(),
                    sanitizer.vocabulary(source.defaultView) ?: TimetableViewKind.grid,
                    sanitizer.vocabulary(source.density) ?: Density.comfortable, source.palettePackID?.let { sanitizer.vocabulary(it) },
                ),
                subjects.map { sanitizer.subject(it).copy(sortIndex = subjectRanks[it.id], creditsHundredths = it.credits?.hundredths) }, sharedSchedules, sharedLessons,
                terms.map { ShareTerm(sanitizer.name(it.name), it.range) },
                breaks.map { ShareBreak(sanitizer.name(it.name), it.range, sanitizer.vocabulary(it.kind) ?: BreakKind.holiday) },
            )
            if (!includeTasks) return payload

            fun belongs(timetableID: EntityID<Timetable>?, subjectID: EntityID<Subject>?) =
                timetableID == ttID || (timetableID == null && subjectID != null && subjectID in subjectIndex)
            // Revision sessions are the sender's own plan.
            val tasks = own(db.tasks) { !it.isCompleted && it.kind != TaskKind.study && belongs(it.timetableID, it.subjectID) }
            val exams = own(db.exams) { !it.isCompleted && belongs(it.timetableID, it.subjectID) }
            limit(ShareCollection.tasks, tasks)
            limit(ShareCollection.exams, exams)
            return payload.copy(
                includesTasks = true,
                tasks = tasks.map { task ->
                    val subtasks = task.subtasks.filter { !it.meta.isDeleted }.sortedWith(compareBy(Subtask::sortIndex, Subtask::id))
                    val repeatRule = task.repeatRule?.takeIf { sanitizer.vocabulary(it.frequency) != null }
                    ShareTask(
                        sanitizer.name(task.title), sanitizer.vocabulary(task.kind) ?: TaskKind.homework,
                        task.subjectID?.let { subjectIndex[it] }, sanitizer.due(task.due),
                        task.linkedLesson?.let { link -> lessonIndex[link.lessonID]?.let { ShareLessonLink(it, link.date) } },
                        task.priority, sanitizer.optionalNotes(task.notes), repeatRule,
                        sanitizer.list(subtasks.map { it.title }, ShareLimits.maxSubtasks),
                    )
                },
                exams = exams.map { exam ->
                    ShareExam(
                        sanitizer.name(exam.title), sanitizer.vocabulary(exam.kind) ?: ExamKind.written,
                        exam.subjectID?.let { subjectIndex[it] }, exam.date, exam.start, exam.end, sanitizer.optionalName(exam.room),
                        sanitizer.optionalName(exam.building), sanitizer.list(exam.topics, ShareLimits.maxTopics),
                        sanitizer.optionalNotes(exam.notes),
                    )
                },
            )
        }

        private fun limit(collection: ShareCollection, items: List<*>) {
            if (items.size > collection.limit) throw ShareError.TooMany(collection, items.size)
        }

        private fun <E : SyncEntity> indexMap(items: List<E>): Map<EntityID<*>, Int> =
            items.withIndex().associate { (index, item) -> item.id to index }
    }

    /** Makes every text and value fit the format, and counts what it changed. */
    private class Sanitizer {
        var dropped = 0
        private var shortened = 0
        private var cleaned = 0
        private var listsShortened = 0

        private fun text(value: String, limit: Int, kind: ShareText.Kind): String {
            val result = ShareText.sanitize(value, limit, kind)
            if (result.removedCharacters) cleaned += 1
            if (result.shortened) shortened += 1
            return result.text
        }

        fun name(value: String): String = text(value, ShareLimits.maxNameLength, ShareText.Kind.singleLine)
        fun optionalName(value: String?): String? = value?.let(::name)
        fun optionalNotes(value: String?): String? = value?.let { text(it, ShareLimits.maxNotesLength, ShareText.Kind.multiLine) }

        fun list(items: List<String>, maxItems: Int): List<String> {
            if (items.size > maxItems) listsShortened += 1
            return items.take(maxItems).map { text(it, ShareLimits.maxListItemLength, ShareText.Kind.singleLine) }
        }

        /** [value] when it can be sent, else null and counted as dropped. */
        private fun <T> kept(value: T, isValid: Boolean): T? {
            if (!isValid) dropped += 1
            return if (isValid) value else null
        }

        fun <V : OpenVocabulary> vocabulary(value: V): V? = kept(value, ShareText.isValidVocabulary(value.rawValue))
        fun emoji(value: String): String? = kept(value, ShareText.isValidEmoji(value))
        fun due(value: TaskDue?): TaskDue? = value?.let { kept(it, it.isKnown) }

        private fun labels(labels: List<String>?): List<String>? =
            labels?.let { kept(it, it.size <= DayCycle.validLengths.last) }?.map(::name)

        fun rotation(rotation: RotationScheme): RotationScheme = when (rotation) {
            RotationScheme.None -> rotation
            is RotationScheme.WeekCycle -> {
                val cycle = rotation.cycle
                val anchor = cycle.anchor
                RotationScheme.WeekCycle(cycle.copy(
                    // Offsets are equivalent modulo the cycle length; the wire format requires 0..<length.
                    anchor = if (anchor is WeekCycleAnchor.IsoWeekParity && cycle.length in WeekCycle.validLengths) {
                        anchor.copy(offset = Math.floorMod(anchor.offset, cycle.length))
                    } else {
                        anchor
                    },
                    labels = labels(cycle.labels),
                ))
            }
            is RotationScheme.DayCycle -> RotationScheme.DayCycle(rotation.cycle.copy(labels = labels(rotation.cycle.labels)))
        }

        fun subject(subject: Subject): ShareSubject {
            val colorName = when (val name = subject.colorName) {
                is TextValue.Key -> kept(name, name.value in SharePalette.colorKeys)
                is TextValue.Literal -> TextValue.Literal(name(name.value))
                null -> null
            }
            val symbol = when (val symbol = subject.symbol) {
                is SubjectSymbol.Emoji -> emoji(symbol.value)?.let(SubjectSymbol::Emoji)
                is SubjectSymbol.SystemImage -> kept(symbol, ShareText.isValidSystemImage(symbol.value))
                null -> null
            }
            return ShareSubject(
                name(subject.name), optionalName(subject.shortName), subject.color, colorName, symbol, optionalName(subject.defaultRoom),
                optionalName(subject.defaultBuilding), optionalName(subject.defaultTeacher), optionalNotes(subject.notes),
            )
        }

        fun warnings(skippedLessons: Int): List<ShareWarning> = listOfNotNull(
            if (shortened > 0) ShareWarning.TextShortened(shortened) else null,
            if (cleaned > 0) ShareWarning.CharactersRemoved(cleaned) else null,
            if (listsShortened > 0) ShareWarning.ListsShortened(listsShortened) else null,
            if (skippedLessons > 0) ShareWarning.SkippedLessons(skippedLessons) else null,
            if (dropped > 0) ShareWarning.ValuesDropped(dropped) else null,
        )
    }
}
