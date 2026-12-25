package sk.simondev.tabula.absences

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.AbsenceCounter
import sk.simondev.tabula.design.*
import sk.simondev.tabula.editors.DateRow
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.components.AbsencePresentation

/** Settings › Absences: the switch, how to count (first: the list below depends on it), the summary, and the allowances per course. */
@Composable
fun AbsencesSettingsView() {
    val model = appModel
    val settings = model.settings.absenceSettings
    NavigationPage(l10n("settings.absences.title")) {
        ReadableWidth {
            Disabled(model.isReadOnly) {
                Form {
                    Section(footer = l10n("settings.absences.enabled.footer")) {
                        Toggle(l10n("settings.absences.enabled"), settings.isEnabled, { on -> model.updateAbsenceSettings { it.copy(isEnabled = on) } }, TallRow)
                    }
                    if (settings.isEnabled) {
                        CountingSection(settings)
                        model.activeTimetable?.let { SummarySection(it.id) }
                        if (settings.mode.effective == AbsenceMode.perCourse) Section(l10n("absences.allowance.header"), l10n("absences.allowance.note")) {
                            AbsenceAllowanceRows(settings, model::updateAbsenceSettings)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SummarySection(timetableID: EntityID<Timetable>) {
    val model = appModel
    val database = model.database ?: return
    val summary = remember(database, model.today, model.calendarContext, timetableID) { AbsenceCounter.summary(timetableID, database, model.today, model.calendarContext) }
    val subjects = AbsencePresentation.subjectsByID(database.subjects)
    val overall = summary.settings.mode.effective == AbsenceMode.overall
    val groups = if (overall) summary.groups.sortedWith(compareByDescending<sk.simondev.tabula.core.schedule.AbsenceGroupCount> { it.count }.thenBy { it.group })
    else AbsencePresentation.sortedByUrgency(summary.groups, subjects, model.formatter.locale)
    Section(l10n(if (overall) "settings.absences.summary.overall" else "settings.absences.summary.courses"), model.absencePeriodFooter(summary, timetableID)) {
        if (overall) Text(AbsencePresentation.total(summary.total, model.renderer), TallRow, Font.body.semibold())
        groups.forEach { count ->
            key(count.group) {
                NavigationLink({ AbsenceGroupView(count.group, timetableID) }, TallTapRow) {
                    AbsenceStatusRow(count.count, if (overall) null else count.allowance, AbsencePresentation.groupName(count.group, subjects, model.renderer))
                }
            }
        }
    }
}

@Composable
private fun CountingSection(settings: AbsenceSettings) = Section(l10n("settings.absences.counting")) {
    val model = appModel
    val names = mapOf(AbsenceMode.perCourse to l10n("settings.absences.mode.perCourse"), AbsenceMode.overall to l10n("settings.absences.mode.overall"))
    MenuPicker(l10n("settings.absences.mode"), names.keys.toList(), settings.mode.effective, { mode -> model.updateAbsenceSettings { it.copy(mode = mode) } }, TallRow) { names[it].orEmpty() }
    AbsencePeriodPicker(settings.period) { period -> model.updateAbsenceSettings { it.copy(period = period) } }
}

/** The period rows: current term, school year, each term of the active timetable or a custom range with its two dates. */
@Composable
private fun AbsencePeriodPicker(period: AbsencePeriod, onChange: (AbsencePeriod) -> Unit) {
    val model = appModel
    val terms = model.activeTimetable?.let { active -> model.database?.terms.orEmpty().filter { it.timetableID == active.id && !it.isDeleted } }.orEmpty().sortedWith(compareBy({ it.range.start }, { it.id }))
    // The custom option carries the shown range, so switching to it keeps sensible dates.
    val custom = period as? AbsencePeriod.Range ?: AbsencePeriod.Range(period.dateRange(model.today, terms))
    val options = listOf(AbsencePeriod.CurrentTerm, AbsencePeriod.SchoolYear) + terms.map { AbsencePeriod.Term(it.id) } + custom
    val choice = when (period) {
        is AbsencePeriod.Unknown -> AbsencePeriod.SchoolYear
        is AbsencePeriod.Term -> period.takeIf { it in options } ?: AbsencePeriod.CurrentTerm
        else -> period
    }
    val current = l10n("settings.absences.period.currentTerm"); val year = l10n("settings.absences.period.schoolYear"); val range = l10n("settings.absences.period.custom")
    MenuPicker(l10n("settings.absences.period"), options, choice, onChange, TallRow) { option ->
        when (option) {
            AbsencePeriod.CurrentTerm -> current
            is AbsencePeriod.Term -> terms.firstOrNull { it.id == option.termID }?.name.orEmpty()
            is AbsencePeriod.Range -> range
            else -> year
        }
    }
    if (period is AbsencePeriod.Range) {
        val (start, end) = period.range
        DateRow(l10n("settings.absences.period.from"), start, { onChange(AbsencePeriod.Range(LocalDateRange(it, end))) }, LocalDate.earliest..end)
        DateRow(l10n("settings.absences.period.to"), end, { onChange(AbsencePeriod.Range(LocalDateRange(start, it))) }, start..LocalDate.latest)
    }
}

/** The allowance rows shared by Settings and onboarding: per course, whether lectures are mandatory, an own allowance for lectures. */
@Composable
fun AbsenceAllowanceRows(settings: AbsenceSettings, update: ((AbsenceSettings) -> AbsenceSettings) -> Unit) {
    val lecture = LessonType.lecture
    val own = settings.typeAllowance(lecture)
    AllowanceStepper(l10n("absences.allowance.perCourse"), settings.defaultAllowance, { value -> update { it.copy(defaultAllowance = value) } })
    Toggle(l10n("absences.lectures.mandatory"), settings.isTracked(lecture), { on -> update { it.withTracked(on, lecture) } }, TallRow)
    if (settings.isTracked(lecture)) {
        Toggle(l10n("absences.lectures.differ"), own != null, { on -> update { it.withTypeAllowance(if (on) it.defaultAllowance ?: 2 else null, lecture) } }, TallRow)
        if (own != null) AllowanceStepper(l10n("absences.allowance.lectures"), own, { value -> update { it.withTypeAllowance(value ?: 0, lecture) } }, allowsUnset = false)
    } else Text(l10n("absences.lectures.untracked"), font = Font.subheadline, color = Color.secondary)
}
