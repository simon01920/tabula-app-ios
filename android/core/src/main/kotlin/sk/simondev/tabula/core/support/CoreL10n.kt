package sk.simondev.tabula.core.support

import sk.simondev.tabula.core.model.Conflict
import sk.simondev.tabula.core.model.EntityType
import sk.simondev.tabula.core.model.ValidationIssue
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.presets.SampleData
import sk.simondev.tabula.core.theme.PalettePack

/** Every String Catalog key core can emit, so that the catalog can be checked against the code. */
object CoreL10n {
    /** Model, validation, conflict, preset, palette and sample-data keys. */
    val modelKeys: List<String>
        get() = EntityType.entries.map { it.l10nKey } + ValidationIssue.Code.entries.map { it.l10nKey } +
            Conflict.Kind.entries.map { it.l10nKey } + ProfilePreset.Terminology.entries.map { it.l10nKey } +
            PalettePack.all.flatMap { pack -> listOf(pack.nameKey) + pack.colors.map { it.nameKey } } + SampleData.allKeys
}
