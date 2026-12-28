package sk.simondev.tabula.logic.onboarding

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.editors.TimetableScope
import sk.simondev.tabula.logic.exams.StudySessions
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.deleteExam
import java.util.UUID

/**
 * The device-local record of the sample content onboarding created ("Just look around"), so the banner "This is sample data · Remove" can
 * remove exactly that content later. Never part of the synced database.
 */
data class SampleContentRecord(
    /** The sample timetable. */
    val timetableID: UUID,
    /** Its children at creation, to tell user additions apart. */
    val childIDs: Set<UUID>,
    /** The sample tasks (removed by ID). */
    val taskIDs: Set<UUID>,
    /** The sample exams (removed by ID). */
    val examIDs: Set<UUID>,
    /** Last-change stamp of every child, task and exam at creation, to tell user edits apart. */
    val stamps: Map<UUID, HLCTimestamp>,
) : JSONEncodable {
    override fun toJSON() = jsonObject(
        "timetableID" to timetableID.uuidString, "childIDs" to childIDs.map { it.uuidString }, "taskIDs" to taskIDs.map { it.uuidString },
        "examIDs" to examIDs.map { it.uuidString }, "stamps" to stamps.mapKeys { it.key.uuidString },
    )

    companion object : JSONDecodable<SampleContentRecord> {
        private fun uuid(text: String): UUID = parseUUID(text) ?: throw DecodingError("bad UUID $text")

        override fun fromJSON(json: JSONValue): SampleContentRecord {
            fun ids(key: String) = json.need(key, Decode.list(Decode.string)).mapTo(HashSet(), ::uuid)
            return SampleContentRecord(
                uuid(json.need("timetableID", Decode.string)), ids("childIDs"), ids("taskIDs"), ids("examIDs"),
                json.need("stamps", Decode.map(HLCTimestamp)).mapKeys { uuid(it.key) },
            )
        }
    }
}

/** Device-local onboarding state (not synced, not part of the database schema). The app keeps it in its preferences. */
interface OnboardingLocalStore {
    /** The sample content to offer for removal, if any. */
    fun loadSample(): SampleContentRecord?
    fun saveSample(record: SampleContentRecord?)
    /** The school type chosen before the user opened the system settings to change the app language (progress is kept). */
    fun loadPendingProfile(): UserProfile?
    fun savePendingProfile(profile: UserProfile?)

    companion object {
        /** Preference keys: the record as JSON, the profile as its raw value. */
        const val sampleKey = "tabula.onboarding.sample.v1"
        const val pendingProfileKey = "tabula.onboarding.pendingProfile.v1"
    }
}

/** In memory (seed runs, screenshots, tests). */
class InMemoryOnboardingLocalStore(@Volatile private var sample: SampleContentRecord? = null) : OnboardingLocalStore {
    @Volatile private var pendingProfile: UserProfile? = null

    override fun loadSample(): SampleContentRecord? = sample
    override fun saveSample(record: SampleContentRecord?) { sample = record }
    override fun loadPendingProfile(): UserProfile? = pendingProfile
    override fun savePendingProfile(profile: UserProfile?) { pendingProfile = profile }
}

/**
 * Planning for the sample content. "Remove" deletes the sample timetable with everything inside it (also what the user added there; the
 * confirmation names how much, see [RemovalImpact]) and the recorded sample tasks and exams. It never deletes other timetables, global
 * holidays, reminder rules, the settings, or tasks and exams the user created: those only lose their link to the sample.
 */
object SampleContent {
    /** What "Remove" affects (shown in the confirmation). */
    data class RemovalImpact(
        /** Children of the sample timetable the user added (lessons, subjects, changes …): removed with it. */
        val addedByUser: Int = 0,
        /** Sample children, tasks and exams the user edited since creation: removed with their edits. */
        val changedByUser: Int = 0,
        /** The user's own tasks and exams linked to the sample: kept, but they lose the link. */
        val unlinkedItems: Int = 0,
    ) {
        /** True when removing deletes nothing the user made or edited ("everything you created stays"). */
        val keepsAllUserWork: Boolean get() = addedByUser == 0 && changedByUser == 0
    }

    /** The record for the sample timetable right after onboarding created it: every live entity that belongs to it is sample content. */
    fun record(timetableID: EntityID<Timetable>, database: TabulaDatabase): SampleContentRecord {
        val scope = TimetableScope(timetableID, database)
        val tasks = database.tasks.filter { !it.isDeleted && scope.unlinked(it) != null }
        val exams = database.exams.filter { !it.isDeleted && scope.unlinked(it) != null }
        return SampleContentRecord(
            timetableID.uuid, uuids(scope.children), uuids(tasks), uuids(exams), stamps(scope.children + tasks + exams),
        )
    }

    /** True while the sample timetable is still live (else the record is stale and can be forgotten). */
    fun isActive(record: SampleContentRecord, database: TabulaDatabase): Boolean =
        database.timetables.any { it.id.uuid == record.timetableID && !it.isDeleted }

    /** What removing the sample affects. */
    fun impact(of: SampleContentRecord, database: TabulaDatabase): RemovalImpact {
        val scope = TimetableScope(EntityID(of.timetableID), database)
        val (sampleTasks, ownTasks) = database.tasks.filter { !it.isDeleted }.partition { it.id.uuid in of.taskIDs }
        val (sampleExams, ownExams) = database.exams.filter { !it.isDeleted }.partition { it.id.uuid in of.examIDs }
        // Open revision sessions of a sample exam go with it (`deleteExam`).
        val sessions = of.examIDs.flatMap { StudySessions.open(EntityID(it), database) }.map { it.id.uuid }.toSet() - of.taskIDs
        return RemovalImpact(
            addedByUser = (uuids(scope.children) - of.childIDs).size + sessions.size,
            changedByUser = stamps(scope.children + sampleTasks + sampleExams).count { (id, stamp) -> of.stamps[id].let { it != null && it != stamp } },
            unlinkedItems = ownTasks.count { it.id.uuid !in sessions && scope.unlinked(it) != null } + ownExams.count { scope.unlinked(it) != null },
        )
    }

    /**
     * Removes the sample timetable with its children and the sample tasks / exams in ONE batch; null when the sample timetable no longer
     * exists. When it was the last timetable, the app shows onboarding again, whose finish ADDS the new one.
     */
    fun removalMutation(record: SampleContentRecord, database: TabulaDatabase): DatabaseMutation? {
        if (!isActive(record, database)) return null
        val timetableID = EntityID<Timetable>(record.timetableID)
        val scope = TimetableScope(timetableID, database)
        val tasks = database.tasks.filter { !it.isDeleted }.mapNotNull { task ->
            if (task.id.uuid in record.taskIDs) DatabaseMutation.delete(task.id) else scope.unlinked(task)?.let { DatabaseMutation.upsert(it) }
        }
        val exams = database.exams.filter { !it.isDeleted }.mapNotNull { exam ->
            if (exam.id.uuid in record.examIDs) DatabaseMutation.deleteExam(exam.id) else scope.unlinked(exam)?.let { DatabaseMutation.upsert(it) }
        }
        return DatabaseMutation.batch(
            scope.children.map { DatabaseMutation.delete(it) } + tasks + exams + TimetableManagement.deletingTimetable(timetableID, database),
            label = "remove sample data",
        )
    }

    private fun uuids(entities: List<SyncEntity>): Set<UUID> = entities.mapTo(HashSet()) { it.id.uuid }
    private fun stamps(entities: List<SyncEntity>): Map<UUID, HLCTimestamp> = entities.associate { it.id.uuid to it.meta.updatedAt }
}
