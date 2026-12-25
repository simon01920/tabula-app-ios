package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.model.uuidString
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.reminders.uuidDecoder
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Constants of the live update rules. */
object LiveActivityPolicy {
    /** A lesson live update starts this long before the first lesson. */
    val lessonLead: Duration = Duration.ofMinutes(15)
    /** An exam live update starts this long before the exam (but not before the exam day). */
    val examLead: Duration = Duration.ofHours(6)
    /** "In progress" length of an exam without an end time. */
    val examAssumedDuration: Duration = Duration.ofHours(1)
    /** An ended live update stays this long. */
    val endStateDuration: Duration = Duration.ofMinutes(15)
    /** Live updates are scheduled at most this many days ahead. */
    const val scheduleHorizonDays = 3
    /** A scheduled exam live update does not start before this local time… */
    val earliestScheduledStart: LocalTime = LocalTime.of(6, 0)!!
    /** …unless the exam starts less than this after it; then it starts this long before the exam. */
    val examScheduledLead: Duration = Duration.ofMinutes(15)
    /** The longest a live update runs (the iOS limit, kept so both apps show the same). */
    val maxDuration: Duration = Duration.ofHours(8)
    /** A schedule closer than this to now is not worth it (the next run starts it directly). */
    val minimumScheduleDelay: Duration = Duration.ofMinutes(1)
    /** The more relevant one is promoted when both run. */
    const val lessonRelevance = 50.0
    const val examRelevance = 100.0
}

/** What the user chose (Settings → Live updates). Device-local, not part of the synced database. */
data class LiveActivityPreferences(
    val lessonEnabled: Boolean = true,
    val examEnabled: Boolean = true,
    /** Schedule the next live update while the app is open, so it starts on its own. */
    val autoStart: Boolean = false,
) : JSONEncodable {
    override fun toJSON() = jsonObject("lesson" to lessonEnabled, "exam" to examEnabled, "auto" to autoStart)

    companion object : JSONDecodable<LiveActivityPreferences> {
        override fun fromJSON(json: JSONValue): LiveActivityPreferences {
            val defaults = LiveActivityPreferences()
            return LiveActivityPreferences(
                json.opt("lesson", Decode.bool) ?: defaults.lessonEnabled, json.opt("exam", Decode.bool) ?: defaults.examEnabled,
                json.opt("auto", Decode.bool) ?: defaults.autoStart,
            )
        }

        /** The stored value; the defaults when it is missing or unreadable. */
        fun decode(stored: String?): LiveActivityPreferences = decodeStored(this, stored) ?: LiveActivityPreferences()
    }
}

private fun <T> decodeStored(type: JSONDecodable<T>, stored: String?): T? = try {
    stored?.let { TabulaJSON.decode(type, it.toByteArray()) }
} catch (_: DecodingError) {
    null
}

/** One ledger change of a planning run. */
sealed interface LiveActivityLedgerChange {
    data class RecordLesson(val day: LocalDate) : LiveActivityLedgerChange
    data class ForgetLesson(val day: LocalDate) : LiveActivityLedgerChange
    data class RecordExam(val id: UUID, val day: LocalDate) : LiveActivityLedgerChange
    data class ForgetExam(val id: UUID) : LiveActivityLedgerChange
}

/**
 * Which days / exams had a live update started or scheduled that the planner did not end itself, i.e. one the user swiped away, so it is not started
 * again that day. The planner records every start / schedule and forgets the key again whenever it ends that live update itself without a
 * replacement (holiday, setting off, exam deleted…), so a planner-initiated end never blocks a later start. Exams are keyed by (exam, day), so a
 * moved exam can start on its new day. Device-local; pruned to the last [keptDays] days and [keptExams] exams.
 */
data class LiveActivityLedger(val lessonDays: List<LocalDate> = emptyList(), val exams: List<ExamKey> = emptyList()) : JSONEncodable {
    /** One exam on one day. */
    data class ExamKey(val id: UUID, val day: LocalDate) : JSONEncodable {
        override fun toJSON() = jsonObject("id" to id.uuidString, "d" to day)

        companion object : JSONDecodable<ExamKey> {
            override fun fromJSON(json: JSONValue) = ExamKey(json.need("id", uuidDecoder), json.need("d", LocalDate))
        }
    }

    fun hasLesson(day: LocalDate): Boolean = day in lessonDays
    fun hasExam(id: UUID, day: LocalDate): Boolean = ExamKey(id, day) in exams

    /** The app reloads the ledger after carrying out a run's steps and applies only [changes], so writes made meanwhile are kept. */
    fun applying(changes: List<LiveActivityLedgerChange>): LiveActivityLedger = changes.fold(this) { ledger, change ->
        when (change) {
            is LiveActivityLedgerChange.RecordLesson ->
                if (ledger.hasLesson(change.day)) ledger
                else ledger.copy(lessonDays = (ledger.lessonDays + change.day).sorted().takeLast(keptDays))
            is LiveActivityLedgerChange.ForgetLesson -> ledger.copy(lessonDays = ledger.lessonDays - change.day)
            is LiveActivityLedgerChange.RecordExam ->
                if (ledger.hasExam(change.id, change.day)) ledger
                else ledger.copy(exams = (ledger.exams + ExamKey(change.id, change.day)).takeLast(keptExams))
            is LiveActivityLedgerChange.ForgetExam -> ledger.copy(exams = ledger.exams.filter { it.id != change.id })
        }
    }

    private fun forgettingLessons(from: LocalDate) = copy(lessonDays = lessonDays.filter { it < from })

    /** The Settings switches changed: a live update switched on again may start again from [today]. */
    fun applyingPreferenceChange(from: LiveActivityPreferences, to: LiveActivityPreferences, today: LocalDate): LiveActivityLedger {
        val ledger = if (to.lessonEnabled && !from.lessonEnabled) forgettingLessons(from = today) else this
        return if (to.examEnabled && !from.examEnabled) ledger.copy(exams = emptyList()) else ledger
    }

    /** Live updates were turned on again in the system settings: the ones the system ended may start again. */
    fun systemReenabled(today: LocalDate): LiveActivityLedger = forgettingLessons(from = today).copy(exams = emptyList())

    override fun toJSON() = jsonObject("days" to lessonDays, "examDays" to exams)

    companion object : JSONDecodable<LiveActivityLedger> {
        const val keptDays = 14
        const val keptExams = 32

        override fun fromJSON(json: JSONValue) = LiveActivityLedger(
            json.opt("days", Decode.list(LocalDate)).orEmpty(), json.opt("examDays", Decode.list(ExamKey)).orEmpty(),
        )

        /** The stored value; an empty ledger when it is missing or unreadable. */
        fun decode(stored: String?): LiveActivityLedger = decodeStored(this, stored) ?: LiveActivityLedger()
    }
}

enum class LiveActivityStatus {
    /** Scheduled for a start date, not started yet. */
    pending,
    active,
    /** Past its stale date, still shown. */
    stale,
    /** Ended, maybe still shown. */
    ended,
    /** Removed by the user or the system. */
    dismissed;

    /** Counts as "there is one". */
    val isRunning: Boolean get() = this == pending || this == active || this == stale
}

/** What one live update shows. At [staleDate] (the next boundary) it must be drawn again. */
data class LiveActivityContent<State : JSONEncodable>(val state: State, val staleDate: Instant?, val relevanceScore: Double) : JSONEncodable {
    override fun toJSON() = jsonObject("state" to state, "stale" to staleDate, "score" to relevanceScore)

    companion object {
        fun <State : JSONEncodable> json(state: JSONDecodable<State>) = JSONDecodable {
            LiveActivityContent(it.need("state", state), it.opt("stale", Decode.instant), it.need("score", Decode.double))
        }
    }
}

/** How long an ended live update stays. */
sealed interface LiveActivityDismissal {
    data object Immediate : LiveActivityDismissal
    data class After(val date: Instant) : LiveActivityDismissal
}

/** The alert a scheduled start shows (in the app's language). */
data class LiveActivityAlert(val title: String, val body: String)

/** One of the app's current live updates. The app stores them, since a posted notification cannot be read back. */
data class LiveActivityExisting<Attributes : JSONEncodable, State : JSONEncodable>(
    val id: String, val attributes: Attributes, val status: LiveActivityStatus, val content: LiveActivityContent<State>,
) : JSONEncodable {
    override fun toJSON() = jsonObject("id" to id, "attributes" to attributes, "status" to status, "content" to content)

    companion object {
        fun <A : JSONEncodable, S : JSONEncodable> json(attributes: JSONDecodable<A>, state: JSONDecodable<S>) = JSONDecodable {
            LiveActivityExisting(
                it.need("id", Decode.string), it.need("attributes", attributes), it.need("status", Decode.enumeration<LiveActivityStatus>()),
                it.need("content", LiveActivityContent.json(state)),
            )
        }
    }
}

/** What to do with one live update. */
sealed interface LiveActivityStep<out Attributes, out State : JSONEncodable> {
    data class Start<A, S : JSONEncodable>(val attributes: A, val content: LiveActivityContent<S>) : LiveActivityStep<A, S>
    data class Schedule<A, S : JSONEncodable>(
        val attributes: A, val content: LiveActivityContent<S>, val at: Instant, val alert: LiveActivityAlert,
    ) : LiveActivityStep<A, S>
    data class Update<S : JSONEncodable>(val id: String, val content: LiveActivityContent<S>) : LiveActivityStep<Nothing, S>
    data class End<S : JSONEncodable>(val id: String, val content: LiveActivityContent<S>?, val dismissal: LiveActivityDismissal) :
        LiveActivityStep<Nothing, S>
}

private typealias LessonState = LessonActivityAttributes.ContentState
private typealias ExamActivityState = ExamActivityAttributes.ContentState
typealias LessonActivityStep = LiveActivityStep<LessonActivityAttributes, LessonActivityAttributes.ContentState>
typealias ExamActivityStep = LiveActivityStep<ExamActivityAttributes, ExamActivityAttributes.ContentState>
typealias LessonActivityExisting = LiveActivityExisting<LessonActivityAttributes, LessonActivityAttributes.ContentState>
typealias ExamActivityExisting = LiveActivityExisting<ExamActivityAttributes, ExamActivityAttributes.ContentState>

/** Everything one planning run looks at. */
data class LiveActivityPlanInput(
    val sources: LiveActivitySources,
    val now: Instant,
    /** The app may start or schedule live updates now. */
    val canStart: Boolean,
    /** The system lets the app post them. */
    val systemEnabled: Boolean,
    /** `EntitlementsProvider.isAllowed(liveActivity)`. */
    val entitled: Boolean,
    val preferences: LiveActivityPreferences,
    val ledger: LiveActivityLedger,
    val lessons: List<LessonActivityExisting>,
    val exams: List<ExamActivityExisting>,
)

/** The result of one run. */
data class LiveActivityPlan(
    val lessonSteps: List<LessonActivityStep>,
    val examSteps: List<ExamActivityStep>,
    /** This run's ledger changes (the app applies them to a freshly loaded ledger after carrying out the steps). */
    val ledgerChanges: List<LiveActivityLedgerChange>,
    /** The input ledger with [ledgerChanges] applied. */
    val ledger: LiveActivityLedger,
    /** The next instant at which the plan changes (lesson boundary, window opening, exam start / end), if any: plan again then. */
    val nextEvaluation: Instant?,
    /** After the steps at least one lesson / exam live update is pending or running. */
    val keepsActivity: Boolean,
) {
    val isEmpty: Boolean get() = lessonSteps.isEmpty() && examSteps.isEmpty()
}

/**
 * Decides what the app does with its live updates right now: start, schedule, update or end each one. The app reads its current ones into
 * [LiveActivityExisting] values, runs [plan], carries out the steps and applies the ledger changes.
 *
 * (a) Lesson, one per school day:
 * - start when a lesson runs or the first lesson starts within `lessonLead` and none for today is running or was dismissed;
 * - schedule, with "Start automatically" on: today's window if it opens later, else the next lesson day once today's lessons are over (at most one
 *   pending);
 * - update when the content differs;
 * - end after the last lesson with the final content; immediately on a day change, a day without lessons, the setting off, the entitlement or
 *   permission gone, and for duplicates; every PENDING one as soon as "Start automatically" is off. A changed pending one is ended and scheduled
 *   again; while the app cannot start one, where nothing could replace it, it is kept.
 *
 * (b) Exam day, one per exam with a start time, one running at a time:
 * - window from the latest of the start of the exam day, start − `examLead` and close − `maxDuration` to the end;
 * - start the first exam of today whose window is open and that was not dismissed;
 * - schedule the earliest exam whose window opens later (an earlier exam added later replaces the pending one), no earlier than 06:00 unless that is
 *   less than `examScheduledLead` before the exam;
 * - end after the exam with "Exam finished", or at once when the exam is deleted, completed or moved.
 */
class LiveActivityPlanner(
    /** Renders the scheduled-start alerts. */
    private val renderer: LocalizedTextRenderer,
) {
    /** What a pass collects besides its steps. */
    private class Pass {
        val changes = ArrayList<LiveActivityLedgerChange>()
        val events = ArrayList<Instant>()
        var keeps = false
    }

    fun plan(input: LiveActivityPlanInput): LiveActivityPlan {
        val pass = Pass()
        val lessonSteps = planLessons(input, pass)
        val examSteps = planExams(input, pass)
        return LiveActivityPlan(
            lessonSteps, examSteps, pass.changes, input.ledger.applying(pass.changes), pass.events.filter { it > input.now }.minOrNull(), pass.keeps,
        )
    }

    // Lessons

    private fun planLessons(input: LiveActivityPlanInput, pass: Pass): List<LessonActivityStep> {
        val now = input.now
        val running = input.lessons.filter { it.status.isRunning }.sortedBy { it.id }
        if (!input.preferences.lessonEnabled || !input.entitled || !input.systemEnabled) {
            pass.changes += running.map { it.attributes.day }.distinct().sorted().map(LiveActivityLedgerChange::ForgetLesson)
            return running.map { LiveActivityStep.End(it.id, null, LiveActivityDismissal.Immediate) }
        }
        val style = input.sources.style
        val today = input.sources.context.localDate(now)
        val todayDay = input.sources.lessonDay(today)
        val horizon = today.adding(days = LiveActivityPolicy.scheduleHorizonDays)
        val nextDay = input.sources.lessonDays.firstOrNull { it.day > today && it.day <= horizon }
        val autoStart = input.preferences.autoStart
        val steps = ArrayList<LessonActivityStep>()
        var keptToday: LessonActivityExisting? = null
        var keptPending: LessonActivityExisting? = null
        val ended = HashSet<LocalDate>() // days whose live update the planner ended itself (forgotten unless replaced)
        val started = HashSet<LocalDate>() // days started or scheduled in this run

        for (activity in running) {
            val day = activity.attributes.day
            val isPending = activity.status == LiveActivityStatus.pending
            fun end(content: LiveActivityContent<LessonState>? = null, dismissal: LiveActivityDismissal = LiveActivityDismissal.Immediate) {
                steps += LiveActivityStep.End(activity.id, content, dismissal)
                ended += day
            }
            fun isScheduledFor(lessons: LiveActivityLessonDay) = !input.canStart || activity.content == scheduledLessonContent(lessons, style)
            when {
                day < today -> end(finalLessonContent(activity.content.state.style))
                isPending && !autoStart -> end() // "Start automatically" was switched off: cancel what it scheduled
                day == today -> when {
                    todayDay == null -> end() // no lessons (any more) today: holiday, cancelled day, all lessons moved
                    // A duplicate; the kept one keeps the key.
                    keptToday != null -> steps += LiveActivityStep.End(activity.id, null, LiveActivityDismissal.Immediate)
                    now >= todayDay.lastEnd -> end(finalLessonContent(style), dismissal(todayDay.lastEnd, now))
                    isPending && !isScheduledFor(todayDay) -> end() // changed: replaced below
                    else -> keptToday = activity
                }
                isPending && keptPending == null && nextDay?.day == day && isScheduledFor(nextDay) -> keptPending = activity
                // Still a lesson day; planned again when the app can start one.
                isPending && keptPending == null && !input.canStart && input.sources.lessonDay(day) != null -> keptPending = activity
                else -> end()
            }
        }

        fun isBlocked(day: LocalDate) = input.ledger.hasLesson(day) && day !in ended
        fun schedule(lessons: LiveActivityLessonDay) {
            val open = lessons.firstStart - LiveActivityPolicy.lessonLead
            if (!autoStart || open < now + LiveActivityPolicy.minimumScheduleDelay) return
            steps += LiveActivityStep.Schedule(LessonActivityAttributes(lessons.day), scheduledLessonContent(lessons, style), open, lessonAlert(lessons))
            started += lessons.day
        }
        val isTodayBusy = todayDay != null && now < todayDay.lastEnd
        if (todayDay != null && isTodayBusy) {
            val open = todayDay.firstStart - LiveActivityPolicy.lessonLead
            pass.events += listOf(open, todayDay.lastEnd) + todayDay.lessons.flatMap { listOf(it.start, it.end) }
            val kept = keptToday
            val desired = runningLessonContent(todayDay, style, now)
            if (kept != null) {
                if (kept.status != LiveActivityStatus.pending && kept.content != desired) steps += LiveActivityStep.Update(kept.id, desired)
            } else if (input.canStart && !isBlocked(today)) {
                if (now >= open) {
                    steps += LiveActivityStep.Start(LessonActivityAttributes(today), desired)
                    started += today
                } else {
                    schedule(todayDay)
                }
            }
        }
        if (!isTodayBusy && keptPending == null && input.canStart && nextDay != null && !isBlocked(nextDay.day)) schedule(nextDay)

        val kept = listOfNotNull(keptToday, keptPending).map { it.attributes.day }.toSet()
        pass.changes += started.sorted().map(LiveActivityLedgerChange::RecordLesson)
        pass.changes += (ended - started - kept).sorted().map(LiveActivityLedgerChange::ForgetLesson)
        if (kept.isNotEmpty() || started.isNotEmpty()) pass.keeps = true
        return steps
    }

    private fun lessonAlert(day: LiveActivityLessonDay): LiveActivityAlert = day.lessons.first().let {
        LiveActivityAlert(
            renderer.string("today.header.first"), renderer.format("liveActivity.alert.at", it.subject.name, renderer.formatter.time(it.start)),
        )
    }

    // Exams

    private fun planExams(input: LiveActivityPlanInput, pass: Pass): List<ExamActivityStep> {
        val now = input.now
        val running = input.exams.filter { it.status.isRunning }.sortedBy { it.id }
        if (!input.preferences.examEnabled || !input.entitled || !input.systemEnabled) {
            pass.changes += running.map { it.attributes.examID }.distinct().sortedBy { it.uuidString }.map(LiveActivityLedgerChange::ForgetExam)
            return running.map { LiveActivityStep.End(it.id, null, LiveActivityDismissal.Immediate) }
        }
        val style = input.sources.style
        val context = input.sources.context
        val today = context.localDate(now)
        val exams = input.sources.exams.filter { it.close > now }
        val pendingIDs = running.filter { it.status == LiveActivityStatus.pending }.map { it.attributes.examID }.toSet()
        fun isRecorded(exam: LiveActivityExam) = input.ledger.hasExam(exam.id, exam.day)
        // The exam a scheduled start is for: the earliest whose window opens later and that the user did not dismiss.
        val upcoming = if (!input.preferences.autoStart) null
        else exams.firstOrNull { windowStart(it, context) > now && (!isRecorded(it) || it.id in pendingIDs) }

        val steps = ArrayList<ExamActivityStep>()
        val kept = LinkedHashMap<UUID, ExamActivityExisting>()
        val ended = HashSet<UUID>() // exams whose live update the planner ended itself (forgotten unless replaced)
        val started = HashMap<UUID, LocalDate>()
        for (activity in running) {
            val id = activity.attributes.examID
            val isPending = activity.status == LiveActivityStatus.pending
            fun end(content: LiveActivityContent<ExamActivityState>? = null, dismissal: LiveActivityDismissal = LiveActivityDismissal.Immediate) {
                steps += LiveActivityStep.End(activity.id, content, dismissal)
                ended += id
            }
            val exam = input.sources.exams.firstOrNull { it.id == id }
            when {
                exam == null -> end() // deleted, completed, or moved beyond the horizon
                isPending && !input.preferences.autoStart -> end()
                id in kept -> steps += LiveActivityStep.End(activity.id, null, LiveActivityDismissal.Immediate) // a duplicate
                now >= exam.close -> end(examContent(exam, style, staleDate = null, isFinal = true), dismissal(exam.close, now))
                isPending ->
                    // Unchanged, or nothing could replace it now; otherwise changed or no longer the earliest: replaced below.
                    if (!input.canStart || (upcoming?.id == id && activity.content == examContent(exam, style, exam.start))) kept[id] = activity else end()
                exam.day != today -> end() // moved to a later day while it ran
                else -> {
                    kept[id] = activity
                    val desired = runningExamContent(exam, style, now)
                    if (activity.content != desired) steps += LiveActivityStep.Update(activity.id, desired)
                }
            }
        }
        pass.events += exams.flatMap { listOf(windowStart(it, context), it.start, it.close) }

        fun isBlocked(exam: LiveActivityExam) = isRecorded(exam) && exam.id !in ended
        // One at a time; the next one starts when the previous one ended.
        if (input.canStart && kept.values.none { it.status != LiveActivityStatus.pending }) {
            exams.firstOrNull { it.day == today && now >= windowStart(it, context) && it.id !in kept && !isBlocked(it) }?.let {
                steps += LiveActivityStep.Start(ExamActivityAttributes(it.id), runningExamContent(it, style, now))
                started[it.id] = it.day
            }
        }
        val hasPending = kept.values.any { it.status == LiveActivityStatus.pending }
        if (!hasPending && input.canStart && upcoming != null && upcoming.id !in kept && upcoming.id !in started && !isBlocked(upcoming)) {
            val at = scheduledStart(upcoming, context)
            if (at >= now + LiveActivityPolicy.minimumScheduleDelay) {
                steps += LiveActivityStep.Schedule(
                    ExamActivityAttributes(upcoming.id), examContent(upcoming, style, upcoming.start), at,
                    LiveActivityAlert(
                        renderer.string("liveActivity.exam.today"),
                        renderer.format("liveActivity.alert.at", upcoming.title, renderer.formatter.time(upcoming.start)),
                    ),
                )
                started[upcoming.id] = upcoming.day
            }
        }
        pass.changes += started.entries.sortedBy { it.key.uuidString }.map { LiveActivityLedgerChange.RecordExam(it.key, it.value) }
        pass.changes += (ended - started.keys - kept.keys).sortedBy { it.uuidString }.map(LiveActivityLedgerChange::ForgetExam)
        if (kept.isNotEmpty() || started.isNotEmpty()) pass.keeps = true
        return steps
    }

    companion object {
        /**
         * The content while lessons run: stale at the next lesson boundary, when it must be drawn again (the presenter computes the current lesson at
         * that moment).
         */
        internal fun runningLessonContent(day: LiveActivityLessonDay, style: LiveActivityStyle, now: Instant): LiveActivityContent<LessonState> {
            val index = LiveActivityTimeline.currentIndex(day.lessons, now) ?: day.lessons.size
            val boundary = day.lessons.flatMap { listOf(it.start, it.end) }.filter { it > now }.minOrNull()
            return LiveActivityContent(LessonState(day.lessons, index, false, style), boundary, LiveActivityPolicy.lessonRelevance)
        }

        /** A scheduled lesson live update: the running content before the first lesson, so it needs no update when it starts. */
        internal fun scheduledLessonContent(day: LiveActivityLessonDay, style: LiveActivityStyle) =
            LiveActivityContent(LessonState(day.lessons, 0, false, style), day.lessons.first().start, LiveActivityPolicy.lessonRelevance)

        /** "No more lessons today". */
        internal fun finalLessonContent(style: LiveActivityStyle) =
            LiveActivityContent(LessonState(emptyList(), 0, true, style), null, LiveActivityPolicy.lessonRelevance)

        /** The content while the exam window is open: stale at the start (countdown → "in progress"), then at the end. */
        internal fun runningExamContent(exam: LiveActivityExam, style: LiveActivityStyle, now: Instant) =
            examContent(exam, style, listOf(exam.start, exam.close).filter { it > now }.minOrNull())

        internal fun examContent(exam: LiveActivityExam, style: LiveActivityStyle, staleDate: Instant?, isFinal: Boolean = false) = LiveActivityContent(
            ExamActivityState(exam.title, exam.subject, exam.room, exam.start, exam.end, isFinal, style), staleDate, LiveActivityPolicy.examRelevance,
        )

        /** When the exam's window opens; it closes at its `close`. */
        internal fun windowStart(exam: LiveActivityExam, context: CalendarContext): Instant = maxOf(
            context.startOfDay(exam.day), exam.start - LiveActivityPolicy.examLead, exam.close - LiveActivityPolicy.maxDuration,
        )

        /**
         * When a scheduled exam live update starts: the window's start, but not before 06:00 on the exam day unless the exam starts less than
         * `examScheduledLead` after 06:00 (then that lead before the exam, still inside the window).
         */
        internal fun scheduledStart(exam: LiveActivityExam, context: CalendarContext): Instant {
            val open = windowStart(exam, context)
            val latest = exam.start - LiveActivityPolicy.examScheduledLead
            val wanted = maxOf(open, context.date(exam.day, LiveActivityPolicy.earliestScheduledStart))
            return if (wanted <= latest) wanted else maxOf(open, latest)
        }

        /** An ended live update stays until `endStateDuration` after it ended. */
        internal fun dismissal(endedAt: Instant, now: Instant): LiveActivityDismissal =
            (endedAt + LiveActivityPolicy.endStateDuration).let { if (it > now) LiveActivityDismissal.After(it) else LiveActivityDismissal.Immediate }
    }
}

/** Which lesson is current at an instant (shared by the planner and the presenter). */
object LiveActivityTimeline {
    /**
     * Index of the lesson in progress at [instant] (of overlapping ones the one that started last), else of the next one; null after the last lesson.
     * Never before [from].
     */
    fun currentIndex(lessons: List<LiveActivityLesson>, instant: Instant, from: Int = 0): Int? {
        val candidates = lessons.indices.filter { it >= from }
        return candidates.filter { instant >= lessons[it].start && instant < lessons[it].end }.maxWithOrNull(compareBy({ lessons[it].start }, { it }))
            ?: candidates.firstOrNull { lessons[it].start > instant }
    }
}
