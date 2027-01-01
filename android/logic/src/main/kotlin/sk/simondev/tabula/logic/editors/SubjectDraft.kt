package sk.simondev.tabula.logic.editors

import java.math.BigDecimal
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.schedule.SubjectCredits
import sk.simondev.tabula.core.schedule.credits
import sk.simondev.tabula.core.schedule.withCredits
import sk.simondev.tabula.core.support.TextValue
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.core.theme.PalettePack
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.grades.GradeDraft
import sk.simondev.tabula.logic.theme.LessonTileStyle

/** The subject editor's state. Change it with `copy`. */
data class SubjectDraft(
    val isNew: Boolean,
    val name: String,
    val shortName: String,
    val colorChoice: ColorChoice,
    val symbolKind: SymbolKind,
    val emoji: String,
    /** iOS symbol name. */
    val systemImage: String,
    val defaultRoom: String,
    val defaultBuilding: String,
    val defaultTeacher: String,
    val notes: String,
    /** Credits as typed ("6", "7,5"); empty = none (STUDENT_TOOLS §7). */
    val creditsText: String,
    /** Only used while [creditsText] holds a number. */
    val creditsEarned: Boolean,
    internal val base: Subject,
) {
    /** How the colour was chosen. */
    sealed interface ColorChoice {
        /** A colour of a palette pack ([colorID] is `PaletteColor.id`). */
        data class Palette(val pack: PalettePackID, val colorID: String) : ColorChoice
        /** Any colour from the colour picker. */
        data class Custom(val value: ColorValue) : ColorChoice
    }

    /** Which kind of symbol the subject shows. */
    enum class SymbolKind { none, emoji, systemImage }

    /** A problem that blocks saving. */
    enum class Issue {
        noName,
        /** Credits that are no number from 0 to 60 (two decimals at most). */
        badCredits;

        /** Catalog key of the explanation. */
        val l10nKey: String get() = "editor.subject.issue.$name"
    }

    val subjectID: EntityID<Subject> get() = base.id
    val timetableID: EntityID<Timetable> get() = base.timetableID

    /** The chosen colour. */
    val color: ColorValue
        get() = when (colorChoice) {
            is ColorChoice.Custom -> colorChoice.value
            is ColorChoice.Palette -> PalettePack.pack(colorChoice.pack)?.color(colorChoice.colorID)?.value ?: base.color
        }

    /** The tile colours exactly as every lesson view draws them. */
    val tileStyle: LessonTileStyle get() = LessonTileStyle.of(color)
    val tileTextColor: ColorValue get() = tileStyle.foreground
    /** Contrast ratio between the tile text and the (opaque) tile colour. */
    val contrastRatio: Double get() = tileStyle.textContrast

    /**
     * True when even the best text colour is below AA. Black or white always reaches about 4.58:1 on an opaque colour, so this is a safety net;
     * the editor additionally tells when the tile blends into the page ([blendsIntoBackground]).
     */
    val hasLowContrast: Boolean get() = isLowContrast(contrastRatio)

    /** True when the tile is almost the page colour (it then gets an outline there). */
    fun blendsIntoBackground(isDark: Boolean): Boolean = tileStyle.needsOutline(isDark)

    /** The symbol to store. */
    val symbol: SubjectSymbol?
        get() = when (symbolKind) {
            SymbolKind.none -> null
            SymbolKind.emoji -> EditorText.firstCharacter(emoji)?.let(SubjectSymbol::Emoji)
            SymbolKind.systemImage -> EditorText.trimmedOrNil(systemImage)?.let(SubjectSymbol::SystemImage)
        }

    /** True once something is typed in the credits row (the "earned" switch shows then). */
    val hasCredits: Boolean get() = EditorText.trimmedOrNil(creditsText) != null

    /** The typed credits; null when empty or no valid number. */
    val credits: SubjectCredits? get() = SubjectCredits.of(GradeDraft.hundredths(creditsText), creditsEarned)

    val issues: List<Issue>
        get() = listOfNotNull(Issue.noName.takeIf { EditorText.trimmedOrNil(name) == null }, Issue.badCredits.takeIf { hasCredits && credits == null })
    val canSave: Boolean get() = issues.isEmpty()

    /** The subject to store. */
    fun makeSubject(): Subject? {
        val paletteName = (colorChoice as? ColorChoice.Palette)?.let { PalettePack.pack(it.pack)?.color(it.colorID)?.nameKey }
        return base.copy(
            name = EditorText.trimmedOrNil(name) ?: return null, shortName = EditorText.trimmedOrNil(shortName), color = color,
            colorName = when {
                paletteName != null -> TextValue.Key(paletteName)
                // Keep a name the user wrote earlier; the palette-name key no longer describes a custom colour.
                colorChoice is ColorChoice.Custom && base.colorName is TextValue.Key -> null
                else -> base.colorName
            },
            symbol = symbol, defaultRoom = EditorText.trimmedOrNil(defaultRoom), defaultBuilding = EditorText.trimmedOrNil(defaultBuilding),
            defaultTeacher = EditorText.trimmedOrNil(defaultTeacher), notes = EditorText.trimmedOrNil(notes),
        ).withCredits(credits)
    }

    /** The summary the tile preview shows. */
    val summary: SubjectSummary? get() = makeSubject()?.let(::SubjectSummary)

    companion object {
        /** WCAG AA for normal text; below this the tile preview shows a warning. */
        const val minimumContrast = 4.5

        /** Symbols offered by the symbol picker. */
        val symbolSuggestions = listOf(
            "book.fill", "function", "atom", "testtube.2", "globe.europe.africa.fill", "music.note", "paintpalette.fill", "figure.run",
            "laptopcomputer", "pencil", "theatermasks.fill", "leaf.fill", "building.columns.fill", "character.book.closed.fill", "flag.fill",
            "hammer.fill", "camera.fill", "heart.fill", "star.fill", "brain.head.profile",
        )

        fun isLowContrast(ratio: Double): Boolean = ratio < minimumContrast

        /** Edits [subject]; [formatter] writes the credits in the user's number format. */
        fun of(subject: Subject, formatter: TimetableFormatter? = null): SubjectDraft {
            val symbol = subject.symbol
            return SubjectDraft(
                isNew = false, name = subject.name, shortName = subject.shortName.orEmpty(), colorChoice = choice(subject.color),
                symbolKind = when (symbol) {
                    is SubjectSymbol.Emoji -> SymbolKind.emoji
                    is SubjectSymbol.SystemImage -> SymbolKind.systemImage
                    null -> SymbolKind.none
                },
                emoji = (symbol as? SubjectSymbol.Emoji)?.value.orEmpty(),
                systemImage = (symbol as? SubjectSymbol.SystemImage)?.value ?: symbolSuggestions[0],
                defaultRoom = subject.defaultRoom.orEmpty(), defaultBuilding = subject.defaultBuilding.orEmpty(),
                defaultTeacher = subject.defaultTeacher.orEmpty(), notes = subject.notes.orEmpty(),
                creditsText = subject.credits?.let { credits ->
                    formatter?.hundredths(credits.hundredths) ?: BigDecimal.valueOf(credits.hundredths.toLong(), 2).stripTrailingZeros().toPlainString()
                }.orEmpty(),
                creditsEarned = subject.credits?.earned == true, base = subject,
            )
        }

        /** A new subject in [timetable]; the colour is the first palette colour not yet used by another subject. */
        fun new(id: EntityID<Subject>, timetable: Timetable, pack: PalettePackID, usedColors: List<ColorValue>): SubjectDraft {
            val palette = PalettePack.pack(pack) ?: PalettePack.classic
            val first = palette.colors.firstOrNull { it.value !in usedColors } ?: palette.colors[0]
            return of(Subject(id, EditorEntities.placeholderMeta, timetable.id, name = "", color = first.value))
                .copy(isNew = true, colorChoice = ColorChoice.Palette(palette.id, first.id))
        }

        /** The palette entry with exactly [color], else a custom choice. */
        fun choice(color: ColorValue): ColorChoice = PalettePack.all.firstNotNullOfOrNull { pack ->
            pack.colors.firstOrNull { it.value == color }?.let { ColorChoice.Palette(pack.id, it.id) }
        } ?: ColorChoice.Custom(color)
    }
}
