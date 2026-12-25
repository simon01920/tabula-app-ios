package sk.simondev.tabula.logic.routing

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
import sk.simondev.tabula.logic.routing.RootPresentationPolicy.Request
import sk.simondev.tabula.logic.routing.RootPresentationPolicy.RootSheetState
import sk.simondev.tabula.logic.routing.RootPresentationPolicy.Screen
import sk.simondev.tabula.logic.routing.RootPresentationPolicy.Step

class RouteTableTests {
    @Test fun validIDs() {
        for (id in listOf("today", "timetable.week", "editor.lesson", "debug-platform", "onboarding.step2", "a.b-c")) expect(RouteTable.isValidID(id), id)
        for (id in listOf("", "Today", "timetable..week", ".today", "today.", "2fa", "time table", "tímetable", "a_b")) expect(!RouteTable.isValidID(id), id)
    }

    @Test fun resolution() {
        val table = RouteTable(listOf("today", "timetable.grid", "debug"))
        table.problems shouldBe emptyList()
        table.resolve(null) shouldBe RouteTable.Resolution.None
        table.resolve("timetable.grid") shouldBe RouteTable.Resolution.Matched("timetable.grid", 1)
        table.resolve("timetable.gird") shouldBe RouteTable.Resolution.Unknown("timetable.gird")
        RouteTable.summary(table.resolve("nope")) shouldBe "UNKNOWN \"nope\" → app shell"
    }

    @Test fun duplicatesAndInvalidIDsAreReported() {
        val table = RouteTable(listOf("today", "Today", "today", "settings", "today"))
        table.problems shouldBe listOf(RouteTable.Problem.InvalidID("Today", 1), RouteTable.Problem.Duplicate("today", listOf(2, 4)))
        table.resolve("today") shouldBe RouteTable.Resolution.Matched("today", 0) // the first registration wins
    }
}

class RootPresentationPolicyTests {
    private val policy = RootPresentationPolicy

    @Test fun presentsAtOnceWhenNothingIsOnScreen() = Request.entries.forEach {
        policy.step(it, Screen(false), 0.0) shouldBe Step.present
        // A stale unsaved-work entry must not block when nothing is presented.
        policy.step(it, Screen(false, hasUnsavedWork = true), 0.0) shouldBe Step.present
    }

    @Test fun deepLinkClosesCleanSheetsOnceThenWaits() {
        policy.step(Request.deepLink, Screen(true), 1.0) shouldBe Step.dismissSheets
        policy.step(Request.deepLink, Screen(true, dismissRequested = true), 1.0) shouldBe Step.wait
        // The shell's own sheet only: replaced at once.
        policy.step(Request.deepLink, Screen(true, RootSheetState.Shown), 1.0) shouldBe Step.present
    }

    @Test fun unsavedWorkIsNeverClosed() {
        val dirty = Screen(true, hasUnsavedWork = true)
        policy.step(Request.deepLink, dirty, 1.0) shouldBe Step.wait
        policy.step(Request.permissionOffer, dirty, 1.0) shouldBe Step.wait
        policy.step(Request.deepLink, dirty.copy(rootSheet = RootSheetState.Shown), 1.0) shouldBe Step.wait
    }

    @Test fun permissionOfferNeverClosesAnything() {
        policy.step(Request.permissionOffer, Screen(true), 1.0) shouldBe Step.wait
        policy.step(Request.permissionOffer, Screen(true, RootSheetState.Shown), 1.0) shouldBe Step.wait
    }

    @Test fun permissionOfferNeverOverwritesARootSheetThatIsSetButNotShownYet() {
        val linkOnItsWay = Screen(false, RootSheetState.Pending(0.1))
        policy.step(Request.permissionOffer, linkOnItsWay, 1.0) shouldBe Step.wait
        policy.step(Request.permissionOffer, Screen(false, RootSheetState.Shown), 1.0) shouldBe Step.wait
        policy.step(Request.deepLink, linkOnItsWay, 1.0) shouldBe Step.wait
        policy.step(Request.permissionOffer, Screen(false), 1.0) shouldBe Step.present
    }

    @Test fun aRootSheetThatNeverAppearedIsClearedSoTheLinkIsRetried() {
        val stale = RootSheetState.Pending(policy.appearTimeout + 0.5)
        policy.rootSheetStep(stale) shouldBe Step.clearStaleRootSheet
        policy.rootSheetStep(RootSheetState.Pending(policy.appearTimeout)) shouldBe Step.wait
        policy.rootSheetStep(RootSheetState.Pending(Double.POSITIVE_INFINITY)) shouldBe Step.clearStaleRootSheet
        policy.rootSheetStep(RootSheetState.None) shouldBe null
        policy.rootSheetStep(RootSheetState.Shown) shouldBe null
        // A link over an open tab sheet with a stale root sheet: clear it first, then the tab sheet is asked to close.
        val overTabSheet = Screen(true, stale)
        policy.step(Request.deepLink, overTabSheet, 1.0) shouldBe Step.clearStaleRootSheet
        policy.step(Request.permissionOffer, overTabSheet, 1.0) shouldBe Step.clearStaleRootSheet
        policy.step(Request.deepLink, Screen(true), 3.0) shouldBe Step.dismissSheets
        policy.step(Request.deepLink, Screen(false), 3.0) shouldBe Step.present
        policy.step(Request.deepLink, Screen(true, RootSheetState.Pending(0.2)), 1.0) shouldBe Step.wait
        // Expiry still wins (a retried link keeps its original request time).
        policy.step(Request.deepLink, overTabSheet, policy.maxAge + 1) shouldBe Step.expire
    }

    @Test fun oldRequestsExpire() {
        for (request in Request.entries) {
            policy.step(request, Screen(false), policy.maxAge + 1) shouldBe Step.expire
            policy.step(request, Screen(true, hasUnsavedWork = true), policy.maxAge + 1) shouldBe Step.expire
        }
        policy.step(Request.deepLink, Screen(false), policy.maxAge) shouldBe Step.present
    }
}
