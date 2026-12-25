package sk.simondev.tabula.logic.formatting

import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.logic.editors.SubjectDraft
import sk.simondev.tabula.logic.editors.TimetableDraft

/** Catalog keys the screens build at runtime from an enum value (key families). `DynamicL10nKeysTest` checks that each one exists. */
object DynamicL10nKeys {
    fun profile(value: UserProfile) = "settings.profile." + value.rawValue
    fun periodKind(value: PeriodKind) = "editor.bell.kind." + value.rawValue
    fun breakKind(value: BreakKind) = "editor.breaks.kind." + value.rawValue
    fun rotationKind(value: TimetableDraft.RotationKind) = "editor.rotation.kind." + value.name
    fun lessonField(value: LessonField) = "editor.field." + value.rawValue
    fun defaultView(value: TimetableViewKind) = "editor.view." + value.rawValue

    /** Spoken name of a suggested subject symbol; null for others (stored by an older version): the caller shows the raw name. */
    fun subjectSymbol(name: String): String? = if (name in SubjectDraft.symbolSuggestions) "editor.subject.symbol.name.$name" else null

    /** [base] + the profile's terminology suffix (selects between two complete catalog texts). */
    fun term(base: String, terminology: ProfilePreset.Terminology) = "$base.${terminology.name}"

    /** Bases passed to [term] by the onboarding screens. */
    internal val termBases = listOf("title", "length", "firstStart", "count", "longBreak", "preview.row").map { "onboarding.time.$it" }

    internal val allKeys: List<String>
        get() = UserProfile.knownValues.map(::profile) + PeriodKind.knownValues.map(::periodKind) + BreakKind.knownValues.map(::breakKind) +
            TimetableDraft.RotationKind.entries.map(::rotationKind) + LessonField.knownValues.map(::lessonField) +
            TimetableViewKind.knownValues.map(::defaultView) + SubjectDraft.symbolSuggestions.mapNotNull(::subjectSymbol) +
            termBases.flatMap { base -> ProfilePreset.Terminology.entries.map { term(base, it) } }
}
