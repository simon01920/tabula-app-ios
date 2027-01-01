package sk.simondev.tabula

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.calendar.DateInterval
import sk.simondev.tabula.logic.network.readAtMost
import sk.simondev.tabula.logic.widgets.WidgetFamilyKind
import sk.simondev.tabula.reminders.DeliveryTiming
import sk.simondev.tabula.reminders.SilenceState
import sk.simondev.tabula.widgets.nextMinute
import sk.simondev.tabula.widgets.nextRedraw
import sk.simondev.tabula.widgets.widgetFamily
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.ZoneId

/** The few decisions that exist only on Android; everything else is tested in `:logic` and `:core`. */
class PlatformDecisionsTests {
    private val zone = ZoneId.of("Europe/Bratislava")
    private fun at(text: String) = Instant.parse(text)
    private val due = at("2026-10-13T05:00:00Z")   // 07:00 local

    @Test fun aReminderDeliveredLateIsNeverStale() {
        fun timing(now: String, fire: Instant = due) = DeliveryTiming.of(fire, at(now), zone)
        assertEquals(DeliveryTiming.onTime, timing("2026-10-13T05:00:00Z"))
        assertEquals(DeliveryTiming.onTime, timing("2026-10-13T05:10:00Z"))
        assertEquals(DeliveryTiming.late, timing("2026-10-13T05:10:01Z"))        // the phone was off: no alarm in the lesson
        assertEquals(DeliveryTiming.late, timing("2026-10-13T21:59:59Z"))        // 23:59 local, still the same day
        assertEquals(DeliveryTiming.stale, timing("2026-10-13T22:00:00Z"))       // midnight: "due today" would be wrong
        assertEquals(DeliveryTiming.stale, DeliveryTiming.of(due, at("2026-10-13T05:10:01Z"), zone, isLesson = true))   // it runs already
        val lateEvening = at("2026-10-13T21:55:00Z")
        assertEquals(DeliveryTiming.onTime, timing("2026-10-13T22:01:00Z", lateEvening))
        assertEquals(DeliveryTiming.late, timing("2026-10-13T22:50:00Z", lateEvening))
        assertEquals(DeliveryTiming.stale, timing("2026-10-13T23:00:00Z", lateEvening))
    }

    @Test fun redrawsAtTheBoundaryAndEveryMinuteOfACountdown() {
        val now = at("2026-10-13T08:20:30Z")
        val end = at("2026-10-13T08:45:00Z")
        val reload = at("2026-10-13T14:00:00Z")
        assertEquals(end, nextRedraw(now, listOf(now, end), reload, null))
        assertEquals(at("2026-10-13T08:21:00Z"), nextRedraw(now, listOf(now, end), reload, end))
        assertEquals(end, nextRedraw(at("2026-10-13T08:44:10Z"), listOf(at("2026-10-13T08:44:10Z"), end), reload, end))
        assertEquals(reload, nextRedraw(now, listOf(now), reload, null))
        assertEquals(now.plusSeconds(1), nextRedraw(now, listOf(now), now, null))   // never a loop
        assertEquals(at("2026-10-13T08:21:00Z"), nextMinute(at("2026-10-13T08:20:00Z"), end))
        assertEquals(at("2026-10-13T08:21:00Z"), nextMinute(at("2026-10-13T08:20:00.000000744Z"), end))   // not a moment early: it would still say "25 min"
        assertEquals(end, nextMinute(at("2026-10-13T08:44:30Z"), end))
    }

    @Test fun thePhoneIsSilentExactlyDuringLessons() {
        val lessons = listOf(DateInterval(at("2026-10-13T06:00:00Z"), at("2026-10-13T07:35:00Z")), DateInterval(at("2026-10-13T07:45:00Z"), at("2026-10-13T08:30:00Z")))
        fun state(now: String) = SilenceState.at(at(now), lessons)
        assertEquals(SilenceState(false, lessons[0].start), state("2026-10-13T05:59:59.999Z"))
        assertEquals(SilenceState(true, lessons[0].end), state("2026-10-13T06:00:00Z"))
        assertEquals(SilenceState(true, lessons[0].end), state("2026-10-13T07:00:00Z"))   // the app starts in the middle of a lesson
        assertEquals(SilenceState(false, lessons[1].start), state("2026-10-13T07:35:00Z"))   // the end belongs to the break
        assertEquals(SilenceState(true, lessons[1].end), state("2026-10-13T08:00:00Z"))
        assertEquals(SilenceState(false, null), state("2026-10-13T08:30:00Z"))   // nothing planned any more: never on
        assertEquals(SilenceState(false, null), SilenceState.at(at("2026-10-13T07:00:00Z"), emptyList()))   // timetable deleted
    }

    @Test fun aDownloadStopsAtItsLimit() {
        val body = ByteArray(50_000) { it.toByte() }
        assertArrayEquals(body, ByteArrayInputStream(body).readAtMost(50_001))
        assertEquals(20_001, ByteArrayInputStream(body).readAtMost(20_001).size)
    }

    @Test fun everyIosSizeHasAWidgetSize() {
        fun family(w: Int, h: Int) = widgetFamily(DpSize(w.dp, h.dp))
        assertEquals(WidgetFamilyKind.systemSmall, family(170, 170))
        assertEquals(WidgetFamilyKind.systemMedium, family(364, 170))
        assertEquals(WidgetFamilyKind.systemLarge, family(364, 382))
        assertEquals(WidgetFamilyKind.accessoryCircular, family(76, 76))
        assertEquals(WidgetFamilyKind.accessoryRectangular, family(172, 76))
        assertEquals(WidgetFamilyKind.accessoryInline, family(257, 26))
    }
}
