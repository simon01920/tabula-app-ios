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
import sk.simondev.tabula.core.imports.ImportL10n
import sk.simondev.tabula.core.reminders.PackTonightDay
import sk.simondev.tabula.core.reminders.ReminderContentBuilder
import sk.simondev.tabula.core.reminders.ReminderL10n
import sk.simondev.tabula.core.schedule.ScheduleL10n
import sk.simondev.tabula.core.share.ShareError
import sk.simondev.tabula.core.share.ShareWarning

/** Keeps docs/specs/DOMAIN_MODEL.md in sync with the code it freezes. */
class DomainModelDocTests {
    private val doc = RepositoryFile.text("docs/specs/DOMAIN_MODEL.md")

    @Test fun everyL10nKeyIsListedInTheAppendix() {
        val appendix = doc.substring(doc.indexOf("## Appendix A").also { expect(it > 0) })
        val lists = listOf(
            CoreL10n.modelKeys, ScheduleL10n.allKeys, ReminderL10n.allKeys, ShareError.allL10nKeys, ShareWarning.allL10nKeys, ImportL10n.allKeys,
        )
        for (keys in lists) {
            expect(keys.isNotEmpty())
            keys.filter { "`$it`" !in appendix } shouldBe emptyList()
        }
        val all = CoreL10n.allKeys
        all shouldBe lists.flatten()
        all.toSet().size shouldBe all.size
        expect("Total: ${all.size} keys" in doc, "Appendix A total must be ${all.size}")
        listOf(ScheduleL10n.allKeys.size, ReminderL10n.allKeys.size, CoreL10n.shareKeys.size) shouldBe listOf(18, 43, 27)
    }

    @Test fun everyEntityTypeAndUnionKindIsDocumented() {
        for (type in EntityType.entries) expect("`${type.rawValue}`" in doc, type)
        for (kind in listOf(
            "cancelLesson", "modifyLesson", "addLesson", "cancelDay", "useBellSchedule", "followDay", "minutesBefore", "daysBefore", "afterMinutes",
            "nextMorning", "isoWeekParity", "referenceWeek", "weekCycle", "dayCycle", "bellSchedule", "freeForm", "period", "time", "always", "terms", "range",
            "weekday", "cycleDay", "dateTime", "followDevice", "fixed", "emoji", "systemImage", "key", "literal", "inherit", "custom",
        )) expect("\"$kind\"" in doc, kind)
        expect("schemaVersion" in doc)
        for (code in ValidationIssue.Code.entries) expect("| `$code` |" in doc, code)
    }
}

/** Every key core can emit has an English source entry in the shared String Catalog (the source of the Android strings). */
class StringCatalogTests {
    private val integerSpecifier = Regex("""%(?:\d+\$)?l{0,2}[dDiuU]""")
    private val anySpecifier = Regex("""%(?:\d+\$)?[-+ #0]*\d*(?:\.\d+)?(?:hh|h|ll|l|q|z|t|j)?[@dDiuUxXoOfeEgGcCsSp]""")
    private val strings = TabulaJSON.parse(RepositoryFile.file("Resources/Localizable.xcstrings").readBytes()).let {
        it["sourceLanguage"]?.stringValue shouldBe "en"
        (it["strings"] as JSONValue.Object).members
    }

    /** The English values of an entry: one for a plain unit, the plural forms (one, other) otherwise. */
    private fun englishValues(key: String): List<String>? {
        val english = strings[key]?.get("localizations")?.get("en")
        fun value(unit: JSONValue?) = unit?.get("stringUnit")?.get("value")?.stringValue
        value(english)?.let { return listOf(it) }
        val plural = english?.get("variations")?.get("plural")
        return listOf(value(plural?.get("one")) ?: return null, value(plural?.get("other")) ?: return null)
    }

    @Test fun everyCoreKeyHasAnEnglishSourceAndComment() {
        for (key in CoreL10n.allKeys) {
            val values = englishValues(key) ?: error("$key is missing from the catalog")
            expect(!strings[key]?.get("comment")?.stringValue.isNullOrEmpty(), "$key: translator comment missing")
            strings[key]?.get("extractionState")?.stringValue shouldBe "manual"
            expect(values.none { it.isEmpty() }, "$key: empty English value")
            // A count needs plural variations, and the counted argument must be the first specifier of each form.
            expect(values.any { integerSpecifier in it } == (values.size == 2), "$key: plural variations iff the text shows a count")
            if (values.size == 2) for (value in values) expect(integerSpecifier in anySpecifier.find(value)!!.value, "$key: $value")
        }
    }

    @Test fun atMostOneCountPerKeyAndNoInsertedNouns() {
        for (key in CoreL10n.allKeys) for (value in englishValues(key).orEmpty()) {
            expect(integerSpecifier.findAll(value).count() <= 1, "$key: more than one count in \"$value\"")
            if (key.startsWith("validation.") || key.startsWith("entityType.")) expect(anySpecifier !in value, "$key: must take no arguments")
        }
        for (code in ValidationIssue.Code.entries) {
            val issue = ValidationIssue(ValidationIssue.Severity.error, code, EntityType.task, SyncFixture.taskID(1).uuid)
            issue.message.args shouldBe emptyList()
        }
        // Pack-tonight bodies carry exactly one count (the item number).
        val day = PackTonightDay(date("2026-10-12"), time("08:00"), emptyList())
        for (fire in listOf("2026-10-12", "2026-10-11", "2026-10-08")) {
            ReminderContentBuilder.packTonight(day, fire = date(fire)).body.args.count { it is LocalizedArgument.Integer } shouldBe 1
        }
    }

    @Test fun phaseZeroProbeStringsAreKept() {
        for (key in listOf("probe.hello", "probe.lessons %lld", "probe.widget.name", "probe.intent.title")) expect(key in strings, key)
    }
}
