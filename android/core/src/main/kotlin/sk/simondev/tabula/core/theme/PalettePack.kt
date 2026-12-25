package sk.simondev.tabula.core.theme

import sk.simondev.tabula.core.model.PalettePackID

/** A named colour of a palette pack. [nameKey] is the catalog key of the colour's accessibility name. */
data class PaletteColor(val id: String, val nameKey: String, val value: ColorValue) {
    /** Black or white, whichever is more legible on this colour (≥ 4.5:1 for every built-in colour). */
    val textColor: ColorValue get() = value.preferredTextColor
}

/** A palette pack: data only. Packs other than Classic require Pro (`ProFeature.themePacks`). */
class PalettePack private constructor(val id: PalettePackID, val requiresPro: Boolean, vararg colors: Pair<String, String>) {
    /** Catalog key of the pack name. */
    val nameKey: String = "palette.${id.rawValue}.name"
    /** About twelve colours in presentation order. */
    val colors: List<PaletteColor> = colors.map { (colorID, hex) ->
        PaletteColor(colorID, "palette.${id.rawValue}.color.$colorID", ColorValue.of(hex)!!)
    }

    /** The colour with [id], if present. */
    fun color(id: String): PaletteColor? = colors.firstOrNull { it.id == id }

    override fun toString(): String = "PalettePack(${id.rawValue})"

    companion object {
        /** Bright, distinct primaries (free). */
        val classic = PalettePack(
            PalettePackID.classic, false,
            "red" to "#E53935", "orange" to "#FB8C00", "yellow" to "#FDD835", "green" to "#43A047",
            "teal" to "#00897B", "cyan" to "#00ACC1", "blue" to "#1E88E5", "indigo" to "#3949AB",
            "purple" to "#8E24AA", "pink" to "#D81B60", "brown" to "#6D4C41", "gray" to "#757575",
        )

        /** Blues, teals and sand (Pro). */
        val ocean = PalettePack(
            PalettePackID.ocean, true,
            "abyss" to "#0B2545", "navy" to "#13315C", "harbor" to "#1B4965", "deepSea" to "#2A6F97",
            "lagoon" to "#168AAD", "teal" to "#0F9D9A", "seafoam" to "#52B69A", "aqua" to "#76C893",
            "sky" to "#61A5C2", "mist" to "#A9D6E5", "sand" to "#E9D8A6", "coral" to "#EE6C4D",
        )

        /** Warm reds, oranges and purples (Pro). */
        val sunset = PalettePack(
            PalettePackID.sunset, true,
            "crimson" to "#9B2226", "rust" to "#AE2012", "ember" to "#BB3E03", "tangerine" to "#CA6702",
            "amber" to "#EE9B00", "gold" to "#F4C430", "peach" to "#FFB4A2", "rose" to "#E5989B",
            "magenta" to "#B5179E", "plum" to "#7209B7", "violet" to "#560BAD", "dusk" to "#3A0CA3",
        )

        /** Soft light tints (Pro). Text on these is always black. */
        val pastel = PalettePack(
            PalettePackID.pastel, true,
            "pink" to "#FFADAD", "peach" to "#FFD6A5", "lemon" to "#FDFFB6", "mint" to "#CAFFBF",
            "aqua" to "#9BF6FF", "periwinkle" to "#A0C4FF", "lavender" to "#BDB2FF", "lilac" to "#FFC6FF",
            "sage" to "#B5E48C", "sky" to "#BDE0FE", "blush" to "#FFC8DD", "linen" to "#E9EDC9",
        )

        /** The built-in packs in presentation order. */
        val all: List<PalettePack> = listOf(classic, ocean, sunset, pastel)

        /** The built-in pack with [id], or null for unknown IDs. */
        fun pack(id: PalettePackID): PalettePack? = all.firstOrNull { it.id == id }
    }
}
