package sk.simondev.tabula.core.entitlements

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.Fixture.utc
import sk.simondev.tabula.core.Fixture.zone
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.support.*

class EntitlementsTests {
    /** PRODUCT.md "Pro:" items → the features they map to. */
    private val proLineMapping =
        mapOf(
            "unlimited timetables" to listOf(ProFeature.unlimitedTimetables),
            "all widget sizes + Lock Screen + Live Activity" to
                listOf(ProFeature.largeWidgets, ProFeature.lockScreenWidgets, ProFeature.liveActivity),
            "Watch app" to listOf(ProFeature.watchApp),
            "loud alarm reminders" to listOf(ProFeature.loudAlarms),
            "AI import" to listOf(ProFeature.aiImport),
            "exports (image/PDF/CSV/XLSX/ICS)" to listOf(ProFeature.exports),
            "wallpapers/theme packs" to listOf(ProFeature.themePacks),
            "extra attachment capacity" to listOf(ProFeature.extraAttachmentCapacity),
            "statistics" to listOf(ProFeature.statistics),
        )

    /** The items of the PRODUCT.md line starting with [prefix], split on ", " outside parentheses. */
    private fun line(prefix: String): List<String> =
        RepositoryFile.text("docs/specs/PRODUCT.md").lines().first { it.startsWith(prefix) }.removePrefix(prefix).trim().removeSuffix(".")
            .split(Regex(""",(?![^(]*\))""")).map(String::trim)

    @Test fun proFeaturesMatchProductMdExactly() {
        val items = line("Pro:")
        items.toSet() shouldBe proLineMapping.keys
        val mapped = items.flatMap { proLineMapping.getValue(it) }.toSet()
        mapped shouldBe ProFeature.entries.toSet()
        FeaturePolicy.standard.proFeatures shouldBe mapped
    }

    @Test fun freeTierMatchesProductMd() {
        line("Free:") shouldBe listOf(
            "1 timetable", "grid/day/tile views", "tasks (subtasks, priorities)", "exams", "standard + Time Sensitive reminders",
            "small/medium widgets", "iCloud sync", "QR/code share and import",
        )
        val free = PolicyEntitlements(Tier.free)
        free.limit(Limit.maxTimetables) shouldBe 1
        expect(ProFeature.entries.none(free::isAllowed))
    }

    @Test fun tiersAndProviders() {
        val free = PolicyEntitlements(Tier.free)
        val pro = PolicyEntitlements(Tier.pro)
        expect(ProFeature.entries.all(pro::isAllowed))
        pro.limit(Limit.maxTimetables) shouldBe null
        expect(free.limit(Limit.attachmentQuotaMB) == 100 && pro.limit(Limit.attachmentQuotaMB) == 2_000)
        val all = AllAccessEntitlements
        expect(ProFeature.entries.all(all::isAllowed) && Limit.entries.all { all.limit(it) == null })
        listOf<EntitlementsProvider>(free, pro, all).map { it.tier } shouldBe listOf(Tier.free, Tier.pro, Tier.pro)
    }

    @Test fun customPolicyChangesTheSplitWithoutCodeChanges() {
        val generous = FeaturePolicy(setOf(ProFeature.aiImport), mapOf(Tier.free to mapOf(Limit.maxTimetables to 3)))
        val free = PolicyEntitlements(Tier.free, generous)
        expect(free.isAllowed(ProFeature.watchApp) && !free.isAllowed(ProFeature.aiImport))
        expect(free.limit(Limit.maxTimetables) == 3 && free.limit(Limit.attachmentQuotaMB) == null)
    }
}
