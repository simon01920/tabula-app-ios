package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.CancellationException
import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.bakalari.BakalariFinder
import sk.simondev.tabula.core.bakalari.BakalariPage
import sk.simondev.tabula.core.bakalari.BakalariPage.SchoolClass
import sk.simondev.tabula.core.bakalari.BakalariRequest
import sk.simondev.tabula.core.bakalari.BakalariSchool
import sk.simondev.tabula.core.bakalari.BakalariTimetable
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Division
import sk.simondev.tabula.core.bakalari.BakalariTimetable.Selection
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekAnchor
import sk.simondev.tabula.core.bakalari.BakalariTimetable.WeekDetection
import sk.simondev.tabula.core.bakalari.BakalariWeekKind
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.schoolsync.SchoolSnapshot

/**
 * A refresh found that the stored class is not what it was (another name under its ID, or its ID gone). Nothing is applied until the user answers
 * "Which class are you in now?"; [suggestions] may be empty ("Choose Another Class" only).
 */
class BakalariClassChanged(val suggestions: List<SchoolClass>) : Exception("class changed", null, false, false)

/**
 * Which Bakaláři request follows which answer (docs/specs/SCHOOL_SYNC_BAKALARI.md §2–§4): the connect steps town → school → class → groups →
 * alternating weeks → preview, and the reading of a refresh, on top of the core and [BakalariClient] (the transport rules). A public page: there is no
 * password anywhere here. The functions change this object; a caller that may be cancelled works on a [copy] and keeps it only when the step ended.
 *
 * With a [school]: Choose Groups ([selection]: its class stays, the groups are asked again) or Change Class (no [selection]). [connected]: what the
 * connection has chosen; its own class goes on in its own timetable. [asksClass]: "Which class are you in now?" is open, so the class of the same ID is the
 * answer "still that one" also under another name: timetable, groups and lesson IDs stay, only the name is new.
 */
class BakalariConnecting(
    private val wire: BakalariWire, school: BakalariSchool? = null, name: String? = null, selection: Selection? = null, private val connected: Selection? = selection,
    private val asksClass: Boolean = false,
) {
    sealed interface Step {
        data object Town : Step
        data object School : Step
        data object ChooseClass : Step
        data object ChooseGroups : Step
        data object ChooseWeek : Step
        data object Preview : Step
        /** The school typed by the address of its Bakaláři page (a school without a town, or not in the finder). */
        data object Address : Step
        /** The school or class cannot be read this way (not published, sign-in, empty, too large): say why and offer an import. */
        data class Problem(val error: BakalariError) : Step
    }

    var step: Step = if (school == null) Step.Town else Step.ChooseClass
        private set
    /** The error of the last step (shown as an alert; [closing] ones as the `Problem` page). */
    var error: BakalariError? = null
        private set

    var towns: List<BakalariFinder.Town> = emptyList()
        private set
    var townSearch = ""
    var town: String? = null
        private set
    var schools: List<BakalariFinder.School> = emptyList()
        private set
    var schoolSearch = ""
    /** A school typed by the address of its Bakaláři page (schools without a town in the finder, or not found by name). */
    var address = ""
    var school: BakalariSchool? = school
        private set
    /** The finder's name of the school, or its host when it was typed. */
    var schoolName: String? = name
        private set
    var classes: List<SchoolClass> = emptyList()
        private set
    var classSearch = ""
    private var offeredWeeks: Set<BakalariWeekKind>? = null
    var timetable: BakalariTimetable? = null
        private set
    /** This week and next week, when the school offers them and they could be read (else the changes are left out this time). */
    private var dated: List<BakalariPage> = emptyList()
    var selection: Selection? = selection
        private set

    fun copy(): BakalariConnecting = BakalariConnecting(wire, school, schoolName, selection, connected, asksClass).also {
        it.step = step
        it.error = error
        it.towns = towns
        it.townSearch = townSearch
        it.town = town
        it.schools = schools
        it.schoolSearch = schoolSearch
        it.address = address
        it.classes = classes
        it.classSearch = classSearch
        it.offeredWeeks = offeredWeeks
        it.timetable = timetable
        it.dated = dated
    }

    // Finder

    val shownTowns: List<BakalariFinder.Town> get() = BakalariFinder.search(townSearch, towns) { it.name }
    val shownSchools: List<BakalariFinder.School> get() = BakalariFinder.search(schoolSearch, schools) { it.name }
    val shownClasses: List<SchoolClass> get() = BakalariFinder.search(classSearch, classes) { it.name }

    /** The town list, once per sheet. */
    suspend fun loadTowns() = attempt { if (towns.isEmpty()) towns = BakalariFinder.towns(send(BakalariRequest.towns)) }

    suspend fun chooseTown(name: String) = attempt {
        schools = BakalariFinder.schools(send(BakalariRequest.schools(inTown = name)))
        town = name
        schoolSearch = ""
        step = Step.School
    }

    /** A school from the finder: its address is checked first (one bad row never hides the others). */
    suspend fun chooseSchool(found: BakalariFinder.School, today: LocalDate) = attempt { open(found.school(), found.name, today) }

    /** "Type the School's Address": the address page. */
    fun startAddress() {
        error = null
        step = Step.Address
    }

    /** The typed address. */
    suspend fun openAddress(today: LocalDate) = attempt { BakalariSchool.of(address).let { open(it, it.host, today) } }

    /** The class list of [school]. Another school than before forgets the class and groups. */
    private suspend fun open(school: BakalariSchool, name: String, today: LocalDate) {
        if (school != this.school) {
            selection = null
            timetable = null
            dated = emptyList()
        }
        val page = BakalariPage.read(send(BakalariRequest.classList(school)), today = today)
        this.school = school
        schoolName = name
        classes = page.classes
        offeredWeeks = page.offeredWeeks
        classSearch = ""
        step = Step.ChooseClass
    }

    /**
     * Change Class / Choose Groups / the answer to "Which class are you in now?": the class list of the connection's school; with a selection (its
     * class, by ID) or [classID] (the answer), on to that class's groups at once.
     */
    suspend fun resume(today: LocalDate, classID: String? = null) {
        val school = school ?: return
        val name = schoolName ?: return
        attempt { open(school, name, today) }
        val id = classID ?: selection?.classID
        if (error == null && id != null) chooseClass(id, today)
    }

    // Class, groups, week

    /** Reads the class's permanent week, this week and next week. Groups chosen before stay when they still exist. */
    suspend fun chooseClass(id: String, today: LocalDate) = attempt {
        val school = school ?: return@attempt
        val before = selection
        val name = classes.firstOrNull { it.id == id }?.name ?: before?.className.orEmpty()
        val read = try {
            readClass(school, id, name, wire, offeredWeeks, today)
        } catch (_: BakalariClassChanged) {
            throw BakalariError.ClassNotFound   // the list just read is out of date: choose again
        }
        timetable = read.timetable
        dated = read.dated
        fun isNamed(other: Selection) = BakalariPage.isSameName(other.className, name)
        val own = connected?.takeIf { it.classID == id && (asksClass || isNamed(it)) }
        val keys = read.timetable.divisions.mapTo(HashSet()) { it.key }
        val groups = (before?.takeIf(::isNamed) ?: own?.takeIf { asksClass })?.groups.orEmpty().filterKeys { it in keys }
        selection = Selection(id, name, groups, scopeName = own?.scopeClass?.takeIf { !BakalariPage.isSameName(it, name) })
        if (read.timetable.divisions.isEmpty()) afterGroups() else step = Step.ChooseGroups
    }

    fun group(division: Division): String? = selection?.groups?.get(division.key)

    fun setGroup(name: String?, division: Division) {
        selection = selection?.let { it.copy(groups = if (name in division.groups) it.groups + (division.key to name!!) else it.groups - division.key) }
    }

    /** The groups' Continue. */
    fun confirmGroups() {
        error = null
        try { afterGroups() } catch (error: BakalariError) { note(error) }
    }

    /** The week question when the user's lessons alternate and this and next week do not say which week is which. */
    private fun afterGroups() {
        val timetable = timetable ?: return
        val chosen = selection ?: return
        timetable.check(chosen)
        step = if (!timetable.needsWeekCycle(chosen)) Step.Preview else when (val week = timetable.detectWeek(dated, chosen)) {
            is WeekDetection.Found -> {
                selection = chosen.copy(weekAnchor = week.anchor)
                Step.Preview
            }
            WeekDetection.Unclear -> Step.ChooseWeek
            WeekDetection.NotNeeded -> Step.Preview
        }
    }

    /** Names of the cycle weeks, in order ("L", "S"). */
    val weekNames: List<String> get() = timetable?.cycleLabels.orEmpty()

    /** "This week is …": the week containing [today] is cycle week [week] (1…n). */
    fun chooseWeek(week: Int, today: LocalDate) {
        selection = selection?.copy(weekAnchor = WeekAnchor(today, week.toLong()))
        step = Step.Preview
    }

    // Preview

    class Preview(val snapshot: SchoolSnapshot, val leftOut: BakalariTimetable.LeftOut) {
        /** Weekly lessons per school day, Monday first (days without any are absent). */
        val lessonsPerDay: List<Pair<Weekday, Int>>
            get() = snapshot.timetable?.lessons.orEmpty().groupingBy { it.weekday }.eachCount().toList().sortedBy { it.first }
    }

    /** What the connection brings now (from the pages already read: no request). Throws [BakalariError]. */
    fun preview(today: LocalDate): Preview {
        val school = school ?: throw BakalariError.Unreadable
        val selection = selection ?: throw BakalariError.Unreadable
        val (snapshot, leftOut) = (timetable ?: throw BakalariError.Unreadable).snapshot(school, selection, dated, today)
        return Preview(snapshot, leftOut)
    }

    /** What [BakalariSync.connect] gets of a preview. Null before a class is chosen. */
    fun connected(snapshot: SchoolSnapshot): BakalariSync.Connected? {
        val school = school ?: return null
        return BakalariSync.Connected(school, schoolName ?: school.host, selection ?: return null, snapshot)
    }

    private suspend fun send(request: BakalariRequest): ByteArray = BakalariClient.send(request, wire)

    /** Bakaláři errors become [error]; cancellation goes on. What a strange answer may trip besides is "cannot read" (no crash). */
    private inline fun attempt(step: () -> Unit) {
        error = null
        try {
            step()
        } catch (error: BakalariError) {
            note(error)
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            note(BakalariError.Unreadable)
        }
    }

    private fun note(failure: BakalariError) {
        error = failure
        if (failure in closing) step = Step.Problem(failure)
    }

    internal class ReadClass(val timetable: BakalariTimetable, val dated: List<BakalariPage>)

    companion object {
        /** Errors that end the way through Bakaláři for this school: a page of their own instead of an alert. */
        val closing: Set<BakalariError> = setOf(BakalariError.NotPublished, BakalariError.SignInRequired, BakalariError.Empty, BakalariError.TooLarge)

        /** The heading of the page of a [closing] error. */
        fun problemTitleKey(error: BakalariError): String = "bakalari.problem.title." + error.rawValue

        /**
         * The permanent week of the class [name], asked by [id]. Tabula never switches the class by itself: when the page of [id] shows another class
         * (a), or [id] is gone from a school that still publishes its class list (b), this throws [BakalariClassChanged] with the classes to offer: the
         * one [id] now shows (a) and the one that now carries [name], when exactly one does. This week and next week follow when offered; one that cannot
         * be read leaves the changes out this time (a cancellation still cancels).
         */
        internal suspend fun readClass(
            school: BakalariSchool, id: String, name: String, wire: BakalariWire, offered: Set<BakalariWeekKind>?, today: LocalDate,
        ): ReadClass {
            fun isNamed(other: String?) = other != null && BakalariPage.isSameName(other, name)
            suspend fun week(kind: BakalariWeekKind) = BakalariPage.read(BakalariClient.send(BakalariRequest.timetable(school, kind, id), wire), kind, today)
            val page = try {
                week(BakalariWeekKind.permanent)
            } catch (_: BakalariError.NotPublished) {
                // (b) or a school that publishes nothing any more: the class list tells them apart.
                val list = BakalariPage.read(BakalariClient.send(BakalariRequest.classList(school), wire), today = today).classes
                if (list.any { it.id == id }) throw BakalariError.NotPublished
                throw BakalariClassChanged(list.filter { isNamed(it.name) }.takeIf { it.size == 1 }.orEmpty())
            }
            if (!isNamed(page.selectedClassName)) {
                val named = page.classes.filter { isNamed(it.name) && it.id != id }
                throw BakalariClassChanged(page.classes.filter { it.id == id } + named.takeIf { it.size == 1 }.orEmpty())
            }
            val timetable = BakalariTimetable(page)
            val dated = listOf(BakalariWeekKind.actual, BakalariWeekKind.next).filter { offered == null || it in offered }.mapNotNull { kind ->
                try { week(kind).takeIf { isNamed(it.selectedClassName) } } catch (_: BakalariError) { null }
            }
            return ReadClass(timetable, dated)
        }
    }
}
