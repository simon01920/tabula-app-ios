package sk.simondev.tabula.logic.sharing

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.expectThrows
import sk.simondev.tabula.core.failsWith
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.logic.EnglishCatalog
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.reminders.ReminderFixture
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.state.ActiveTimetable
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.time.Instant
import java.util.UUID

private val now = Instant.ofEpochSecond(1_793_000_000)
private val code = ShortCode.of("7KX2M9QH")!!
private val secondary = SampleScenarios.make(SeedKind.secondary).database!!
private val activeID = ActiveTimetable.resolve(secondary)!!.id
private val payload = ShareExport.makePayload(secondary, activeID, includeTasks = false).payload

class ShareInboundTests {
    @Test fun appLinkWithFragmentIsAnEnvelope() {
        ShareInbound.parseAppLink("tabula://import#1.abc-_9") shouldBe ShareInbound.Envelope("1.abc-_9")
        ShareInbound.parseAppLink("TABULA://Import#1.x") shouldBe ShareInbound.Envelope("1.x")
    }

    @Test fun appLinkWithCodeIsACode() {
        ShareInbound.parseAppLink("tabula://import?code=7KX2M9QH") shouldBe ShareInbound.Code(code)
    }

    @Test fun malformedAppLinksAreRefused() {
        for (text in listOf(
            "tabula://import", "tabula://import#", "tabula://import#1.a b", "tabula://import#1.a%20", "tabula://import?code=7kx2m9qh",
            "tabula://import?code=7KX2M9QH&x=1", "tabula://import?code=7KX2M9Q0", "tabula://import/#1.a", "tabula://open/today",
            "https://import#1.a", "tabula://importer#1.a", "tabula://import#1.a\n", "tabula://import#" + "A".repeat(ShareLimits.maxLinkBytes),
        )) expect(ShareInbound.parseAppLink(text) == null, text.take(60))
    }

    @Test fun pastedTextAcceptsLinksAndCodes() {
        ShareInbound.parsePasted(" https://tabula.simondev.app/t#1.abc\n") shouldBe ShareInbound.Envelope("1.abc")
        for (text in listOf("https://tabula.simondev.app/c/7KX2M9QH?utm=x", "tabula://import?code=7KX2M9QH", "7kx2-m9qh")) {
            ShareInbound.parsePasted(text) shouldBe ShareInbound.Code(code)
        }
    }

    @Test fun pastedGarbageSaysWhichKind() {
        for (text in listOf("https://example.com/t#1.abc", "tabula://import", "www.example.com/x")) {
            failsWith(ShareError.InvalidLink) { ShareInbound.parsePasted(text) }
        }
        for (text in listOf("HELLO", "")) failsWith(ShareError.InvalidShortCode) { ShareInbound.parsePasted(text) }
    }
}

class ShareCodeInputTests {
    @Test fun liveStates() {
        val cases = mapOf(
            "" to ShareCodeInput.Empty, "  - " to ShareCodeInput.Empty, "7kx" to ShareCodeInput.Incomplete(5),
            "7KX2-M9Q" to ShareCodeInput.Incomplete(1), "7kx2 m9qh" to ShareCodeInput.Complete(code),
            "7KX2\u2010M9QH" to ShareCodeInput.Complete(code), "7KX2M9QH2" to ShareCodeInput.TooLong,
        )
        for ((text, state) in cases) expect(ShareCodeInput.evaluate(text) == state, text)
    }

    @Test fun excludedCharactersAreFlaggedAtOnce() {
        for (text in listOf("0", "o", "1", "i", "l", "7KX!", "ž", "７", "ſ")) {
            expect(ShareCodeInput.evaluate(text) == ShareCodeInput.InvalidCharacter, text)
        }
    }

    @Test fun hints() {
        ShareCodeInput.Empty.messageKey shouldBe null
        ShareCodeInput.Incomplete(3).messageKey shouldBe "share.code.remaining"
        ShareCodeInput.InvalidCharacter.messageKey shouldBe "share.code.invalidCharacter"
        ShareCodeInput.TooLong.messageKey shouldBe "share.code.tooLong"
        EnglishCatalog.missing(
            listOf("share.code.remaining", "share.code.invalidCharacter", "share.code.tooLong") + ShareServiceProblem.entries.map { it.messageKey },
        ) shouldBe emptyList()
    }
}

class SharePlanTests {
    @Test fun secondaryFitsInline() {
        val plan = SharePlan.make(ShareCodec.encode(payload)) as SharePlan.Inline
        expect(plan.link.urlString().startsWith("https://tabula.simondev.app/t#1."))
        expect(plan.link.urlString().length <= SharePlan.qrByteCapacity)
    }

    @Test fun universityNeedsACodeAndHasNoQRFallback() {
        // 60 lessons with incompressible notes: well over the 2 KB inline budget.
        val extra = List(60) { payload.lessons[0].copy(notes = List(4) { UUID.randomUUID() }.joinToString(" ")) }
        val envelope = ShareCodec.encode(payload.copy(lessons = payload.lessons + extra))
        envelope.route shouldBe ShareRoute.shortCode
        SharePlan.make(envelope) shouldBe SharePlan.Upload(envelope.text)
        SharePlan.fallback(envelope.text) shouldBe null // ≈ 10 KB: no QR code holds it
    }

    @Test fun fallbackOnlyWhenTheLinkFitsAQRCode() {
        val fits = "1." + "A".repeat(2900) // link 2931 bytes
        SharePlan.fallback(fits) shouldBe ShareLink.Inline(fits)
        SharePlan.fallback("1." + "A".repeat(2950)) shouldBe null // link 2981 bytes
    }
}

class ShareServiceTests {
    private fun upload(status: Int, body: String = "") = ShareService.decodeUpload(status, body.toByteArray())
    private fun fetch(status: Int, body: String = "") = ShareService.decodeFetch(status, body.toByteArray())
    private fun problem(request: () -> Any) = expectThrows<ShareServiceException> { request() }.problem

    @Test fun urlsAndBody() {
        ShareService.uploadURL shouldBe "https://tabula.simondev.app/v1/share"
        ShareService.fetchURL(code) shouldBe "https://tabula.simondev.app/v1/share/7KX2M9QH"
        String(ShareService.uploadBody("1.ab")) shouldBe """{"payload":"1.ab","v":1}"""
    }

    @Test fun decodesResponses() {
        upload(201, """{"code":"7KX2M9QH","url":"https://x/c/7KX2M9QH","expiresAt":"2026-11-30T00:00:00Z"}""") shouldBe code
        fetch(200, """{"v":1,"payload":"1.ab"}""") shouldBe "1.ab"
        problem { upload(201, """{"code":"bad"}""") } shouldBe ShareServiceProblem.invalidResponse
        problem { upload(201, "<html>") } shouldBe ShareServiceProblem.invalidResponse
        problem { upload(429) } shouldBe ShareServiceProblem.rateLimited
        problem { upload(413) } shouldBe ShareServiceProblem.tooLarge
        problem { upload(503) } shouldBe ShareServiceProblem.unavailable
        problem { fetch(200, """{"v":2,"payload":"1.ab"}""") } shouldBe ShareServiceProblem.invalidResponse
        problem { fetch(200, """{"v":1,"payload":"${"A".repeat(ShareService.maxResponseBytes)}"}""") } shouldBe ShareServiceProblem.invalidResponse
        problem { fetch(404) } shouldBe ShareServiceProblem.notFound
    }
}

class ShareImportFlowTests {
    private fun apply(mutation: DatabaseMutation, to: TabulaDatabase) = mutation.apply(to, HybridLogicalClock(7u), now).database
    private fun hasNoErrors(database: TabulaDatabase) = database.validate().none { it.severity == ValidationIssue.Severity.error }

    @Test fun summaryShowsTheTimetable() {
        val summary = ShareImportSummary.of(payload, ReminderFixture.context)
        summary.name shouldBe payload.timetable.name
        summary.subjectNames.size shouldBe payload.subjects.size
        summary.lessonCount shouldBe payload.lessons.size
        summary.bellSchedules.size shouldBe payload.bellSchedules.size
        expect(summary.bellSchedules.all { it.periods.isNotEmpty() })
        summary.conflictCount shouldBe 0
    }

    @Test fun overlappingLessonsAreCounted() {
        val twin = payload.lessons[0].let { it.copy(subject = (it.subject + 1) % payload.subjects.size) }
        expect(ShareImportSummary.of(payload.copy(lessons = payload.lessons + twin), ReminderFixture.context).conflictCount >= 2)
    }

    @Test fun addKeepsEverythingAndActivatesTheNewTimetable() {
        val before = ActiveTimetable.ordered(secondary)
        val after = apply(DatabaseMutation.importShared(payload), secondary)
        val live = ActiveTimetable.ordered(after)
        live.size shouldBe before.size + 1
        live.map { it.id }.take(before.size) shouldBe before.map { it.id }
        after.settings.activeTimetableID shouldBe live.last().id
        expect(hasNoErrors(after))
    }

    @Test fun replaceDeletesOnlyTheReplacedTimetableAndKeepsItsPlace() {
        val old = ActiveTimetable.resolve(secondary)!!
        val after = apply(DatabaseMutation.importShared(payload, replacing = old.id), secondary)
        val live = ActiveTimetable.ordered(after)
        live.size shouldBe ActiveTimetable.ordered(secondary).size
        expect(after.timetables.first { it.id == old.id }.isDeleted)
        live.first { it.id == after.settings.activeTimetableID }.sortIndex shouldBe old.sortIndex
        after.tasks.count { !it.isDeleted } shouldBe secondary.tasks.count { !it.isDeleted }
    }

    @Test fun firstLaunchImportFinishesOnboarding() {
        val mutation = DatabaseMutation.importShared(payload, profile = UserProfile.university, startsFromScratch = true)
        expect(mutation.replacesDatabase)
        val after = apply(mutation, DatabaseMutation.emptyBase)
        after.settings.activeTimetableID shouldBe ActiveTimetable.ordered(after).single().id
        after.settings.onboardingCompletedAt shouldBe now
        after.settings.profile shouldBe UserProfile.university
        after.reminderRules.map { it.target } shouldBe ProfilePreset.of(UserProfile.university).reminderRules.map { it.target }
        expect(after.reminderRules.isNotEmpty() && hasNoErrors(after))
    }

    @Test fun importKeepsExistingReminderRules() {
        apply(DatabaseMutation.importShared(payload), secondary).reminderRules shouldBe secondary.reminderRules
    }

    @Test fun importAfterOnboardingNeverRestoresDeletedReminderRules() {
        expect(secondary.settings.onboardingCompletedAt != null)
        apply(DatabaseMutation.importShared(payload), secondary.copy(reminderRules = emptyList())).reminderRules shouldBe emptyList()
    }

    @Test fun replacingAVanishedTimetableFailsInsteadOfAdding() {
        val gone = newID<Timetable>()
        failsWith(MutationError.NotFound(EntityType.timetable, gone.uuid)) { apply(DatabaseMutation.importShared(payload, replacing = gone), secondary) }
    }
}
