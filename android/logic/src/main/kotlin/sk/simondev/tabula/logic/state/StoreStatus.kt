package sk.simondev.tabula.logic.state

import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.sync.LoadReport
import sk.simondev.tabula.core.sync.RecoveryEvent
import sk.simondev.tabula.core.sync.RepositoryError

// What the persistence layer reports, turned into app state the UI can show. Every case has catalog keys (`store.*`).

/** A banner above the app shell. Never blocks the UI. [symbolName] is shown with the text (status is never colour-only). */
sealed class StoreBanner(name: String, val symbolName: String) {
    /** The database was missing or corrupt and the last good backup was loaded (recent changes may be lost). */
    data object RestoredFromBackup : StoreBanner("restored", "arrow.counterclockwise.circle")
    /** An interrupted save was discarded on launch (that change is lost). */
    data object DiscardedIncompleteWrite : StoreBanner("discardedWrite", "arrow.counterclockwise.circle")
    /** The data was written by a newer app version: shown, but every change is refused until the app updates. */
    data class ReadOnly(val fileSchemaVersion: Int) : StoreBanner("readOnly", "lock.circle")
    /** The last save failed; changes are kept in memory and saving is retried with the next change. */
    data object SaveFailed : StoreBanner("saveFailed", "exclamationmark.triangle")
    /** A change was refused because it would make the data invalid (nothing was changed). */
    data object ChangeRejected : StoreBanner("changeRejected", "exclamationmark.triangle")

    val titleKey: String = "store.banner.$name.title"
    val messageKey: String = "store.banner.$name.message"

    /** True when the user may dismiss it (read-only stays until the app is updated). */
    val isDismissible: Boolean get() = this !is ReadOnly
}

/**
 * A load failure that leaves nothing to show. The app must not offer onboarding here: onboarding would save over files that may still be
 * recoverable (or that a newer app version can read).
 */
sealed class StoreProblem(name: String) {
    /** Neither the database nor its backup can be read. The files are kept untouched for support. */
    data object Unrecoverable : StoreProblem("unrecoverable")
    /** Written by a newer app version this version cannot read at all. */
    data class NewerVersion(val fileSchemaVersion: Int) : StoreProblem("newerVersion")
    /** Any other failure (I/O, permissions). */
    data class Other(val detail: String) : StoreProblem("other")

    val titleKey: String = "store.problem.$name.title"
    val messageKey: String = "store.problem.$name.message"
}

/** Result of loading the store at launch. */
sealed interface StoreLoadOutcome {
    /** Data loaded; [banners] lists what to tell the user (in order); [isReadOnly] blocks every change. */
    data class Loaded(val database: TabulaDatabase, val banners: List<StoreBanner>, val isReadOnly: Boolean) : StoreLoadOutcome
    /** Nothing stored yet: first launch → onboarding. */
    data object Empty : StoreLoadOutcome
    /** Nothing can be shown. */
    data class Failed(val problem: StoreProblem) : StoreLoadOutcome

    companion object {
        /** Maps a successful load and its report (null for repositories without reports, e.g. in memory). */
        fun loaded(database: TabulaDatabase, report: LoadReport?): StoreLoadOutcome {
            if (report == null) return Loaded(database, emptyList(), isReadOnly = false)
            var banners: List<StoreBanner> = report.events.mapNotNull { event ->
                when (event) {
                    is RecoveryEvent.RestoredFromBackup -> StoreBanner.RestoredFromBackup
                    is RecoveryEvent.DiscardedIncompleteWrite -> StoreBanner.DiscardedIncompleteWrite
                    is RecoveryEvent.QuarantinedCorruptFile -> null // detail of the restore; one banner is enough
                }
            }.distinct()
            // Restoring already explains lost changes; the discarded write is then not worth a second banner.
            if (StoreBanner.RestoredFromBackup in banners) banners = banners - StoreBanner.DiscardedIncompleteWrite
            if (report.isReadOnly) banners = listOf(StoreBanner.ReadOnly(report.fileSchemaVersion)) + banners
            return Loaded(database, banners, report.isReadOnly)
        }

        /** Maps a load error. */
        fun failed(error: Exception): StoreLoadOutcome = when (error) {
            is RepositoryError.NotFound -> Empty
            is RepositoryError.Unrecoverable -> Failed(StoreProblem.Unrecoverable)
            is RepositoryError.NewerSchemaUnreadable -> Failed(StoreProblem.NewerVersion(error.fileSchemaVersion))
            is RepositoryError.ReadOnly -> Failed(StoreProblem.NewerVersion(error.fileSchemaVersion))
            else -> Failed(StoreProblem.Other(error.toString()))
        }
    }
}
