package sk.simondev.tabula.core.model

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.json
import sk.simondev.tabula.core.Fixture.roundTrip
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.sync.SyncFixture.at

/** `AppSettings.gridLayout` (optional, open vocabulary): stores written before it existed load with the default. */
class GridLayoutSettingTests {
    private fun with(style: GridLayoutStyle) = Fixture.fullDatabase().let { it.copy(settings = it.settings.copy(gridLayout = style)) }

    @Test fun oldStoresDecodeWithTheDefault() {
        val db = Fixture.fullDatabase()
        db.settings.gridLayout shouldBe null
        expect("gridLayout" !in String(db.encoded()), "unset, the key is not written")
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded.settings.gridLayout shouldBe null
        decoded.settings.effectiveGridLayout shouldBe GridLayoutStyle.daysAsRows
        AppSettings.untouchedDefaults.effectiveGridLayout shouldBe GridLayoutStyle.daysAsRows
    }

    @Test fun choiceRoundTrips() {
        val db = with(GridLayoutStyle.periodsAsRows)
        expect(""""gridLayout":"periodsAsRows"""" in String(db.encoded()))
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded.settings.effectiveGridLayout shouldBe GridLayoutStyle.periodsAsRows
        String(decoded.encoded()) shouldBe String(db.encoded())
        expect(db.validate().none { it.field == "gridLayout" })
    }

    @Test fun unknownValueIsKeptAndDrawnAsTheDefault() {
        val db = with(GridLayoutStyle("spiral"))
        val decoded = TabulaDatabase.decode(db.encoded())
        decoded.settings.gridLayout?.rawValue shouldBe "spiral"
        decoded.settings.effectiveGridLayout shouldBe GridLayoutStyle.daysAsRows
        val issue = db.validate().first { it.code == ValidationIssue.Code.unknownValue && it.field == "gridLayout" }
        expect(issue.severity == ValidationIssue.Severity.info && issue.value == "spiral")
    }

    /** An older build treats the key like any newer settings key: kept and written back. */
    @Test fun olderBuildsKeepTheKeyInARoundTrip() {
        val tree = SyncJSONPatch.set(
            with(GridLayoutStyle.periodsAsRows).toJSON(), listOf("settings", "gridLayoutNext"), JSONValue.Text("periodsAsRows"),
        )
        val older = TabulaDatabase.decode(TabulaJSON.encode(tree))
        older.unknownFields.fields(of = older.settings)?.fields?.get("gridLayoutNext") shouldBe JSONValue.Text("periodsAsRows")
        expect(""""gridLayoutNext":"periodsAsRows"""" in String(older.encoded()))
        expect("gridLayout" in EntityFieldCatalog.fieldKeys(EntityType.settings))
    }

    @Test fun choiceIsStampedAndMergesFieldByField() {
        val a = HybridLogicalClock(1u)
        val b = HybridLogicalClock(2u)
        val draft = AppSettings(meta = Fixture.meta())
        val onA = MutationStamper.stamp(null, draft, a, at(0))
        val onB = MutationStamper.stamp(null, draft, b, at(10))
        val editedA = MutationStamper.stamp(onA, onA.copy(gridLayout = GridLayoutStyle.periodsAsRows), a, at(20))
        editedA.meta.clock("gridLayout") shouldBe editedA.meta.updatedAt
        val editedB = MutationStamper.stamp(onB, onB.copy(appearance = Appearance.dark), b, at(30))
        val merged = SyncMerge.merge(TabulaDatabase(settings = editedB), TabulaDatabase(settings = editedA)).settings
        expect(merged.gridLayout == GridLayoutStyle.periodsAsRows && merged.appearance == Appearance.dark)
    }
}
