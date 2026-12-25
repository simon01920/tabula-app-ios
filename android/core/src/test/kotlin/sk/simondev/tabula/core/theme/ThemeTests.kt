package sk.simondev.tabula.core.theme

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.utc
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import kotlin.math.abs

private fun hex(string: String) = ColorValue.of(string)!!

class ColorValueTests {
    @Test fun hexParsingAndFormatting() {
        ColorValue.of("#E53935") shouldBe ColorValue(0xE5, 0x39, 0x35)
        ColorValue.of("#e53935") shouldBe ColorValue(0xE5, 0x39, 0x35)
        ColorValue.of("#1E88E580") shouldBe ColorValue(0x1E, 0x88, 0xE5, 0x80)
        for (bad in listOf("E53935", "#E5393", "#E539355", "#GGGGGG", "#E53935FF0", "", "#", "#+1+1+1")) ColorValue.of(bad) shouldBe null
        ColorValue(1, 2, 3).hexString shouldBe "#010203"
        ColorValue(1, 2, 3, 0).hexString shouldBe "#01020300"
        hex("#123456FF").hexString shouldBe "#123456" // opaque alpha is implicit
        Fixture.json(hex("#abcdef")) shouldBe "\"#ABCDEF\""
        Fixture.roundTrip(ColorValue, hex("#1E88E580")) shouldBe hex("#1E88E580")
        expectThrows<DecodingError> { Fixture.decode(ColorValue, "\"red\"") }
        hex("#1E88E580").argb shouldBe 0x801E88E5.toInt()
    }

    @Test fun compositing() {
        ColorValue(0, 0, 0, 128).composited(over = ColorValue.white) shouldBe ColorValue(127, 127, 127)
        ColorValue.white.composited(over = ColorValue.black) shouldBe ColorValue.white
    }
}

class ContrastTests {
    @Test fun luminanceAndRatios() {
        ColorValue.white.relativeLuminance shouldBe 1.0
        ColorValue.black.relativeLuminance shouldBe 0.0
        expect(abs(Contrast.ratio(ColorValue.black, ColorValue.white) - 21) < 1e-9)
        Contrast.ratio(ColorValue.white, ColorValue.black) shouldBe Contrast.ratio(ColorValue.black, ColorValue.white)
        expect(abs(Contrast.ratio(hex("#777777"), ColorValue.white) - 4.48) < 0.01) // classic "just fails AA"
        expect(abs(Contrast.ratio(hex("#767676"), ColorValue.white) - 4.54) < 0.01) // classic "just passes AA"
        expect(Contrast.meetsAA(hex("#767676"), ColorValue.white))
        expect(!Contrast.meetsAA(hex("#777777"), ColorValue.white))
        expect(Contrast.meetsAA(hex("#777777"), ColorValue.white, Contrast.TextSize.large))
        expect(hex("#808080").contrastRatio(with = ColorValue.black) > 5)
    }

    @Test fun preferredTextColour() {
        hex("#FDD835").preferredTextColor shouldBe ColorValue.black
        hex("#3949AB").preferredTextColor shouldBe ColorValue.white
        ColorValue.white.preferredTextColor shouldBe ColorValue.black
        ColorValue.black.preferredTextColor shouldBe ColorValue.white
    }

    @Test fun blackOrWhiteAlwaysMeetsAAOnOpaqueColours() {
        val rng = TestRNG(11)
        val budget = FailureBudget()
        repeat(20_000) {
            val color = ColorValue(rng.nextInt(256), rng.nextInt(256), rng.nextInt(256))
            if (Contrast.ratio(color.preferredTextColor, color) < 4.5) budget.record("$color fails")
        }
        budget.verify()
    }

    @Test fun translucentForegroundIsCompositedFirst() {
        expect(Contrast.ratio(ColorValue(0, 0, 0, 26), ColorValue.white) < 1.5) // ~10 %
    }
}

class PalettePackTests {
    @Test fun everyPaletteColourHasLegibleText() {
        for (pack in PalettePack.all) for (color in pack.colors) {
            expect(Contrast.ratio(color.textColor, color.value) >= 4.5 && color.value.isOpaque, "${pack.id} ${color.id}")
        }
    }

    @Test fun packsAreWellFormed() {
        PalettePack.all.map { it.id } shouldBe PalettePackID.knownValues
        for (pack in PalettePack.all) {
            expect(pack.colors.size in 10..14, pack.id)
            pack.colors.map { it.id }.toSet().size shouldBe pack.colors.size
            pack.colors.map { it.value }.toSet().size shouldBe pack.colors.size
            pack.nameKey shouldBe "palette.${pack.id.rawValue}.name"
            expect(pack.colors.all { it.nameKey == "palette.${pack.id.rawValue}.color.${it.id}" })
        }
        expect(!PalettePack.classic.requiresPro)
        PalettePack.all.count { it.requiresPro } shouldBe 3
        PalettePack.pack(PalettePackID.ocean) shouldBe PalettePack.ocean
        PalettePack.pack(PalettePackID("neon")) shouldBe null
        PalettePack.classic.color("red")?.value shouldBe hex("#E53935")
        expect(PalettePack.pastel.colors.all { it.textColor == ColorValue.black })
    }
}
