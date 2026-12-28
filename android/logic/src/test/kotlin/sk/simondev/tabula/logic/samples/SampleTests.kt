package sk.simondev.tabula.logic.samples

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.Fixture.date
import sk.simondev.tabula.core.Fixture.time
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.*
import sk.simondev.tabula.core.theme.*
import sk.simondev.tabula.logic.*
import sk.simondev.tabula.logic.attachments.*
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.*
import sk.simondev.tabula.logic.formatting.*
import sk.simondev.tabula.logic.launch.*
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.logic.reminders.*
import sk.simondev.tabula.logic.routing.*
import sk.simondev.tabula.logic.samples.*
import sk.simondev.tabula.logic.settings.*
import sk.simondev.tabula.logic.state.*
import sk.simondev.tabula.logic.tasks.*
import sk.simondev.tabula.logic.theme.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

class SampleScenarioTests {
    /** The scenarios the golden tool wrote with the real Swift code. */
    @Test fun scenariosEqualTheSwiftDatabasesByteForByte() {
        val databases = mapOf(
            "elementary" to SampleScenarios.make(SeedKind.elementary).database, "secondary" to SampleScenarios.make(SeedKind.secondary).database,
            "university" to SampleScenarios.make(SeedKind.university).database, "preview" to SampleScenarios.make(SeedKind.preview).database,
            "secondary-en" to ScenarioLocalization.localized(SampleScenarios.secondary().database, "en"),
            "university-uk" to ScenarioLocalization.localized(SampleScenarios.university(), "uk"),
        )
        databases.keys shouldBe Golden.scenarios.toSet()
        for ((name, database) in databases) String(database!!.encoded()) shouldBe Golden.text("$name.database.json").trimEnd('\n')
    }

    @Test fun deterministicAndValid() {
        for (kind in SeedKind.entries) {
            val first = SampleScenarios.make(kind)
            val isPreview = kind == SeedKind.preview || kind == SeedKind.previewBlank
            first.referenceNow shouldBe Instant.ofEpochSecond(if (isPreview) 1_794_306_000 else 1_791_879_600)
            first.timeZone.id shouldBe if (isPreview) "Europe/London" else "Europe/Bratislava"
            val database = first.database ?: run { kind shouldBe SeedKind.empty; null } ?: continue
            String(SampleScenarios.make(kind).database!!.encoded()) shouldBe String(database.encoded())
            database.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
            expect(database.settings.onboardingCompletedAt != null && ActiveTimetable.resolve(database) != null, kind)
        }
    }

    @Test fun secondaryMatchesTheEngineDemoShape() {
        val scenario = SampleScenarios.secondary()
        val database = scenario.database
        listOf(database.subjects.size, database.lessons.size, database.overrides.size, database.tasks.size, database.exams.size) shouldBe
            listOf(12, 32, 4, 12, 3) // tasks: 8 and 4 revision sessions
        scenario.context shouldBe sampleContext
        // ISO week 42 = week B → Etická výchova in period 7.
        resolver(database).day(SampleScenarios.today).entries.map { it.subject.shortName } shouldBe listOf("MAT", "CHE", "SJL", "BIO", "NEJ", "GEO", "ETV")
    }

    @Test fun elementaryReferenceDayHasChangedLessons() {
        val resolver = resolver(SampleScenarios.elementary())
        val scheduled = ResolvedLesson.Status.scheduled
        resolver.day(SampleScenarios.today).entries.map { it.status } shouldBe
            listOf(scheduled, scheduled, scheduled, ResolvedLesson.Status.modified, ResolvedLesson.Status.cancelled)
        expect(resolver.nowAndNext(SampleScenarios.referenceNow).state is NowNext.State.InLesson)
    }

    @Test fun universityUsesFreeFormTimesAndBuildings() {
        val database = SampleScenarios.university()
        expect(database.bellSchedules.isEmpty() && database.subjects.all { it.defaultBuilding == "FIIT" })
        val nowNext = resolver(database).nowAndNext(SampleScenarios.referenceNow)
        nowNext.current?.subject?.shortName shouldBe "DBS"
        nowNext.next?.subject?.shortName shouldBe "PS"
    }

    @Test fun previewReferenceMomentIsMathsThenBiology() {
        val scenario = SampleScenarios.make(SeedKind.preview)
        val database = scenario.database!!
        val nowNext = resolver(database, CalendarContext(scenario.timeZone, Weekday.monday)).nowAndNext(scenario.referenceNow)
        nowNext.current?.subject?.name shouldBe "Mathematics"
        nowNext.next?.subject?.name shouldBe "Biology"
        val task = database.tasks.first { it.title == "Finish algebra exercises" }
        task.subjectID shouldBe database.subjects.first { it.name == "Mathematics" }.id
        task.subtasks.size shouldBe 2
        val quiz = database.exams.first { it.title == "Biology quiz" }
        scenario.today.days(to = quiz.date) shouldBe 3
        expect(quiz.reminderOverride != null)
    }

    @Test fun previewBlankIsEnglishWithTheSameBellGridAndNoContent() {
        val database = SampleScenarios.make(SeedKind.previewBlank).database!!
        expect(database.lessons.isEmpty() && database.subjects.isEmpty() && database.tasks.isEmpty() && database.exams.isEmpty())
        database.timetables[0].name shouldBe "Class 11B"
        database.bellSchedules[0].name shouldBe "Regular day"
        database.terms.map { it.name } shouldBe listOf("Autumn term 2026")
        fun grid(database: TabulaDatabase) = database.bellSchedules[0].periods.map { it.start to it.end }
        grid(database).size shouldBe 6
        grid(database) shouldBe grid(SampleScenarios.make(SeedKind.preview).database!!)
    }

    @Test fun blankHasATimetableButNoSubjects() {
        val database = SampleScenarios.blank()
        expect(database.timetables.size == 1 && database.subjects.isEmpty() && database.lessons.isEmpty())
    }
}

class DemoDataTests {
    /** Every `"yyyy-MM-dd"` string in the encoded database (instants encode as numbers). */
    private fun localDates(database: TabulaDatabase) =
        Regex("\"(\\d{4}-\\d{2}-\\d{2})\"").findAll(String(database.encoded())).map { date(it.groupValues[1]) }.toList()

    @Test fun roundsToTheNearestWeek() {
        val tuesday = SampleScenarios.today
        DemoData.weeks(tuesday, tuesday.adding(days = 3)) shouldBe 0
        DemoData.weeks(tuesday, tuesday.adding(days = 4)) shouldBe 1
        DemoData.weeks(tuesday, tuesday.adding(days = -4)) shouldBe -1
        DemoData.weeks(tuesday, date("2026-11-01")) shouldBe 3
    }

    @Test fun movesEveryStoredDate() {
        for (kind in listOf(SeedKind.elementary, SeedKind.secondary, SeedKind.university)) {
            val original = SampleScenarios.make(kind).database!!
            val now = Instant.ofEpochSecond(1_800_000_000)
            val demo = DemoData.database(kind, SampleScenarios.today.adding(days = 7 * 5 + 1), now)!!
            // Catches a date field the shift forgot. Sorted: an absence ID is derived from its date, so records may change order.
            val expected = localDates(original).map { it.adding(days = 35) }.sorted()
            expect(expected.isNotEmpty())
            localDates(demo).sorted() shouldBe expected
            demo.settings.onboardingCompletedAt shouldBe now
            demo.settings.activeTimetableID shouldBe ActiveTimetable.resolve(original)?.id
            demo.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
            // Completion instants move by the same days and keep their local time across the DST change.
            demo.tasks.map { it.completedAt } shouldBe
                original.tasks.map { it.completedAt?.atZone(SampleScenarios.timeZone)?.plusDays(35)?.toInstant() }
        }
    }
}

class ScenarioLocalizationTests {
    private val databases = listOf(SampleScenarios.blank(), SampleScenarios.elementary(), SampleScenarios.secondary().database, SampleScenarios.university())
    private val languages = listOf("sk") + ScenarioTranslations.tables.keys.sorted()

    @Test fun languageResolution() {
        val expected = mapOf(
            "sr-Latn" to "sr-Latn", "zh-Hans" to "zh-Hans", "sk" to "sk", "en-GB" to "en", "de_AT" to "de", "pt" to "en", null to "en",
        )
        expected.forEach { (tag, language) -> ScenarioLocalization.language(tag) shouldBe language }
        languages.toSet() shouldBe setOf("sk", "en", "cs", "pl", "hu", "ro", "de", "fr", "uk", "sr", "sr-Latn", "ja", "zh-Hans")
    }

    @Test fun slovakIsByteIdentical() = databases.forEach { String(ScenarioLocalization.localized(it, "sk").encoded()) shouldBe String(it.encoded()) }

    @Test fun serbianLatinIsTransliterated() {
        ScenarioTranslations.latin("Ђурић, Љиљана, Њива, Џеп, ШЧЖЋ") shouldBe "Đurić, Ljiljana, Njiva, Džep, ŠČŽĆ"
        expect(ScenarioTranslations.tables.getValue("sr-Latn").values.none { text -> text.any { it in 'Ѐ'..'ӿ' } })
    }

    /** Every lettered text of every scenario has a translation, only text changes, and the result stays valid. */
    @Test fun completeAndOnlyText() {
        for (language in languages) for (database in databases) {
            val table = ScenarioTranslations.tables[language].orEmpty()
            val missing = mutableListOf<String>()
            ScenarioLocalization.mapText(database) { text ->
                if (language != "sk" && text.any(Char::isLetter) && text !in table) missing += text
                text
            }
            expect(missing.isEmpty(), "$language: $missing")
            val localized = ScenarioLocalization.localized(database, language)
            ScenarioLocalization.mapText(localized) { "" } shouldBe ScenarioLocalization.mapText(database) { "" }
            // No Slovak text left anywhere (a translation may equal another Slovak key, e.g. "MAT").
            val json = String(localized.encoded())
            val leaked = table.keys.filter { it !in table.values && "\"$it\"" in json }
            expect(leaked.isEmpty(), "$language: $leaked")
            localized.validate().filter { it.severity == ValidationIssue.Severity.error } shouldBe emptyList()
            expect(localized.subjects.all { it.shortName.orEmpty().characterCount <= 4 }, language)
        }
    }
}
