package sk.simondev.tabula.wear

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.logic.formatting.CatalogLookup
import sk.simondev.tabula.logic.formatting.TextFormats
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.widgets.NowNextDisplay
import sk.simondev.tabula.logic.widgets.NowNextPresenter
import sk.simondev.tabula.logic.widgets.WidgetPreviewSample
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import sk.simondev.tabula.logic.widgets.WidgetTimelinePlanner
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val now = Instant.parse("2026-10-13T10:00:00Z")
private val snapshot = WidgetPreviewSample.snapshot(now, ZoneOffset.UTC, Locale.UK) { it.substringAfterLast('.').replaceFirstChar(Char::uppercase) }

/** ICU lives on the device; times as H:mm are enough here. */
private object PlainFormats : TextFormats {
    override fun pattern(skeleton: String, locale: Locale) = "H:mm"
    override fun date(pattern: String, instant: Instant, zone: java.time.ZoneId, locale: Locale): String =
        DateTimeFormatter.ofPattern(pattern).withZone(zone).format(instant)
    override fun interval(skeleton: String, from: Instant, to: Instant, zone: java.time.ZoneId, locale: Locale) =
        date("H:mm", from, zone, locale) + "–" + date("H:mm", to, zone, locale)
    override fun weekdayNames(width: TimetableFormatter.WeekdayWidth, locale: Locale) = List(7) { "D$it" }
    override fun list(items: List<String>, locale: Locale) = items.joinToString()
    override fun number(value: Long, locale: Locale) = value.toString()
    override fun size(value: Double, unit: TextFormats.SizeUnit, maximumFractionDigits: Int, locale: Locale) = "$value $unit"
    override fun relative(value: Long, unit: ChronoUnit, locale: Locale) = "$value $unit"
}

private val lookup = CatalogLookup { key, arguments ->
    if (key == "widget.countdown.leftPhrase") "${(arguments.single() as sk.simondev.tabula.logic.formatting.CatalogArgument.Text).value} left" else key
}

private fun content(at: Instant, data: WidgetSnapshot? = snapshot, pro: Pair<String, String>? = null): ComplicationContent {
    val context = CalendarContext(ZoneOffset.UTC, Weekday.monday)
    val renderer = NowNextPresenter.renderer(data, context, lookup, PlainFormats)
    val entry = WidgetTimelinePlanner.plan(data, at, ZoneOffset.UTC).entries.first()
    return complicationContent(NowNextPresenter(renderer, context).display(entry), renderer, pro)
}

class ComplicationContentTests {
    @Test fun lessonCountsDownToItsEndWithARing() {
        val content = content(now)
        assertEquals(now.minusSeconds(900)..now.plusSeconds(1800), content.lesson)
        assertEquals("MAT", content.title)   // "Mathematics" has no short name
        assertEquals("^1 left", content.countdownTemplate)
        assertFalse(content.countsMinutes)   // under an hour: mm:ss
        assertTrue(content.longText.endsWith("12"))
        assertNull(content.minutesTemplate)
        assertTrue(content.after != null)   // the next lesson, for the tile's third line
    }

    @Test fun aLongLessonCountsWholeMinutes() {
        val day = snapshot.days.first()
        val long = day.lessons.first().copy(endTime = sk.simondev.tabula.core.calendar.LocalTime.of(12, 0)!!)
        val content = content(now, snapshot.copy(days = listOf(day.copy(lessons = listOf(long))) + snapshot.days.drop(1)))
        assertTrue(content.countsMinutes)
        assertEquals("widget.duration.min", content.minutesTemplate)   // the test catalog only echoes the key
    }

    @Test fun beforeALessonShowsItsStartTime() {
        val content = content(now.plusSeconds(35 * 60))   // between the two sample lessons
        assertNull(content.lesson)
        assertEquals("10:40", content.text)
    }

    @Test fun afterSchoolShowsASymbolWhenNothingFollows() {
        val content = content(now.plusSeconds(3 * 3600))
        assertNull(content.title)
        assertEquals("checkmark.circle", content.symbol)
    }

    @Test fun withoutASnapshotOrWithoutProItSaysSo() {
        assertEquals("calendar", content(now, data = null).symbol)
        assertEquals("Pro feature", content(now, pro = "Pro feature" to "Pro").longText)
    }

    @Test fun entriesHoldUntilTheNextPlannedOneAndTheLastStays() {
        val dates = WidgetTimelinePlanner.plan(snapshot, now, ZoneOffset.UTC).entries.map { it.date }
        val spans = validities(dates)
        assertEquals(dates, spans.map { it.first })
        assertEquals(dates.drop(1), spans.dropLast(1).map { it.second })
        assertEquals(now.plusSeconds(1800), spans.first().second)   // the lesson's end is the next update
        assertTrue(spans.last().second > dates.last().plus(300, ChronoUnit.DAYS))
    }
}

class TileLayoutTests {
    /** The builders validate what they are given; drawing and counting happen in the watch's renderer. */
    @Test fun everyStateBuildsATileAndOnlyALessonCounts() {
        fun lines(content: ComplicationContent): List<androidx.wear.protolayout.LayoutElementBuilders.Text> {
            val box = tileLayout(content, "sk.simondev.tabula") as androidx.wear.protolayout.LayoutElementBuilders.Box
            val column = box.contents.single() as androidx.wear.protolayout.LayoutElementBuilders.Column
            return column.contents.map { it as androidx.wear.protolayout.LayoutElementBuilders.Text }
        }
        val running = lines(content(now))
        assertEquals(3, running.size)   // countdown, "MAT · 12", the next lesson
        assertTrue(running.first().text?.dynamicValue != null)
        for (other in listOf(content(now.plusSeconds(35 * 60)), content(now.plusSeconds(3 * 3600)), content(now, data = null))) {
            assertTrue(lines(other).all { it.text?.dynamicValue == null })
        }
    }
}

class WatchCacheTests {
    private val bytes = WidgetSnapshotStore.encode(snapshot)

    @Test fun storesOnlyReadableChangedBytes(@TempDir directory: File) {
        assertNull(WatchCache.read(directory))
        assertFalse(WatchCache.store("{".toByteArray(), directory))
        assertFalse(WatchCache.store(null, directory))
        assertTrue(WatchCache.store(bytes, directory))
        assertFalse(WatchCache.store(bytes, directory))   // unchanged: nothing to redraw
        assertFalse(WatchCache.store("text".toByteArray(), directory))   // rubbish never replaces the cache
        assertEquals(snapshot.days.size, WatchCache.read(directory)?.days?.size)
    }

    @Test fun ofSeveralPhonesTheLatestSnapshotWins() {
        val later = WidgetSnapshotStore.encode(snapshot.copy(generatedAt = now.plusSeconds(60)))
        assertArrayEquals(later, WatchCache.newest(listOf("x".toByteArray(), later, bytes, null)))
        assertNull(WatchCache.newest(listOf(null)))
    }

    @Test fun serbianTextsAreLatin() {
        assertEquals("sr-Latn", WatchCache.language(snapshot.copy(languageCode = "sr")))
        assertEquals("sk", WatchCache.language(snapshot.copy(languageCode = "sk")))
        assertNull(WatchCache.language(null))
    }
}
