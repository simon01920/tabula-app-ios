package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

/**
 * One schema migration step `sourceVersion → sourceVersion + 1`, operating on the raw JSON tree before typed decoding. The chain sets
 * the root `schemaVersion` after each step.
 */
class SchemaMigration(
    /** The version this step reads. */
    val sourceVersion: Int,
    val transform: (JSONValue) -> JSONValue,
)

/** Errors of [MigrationChain]. */
sealed class MigrationError(message: String) : Exception(message) {
    /** The root is not an object or has no integer `schemaVersion`. */
    class MissingSchemaVersion : MigrationError("missing schemaVersion")
    /** The data is newer than the chain's target (open read-only instead). */
    data class NewerThanTarget(val version: Int, val target: Int) : MigrationError("version $version is newer than $target")
    /** No step reads the version. */
    data class NoMigration(val fromVersion: Int) : MigrationError("no migration from $fromVersion")
    /** A step failed or did not return an object. */
    data class StepFailed(val fromVersion: Int, val detail: String) : MigrationError("migration from $fromVersion failed: $detail")
}

/** An ordered chain of migrations up to [targetVersion]. Version 1 is the first persisted schema, so [standard] has no steps. */
class MigrationChain(val targetVersion: Int, migrations: List<SchemaMigration>) {
    private val steps: Map<Int, SchemaMigration> = migrations.associateBy { it.sourceVersion }

    init {
        require(steps.size == migrations.size) { "duplicate migration" }
        require(steps.keys.all { it < targetVersion }) { "migration beyond target" }
    }

    /** True when a document of [version] can be brought to [targetVersion]. */
    fun canMigrate(from: Int): Boolean = from <= targetVersion && (from until targetVersion).all { it in steps }

    /** Applies the steps from the document's `schemaVersion` up to [targetVersion]. */
    fun migrate(root: JSONValue): JSONValue {
        val start = schemaVersion(root) ?: throw MigrationError.MissingSchemaVersion()
        if (start > targetVersion) throw MigrationError.NewerThanTarget(start, targetVersion)
        return (start until targetVersion).fold(root) { current, version ->
            val step = steps[version] ?: throw MigrationError.NoMigration(version)
            val next = try {
                step.transform(current)
            } catch (error: Exception) {
                throw MigrationError.StepFailed(version, error.toString())
            }
            if (next !is JSONValue.Object) throw MigrationError.StepFailed(version, "step did not return an object")
            JSONValue.Object(next.members + ("schemaVersion" to JSONValue.Integer(version + 1L)))
        }
    }

    companion object {
        /** The app's chain. */
        val standard = MigrationChain(TabulaDatabase.currentSchemaVersion, emptyList())

        /** The `schemaVersion` of a root object. */
        fun schemaVersion(of: JSONValue): Int? =
            (of["schemaVersion"] as? JSONValue.Integer)?.value?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
    }
}
