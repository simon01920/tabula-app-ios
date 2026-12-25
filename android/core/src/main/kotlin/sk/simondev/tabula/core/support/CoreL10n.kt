package sk.simondev.tabula.core.support

import sk.simondev.tabula.core.imports.ImportL10n
import sk.simondev.tabula.core.model.Conflict
import sk.simondev.tabula.core.model.EntityType
import sk.simondev.tabula.core.model.ValidationIssue
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.presets.SampleData
import sk.simondev.tabula.core.reminders.ReminderL10n
import sk.simondev.tabula.core.schedule.ScheduleL10n
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.share.ShareWarning
import sk.simondev.tabula.core.theme.PalettePack

/** Every String Catalog key core can emit, so that the catalog can be checked against the code. */
object CoreL10n {
    /** Model, validation, conflict, preset, palette and sample-data keys. */
    val modelKeys: List<String>
        get() = EntityType.entries.map { it.l10nKey } + ValidationIssue.Code.entries.map { it.l10nKey } +
            Conflict.Kind.entries.map { it.l10nKey } + ProfilePreset.Terminology.entries.map { it.l10nKey } +
            PalettePack.all.flatMap { pack -> listOf(pack.nameKey) + pack.colors.map { it.nameKey } } + SampleData.allKeys

    val shareKeys: List<String> get() = ShareError.allL10nKeys + ShareWarning.allL10nKeys

    /** Every key, in the order of DOMAIN_MODEL Appendix A: model, schedule, reminders, share, photo import. */
    val allKeys: List<String> get() = modelKeys + ScheduleL10n.allKeys + ReminderL10n.allKeys + shareKeys + ImportL10n.allKeys
}
