package sk.simondev.tabula.logic.onboarding

import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.model.SyncEntity
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.withAbsenceSettings
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.state.DatabaseMutation
import java.time.Instant

/** True when the database holds no entity at all, not even tombstones (those must survive for sync). */
val TabulaDatabase.hasNoEntities: Boolean
    get() = timetables.isEmpty() && subjects.isEmpty() && bellSchedules.isEmpty() && lessons.isEmpty() && terms.isEmpty() && breaks.isEmpty() &&
        overrides.isEmpty() && tasks.isEmpty() && exams.isEmpty() && reminderRules.isEmpty()

/**
 * The mutation that finishes onboarding on top of [existing] (null = nothing stored yet), without ever destroying data: the shell shows
 * onboarding whenever there is no live timetable, which also happens to existing users (they deleted their last timetable).
 * - no entities at all (first launch) → replace the database;
 * - any entity, even only tombstones → ADD the new timetable and its children and update only the settings fields onboarding owns; tasks,
 *   exams and other timetables stay.
 */
fun OnboardingDraft.finishMutation(
    existing: TabulaDatabase?, names: OnboardingNames, localeFirstWeekday: Weekday, localize: (LocalizedText) -> String, now: Instant,
): DatabaseMutation {
    if (existing == null || existing.hasNoEntities) return DatabaseMutation.replaceDatabase("onboarding") { ids, clock, applied ->
        makeDatabase(names, localeFirstWeekday, localize, ids, clock, applied)
    }
    // Built into a scratch database with fresh IDs; the app's clock re-stamps the entities when the upserts are applied.
    val built = makeDatabase(names, localeFirstWeekday, localize, SystemIDGenerator(), HybridLogicalClock(0x0B0AuL), now)
    val append = TimetableManagement.appendIndex(existing)
    val timetable = built.timetables[0].copy(sortIndex = append.sortIndex)
    // Existing reminder rules are the user's; only a database without rules gets the presets.
    val rules = if (existing.reminderRules.any { !it.isDeleted }) emptyList() else built.reminderRules
    val entities: List<SyncEntity> =
        listOf(timetable) + built.bellSchedules + built.terms + built.subjects + built.lessons + built.tasks + built.exams + rules
    val settings = DatabaseMutation.settings { settings ->
        (absences?.let(settings::withAbsenceSettings) ?: settings)
            .copy(profile = built.settings.profile, onboardingCompletedAt = now, activeTimetableID = timetable.id)
    }
    return DatabaseMutation.batch(append.steps + entities.map { DatabaseMutation.upsert(it) } + settings, label = "onboarding (add)")
}
