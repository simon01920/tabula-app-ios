package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.AbsenceCounter
import sk.simondev.tabula.core.schedule.AbsenceRecorder
import sk.simondev.tabula.core.schedule.GradeAverage
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.core.support.IDGenerator
import sk.simondev.tabula.core.support.SystemIDGenerator
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.logic.exams.StudySessions
import java.time.Instant
import java.util.UUID
import kotlin.reflect.KClass

/** Errors of [DatabaseMutation.apply]. */
sealed class MutationError(message: String) : Exception(message) {
    /** `delete` named an ID that is not in the database. */
    data class NotFound(val type: EntityType, val id: UUID) : MutationError("no $type $id")
    /** The stamper rejected the change (e.g. an ID mismatch). */
    data class StampingFailed(val detail: String) : MutationError(detail)
    /** `replaceDatabase` produced a database of another schema version. */
    data class UnsupportedSchemaVersion(val version: Int) : MutationError("schema version $version")
    /** `markAbsence` refused the occurrence (future, cancelled, not scheduled, lesson gone). */
    data class AbsenceRejected(val reason: AbsenceRecorder.Reason) : MutationError("absence rejected: $reason")
    /** `applySchoolSync` refused the school's answer (suspicious, or the timetable was deleted). */
    data class SchoolSync(val error: SchoolSyncError) : MutationError("school sync: ${error.rawValue}")
}

/** Returns the changed database; stamps with the clock it is given. */
internal typealias MutationStep = (TabulaDatabase, HybridLogicalClock, Instant) -> TabulaDatabase

/**
 * A change to the database, applied atomically by `AppModel.apply`. The only way UI code changes the database: applying stamps the
 * sync metadata through [MutationStamper] with the app's clock, so no screen can forget it.
 *
 * ```
 * model.apply(DatabaseMutation.upsert(editedLesson))             // create or edit any entity
 * model.apply(DatabaseMutation.delete(lesson.id))                // tombstone
 * model.apply(DatabaseMutation.settings { it.copy(hourCycle = HourCycle.h24) })
 * model.apply(DatabaseMutation.batch(listOf(upsert(subject), upsert(lesson)), label = "quick add"))
 * model.apply(DatabaseMutation.replaceDatabase("onboarding") { ids, clock, now ->
 *     OnboardingBuilder.makeInitialDatabase(answers, ids, clock, now) })
 * ```
 */
class DatabaseMutation internal constructor(
    /** What the change does, for logs and the debug screen ("upsert lesson", "onboarding"). */
    val label: String,
    /** True when the mutation replaces the whole database (onboarding, debug sample loading). */
    val replacesDatabase: Boolean = false,
    /** Issues the mutation brings along and may keep (a restored backup's own); only others can reject it. */
    val knownIssues: List<ValidationIssue> = emptyList(),
    internal val step: MutationStep,
) {
    /** The new database and the clock after stamping it. */
    data class Applied(val database: TabulaDatabase, val clock: HybridLogicalClock)

    /** Applies the mutation to [to]. Works on a copy of [clock], so nothing has changed when it throws a [MutationError]. */
    fun apply(to: TabulaDatabase, clock: HybridLogicalClock, now: Instant): Applied {
        val ticked = clock.copy()
        val database = try {
            step(to, ticked, now)
        } catch (error: MutationError) {
            throw error
        } catch (error: Exception) {
            throw MutationError.StampingFailed(error.toString())
        }
        return Applied(database, ticked)
    }

    companion object {
        /** Creates [entity] (unknown ID) or replaces the stored entity with the same ID (stamped field by field). */
        @Suppress("UNCHECKED_CAST")
        fun <E : SyncEntity> upsert(entity: E): DatabaseMutation {
            val collection = EntityCollection.of(entity::class as KClass<E>)
            return DatabaseMutation("upsert ${entity.entityType}") { database, clock, now ->
                val items = collection.get(database)
                val index = items.indexOfFirst { it.id == entity.id }
                val stamped = MutationStamper.stamp(items.getOrNull(index), entity, clock, now)
                collection.set(database, if (index < 0) items + stamped else items.replacing(index, stamped))
            }
        }

        /** Tombstones the entity with [id] (kept in the database with `meta.isDeleted`, as sync requires). */
        inline fun <reified E : SyncEntity> delete(id: EntityID<E>): DatabaseMutation = delete(E::class, id)

        /** Tombstones the stored version of [entity]. */
        @Suppress("UNCHECKED_CAST")
        internal fun delete(entity: SyncEntity): DatabaseMutation = delete(entity::class as KClass<SyncEntity>, entity.id as EntityID<SyncEntity>)

        fun <E : SyncEntity> delete(type: KClass<E>, id: EntityID<E>): DatabaseMutation {
            val collection = EntityCollection.of(type)
            val entityType = collection.type.entityType
            return DatabaseMutation("delete $entityType") { database, clock, now ->
                val items = collection.get(database)
                val index = items.indexOfFirst { it.id == id }
                if (index < 0) throw MutationError.NotFound(entityType, id.uuid)
                collection.set(database, items.replacing(index, MutationStamper.delete(items[index], clock, now)))
            }
        }

        /** Edits the settings singleton. */
        fun settings(edit: (AppSettings) -> AppSettings) = DatabaseMutation("settings") { database, clock, now ->
            database.copy(settings = MutationStamper.stamp(database.settings, edit(database.settings), clock, now))
        }

        /** Several mutations as one (all or nothing). */
        fun batch(mutations: List<DatabaseMutation>, label: String = "batch") = DatabaseMutation(
            label, replacesDatabase = mutations.any { it.replacesDatabase }, knownIssues = mutations.flatMap { it.knownIssues },
        ) { database, clock, now -> mutations.fold(database) { current, mutation -> mutation.step(current, clock, now) } }

        /**
         * Replaces the whole database with one built (and stamped) by [build]: onboarding or loading sample data. [build] must stamp
         * with the given clock.
         */
        fun replaceDatabase(label: String, build: (IDGenerator, HybridLogicalClock, Instant) -> TabulaDatabase) =
            DatabaseMutation(label, replacesDatabase = true) { _, clock, now ->
                val built = build(SystemIDGenerator(), clock, now)
                if (built.schemaVersion != TabulaDatabase.currentSchemaVersion) throw MutationError.UnsupportedSchemaVersion(built.schemaVersion)
                // The clock must stay ahead of everything in the new data (it may carry foreign timestamps).
                clock.receive(built.latestTimestamp, now)
                built
            }

        /**
         * Merges data fetched from the cloud: [SyncMerge], or the user's first-sync choice. Issues no timestamps for `merge` except one
         * case: absences and grades recorded on one device while another deleted their timetable (or the grade's subject) are tombstoned
         * here, and open revision sessions of a deleted or finished exam too, a one-time local delete that then syncs. The clock first learns everything in [remote], so later local edits sort after it. Replacing (it may start from
         * [emptyBase] on a device that has no store yet).
         */
        fun mergeRemote(remote: TabulaDatabase, choice: FirstSyncChoice = FirstSyncChoice.merge) =
            DatabaseMutation("sync $choice", replacesDatabase = true) { database, clock, now ->
                clock.receive(remote.latestTimestamp, now)
                val merged = CloudFirstSync.resolve(choice, database, remote, clock, now)
                (AbsenceCounter.orphanedRecordIDs(merged).map { delete(it) } + GradeAverage.orphanedRecordIDs(merged).map { delete(it) } +
                    StudySessions.obsoleteIDs(merged, now).map { delete(it) })
                    .fold(merged) { current, deletion -> deletion.step(current, clock, now) }
            }

        /** The database a replacing mutation starts from when nothing is stored yet (first launch). */
        val emptyBase: TabulaDatabase get() = TabulaDatabase(settings = AppSettings.untouchedDefaults)
    }
}

internal fun <T> List<T>.replacing(index: Int, item: T): List<T> = toMutableList().also { it[index] = item }
