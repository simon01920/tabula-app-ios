package sk.simondev.tabula.core.share

import java.time.Instant
import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.*
import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.export.*
import sk.simondev.tabula.core.imports.*
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.reminders.*
import sk.simondev.tabula.core.schedule.*
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.theme.*

class ShareLinkTests {
    val code = ShortCode.of("7KX2M9QH")!!

    @Test fun buildsLinksForTheConfiguredDomain() {
        ShareConfiguration.defaultDomain shouldBe "tabula.simondev.app"
        ShareLink.Short(code).urlString() shouldBe "https://tabula.simondev.app/c/7KX2M9QH"
        ShareLink.Inline(envelope = "1.abc-_").urlString() shouldBe "https://tabula.simondev.app/t#1.abc-_"
        val custom = ShareConfiguration.of("Share.Example.ORG")!!
        custom.domain shouldBe "share.example.org"
        ShareLink.Short(code).urlString(configuration = custom) shouldBe "https://share.example.org/c/7KX2M9QH"
    }

    @Test fun endToEndInlineLink() {
        val envelope = ShareExport.encode(ShareFixture.secondary(), timetableID = ShareFixture.secondaryTimetableID,
                                              includeTasks = true).first
        val link = ShareLink.Inline(envelope = envelope.text)

        val parsed = ShareLink.parse(link.urlString())
        parsed shouldBe link
        val text = (parsed as ShareLink.Inline).envelope
        ShareImport.preview(text).timetableName shouldBe "3.A Gymnázium"
    }

    @Test fun parsesShortCodeLinks() {
        for (text in listOf(
        "https://tabula.simondev.app/c/7KX2M9QH",
        "HTTPS://TABULA.SIMONDEV.APP/c/7KX2M9QH",
        "  https://tabula.simondev.app/c/7KX2M9QH\n",
        "https://tabula.simondev.app/c/7KX2M9QH?utm_source=chatfbclid=x")) parsesShortCodeLinks(text)
    }

    private fun parsesShortCodeLinks(text: String) {
        ShareLink.parse(text) shouldBe ShareLink.Short(code)
    }

    @Test fun parsesInlineLinks() {
        ShareLink.parse("https://tabula.simondev.app/t#1.q1ZK") shouldBe ShareLink.Inline(envelope = "1.q1ZK")
        ShareLink.parse("https://tabula.simondev.app/t?ref=qr#2.AAAA") shouldBe ShareLink.Inline(envelope = "2.AAAA")
        val custom = ShareConfiguration.of("example.org")!!
        ShareLink.parse("https://example.org/c/7KX2M9QH", configuration = custom) shouldBe ShareLink.Short(code)
        failsWith(ShareError.InvalidLink) { ShareLink.parse("https://tabula.simondev.app/c/7KX2M9QH", configuration = custom) }
    }

    @Test fun rejectsHostileLinks() {
        for (text in listOf(
        "", "   ", "https://", "https:///c/7KX2M9QH", "tabula.simondev.app/c/7KX2M9QH",
        "http://tabula.simondev.app/c/7KX2M9QH", "ftp://tabula.simondev.app/c/7KX2M9QH", "javascript:alert(1)",
        "tabula://c/7KX2M9QH", "https:/tabula.simondev.app/c/7KX2M9QH", "https//tabula.simondev.app/c/7KX2M9QH",
        "https://evil.com/c/7KX2M9QH", "https://tabula.simondev.app.evil.com/c/7KX2M9QH", "https://eviltabula.simondev.app/c/7KX2M9QH",
        "https://evil.com#tabula.simondev.app/c/7KX2M9QH", "https://evil.com/https://tabula.simondev.app/c/7KX2M9QH",
        "https://tabula.simondev.app@evil.com/c/7KX2M9QH", "https://evil.com@tabula.simondev.app/c/7KX2M9QH",
        "https://user:pass@tabula.simondev.app/c/7KX2M9QH", "https://tabula.simondev.app:443/c/7KX2M9QH",
        "https://tabula.simondev.app./c/7KX2M9QH", "https://tabula.simondev.app\\@evil.com/c/7KX2M9QH",
        "https://tabulа.simondev.app/c/7KX2M9QH", // Cyrillic "а"
        "https://tabula%2Esimondev.app/c/7KX2M9QH", "https://[::1]/c/7KX2M9QH",
        "https://tabula.simondev.app/c/7kx2m9qh", "https://tabula.simondev.app/c/7KX2-M9QH", "https://tabula.simondev.app/c/7KX2M9Q",
        "https://tabula.simondev.app/c/7KX2M9QHX", "https://tabula.simondev.app/c/7KX2M9QH/", "https://tabula.simondev.app/c/7KX2M9QH/x",
        "https://tabula.simondev.app/c/7KX2M9QH#frag", "https://tabula.simondev.app/C/7KX2M9QH", "https://tabula.simondev.app//c/7KX2M9QH",
        "https://tabula.simondev.app/c/../t#1.AAAA", "https://tabula.simondev.app/c/%37KX2M9QH", "https://tabula.simondev.app/c/",
        "https://tabula.simondev.app/t", "https://tabula.simondev.app/t#", "https://tabula.simondev.app/t/#1.AAAA",
        "https://tabula.simondev.app/T#1.AAAA", "https://tabula.simondev.app/t#1.AA%41A", "https://tabula.simondev.app/t#1.AA AA",
        "https://tabula.simondev.app/t#1.AAAA#x", "https://tabula.simondev.app/t#1.AA=", "https://tabula.simondev.app/t#1.AA\u0000",
        "https://tabula.simondev.app/t#1.AAÄA", "https://tabula.simondev.app/x#1.AAAA", "https://tabula.simondev.app",
        "https://tabula.simondev.app/", "https://tabula.simondev.app/c/7KX2M9QH\u202E", "https://tabula.simondev.app/c/7KX2\u200BM9QH")) rejectsHostileLinks(text)
    }

    private fun rejectsHostileLinks(text: String) {
        failsWith(ShareError.InvalidLink) { ShareLink.parse(text) }
    }

    @Test fun rejectsOverlongLinks() {
        val body = "A".repeat(ShareLimits.maxLinkBytes)
        failsWith(ShareError.InvalidLink) { ShareLink.parse("https://tabula.simondev.app/t#1." + body) }
        val whitespace = " ".repeat(3 * ShareLimits.maxLinkBytes)
        failsWith(ShareError.InvalidLink) { ShareLink.parse(whitespace + "https://tabula.simondev.app/c/7KX2M9QH") }
        // The largest envelope the codec produces still parses.
        val maximal = "1." + "A".repeat(ShareLimits.maxEnvelopeBytes - 2)
        ShareLink.parse("https://tabula.simondev.app/t#" + maximal) shouldBe ShareLink.Inline(envelope = maximal)
    }

    @Test fun rejectsInvalidDomains() {
        for (domain in listOf("", "localhost", "tabula", "-tabula.sk", "tabula-.sk", "tab ula.sk", "tabula.sk/", "https://tabula.sk",
                      "tabula.sk:443", "tabula.sk.", ".tabula.sk", "tabula..sk", "user@tabula.sk", "tabulá.sk",
                      "a".repeat(64) + ".sk", "abcdefghi.".repeat(26) + "sk")) rejectsInvalidDomains(domain)
    }

    private fun rejectsInvalidDomains(domain: String) {
        ShareConfiguration.of(domain) shouldBe null
    }

    @Test fun fuzzedLinksNeverCrash() {
        val rng = TestRNG(seed = 0x11AA)
        val base = "https://tabula.simondev.app/c/7KX2M9QH?q=1#x"
        val pool = "htps:/#?.@%-_ABCXYZ0123456789tabula.simondev.app\\ \t\u007F"
        var accepted = 0
        repeat(2000) {
            val text = StringBuilder(base)
            repeat(1 + rng.below(4)) {
                val index = rng.below(text.length)
                when (rng.below(3)) {
                    0 -> text.setCharAt(index, pool[rng.below(pool.length)])
                    1 -> text.deleteCharAt(index)
                    else -> text.insert(index, pool[rng.below(pool.length)])
                }
            }
            val link = try { ShareLink.parse(text.toString()) } catch (_: ShareError) { return@repeat }
            accepted += 1
            // Whatever is accepted is one of the two shapes on the configured host.
            expect(link.urlString().startsWith("https://tabula.simondev.app/c/") || link.urlString().startsWith("https://tabula.simondev.app/t#"))
        }
        expect(accepted < 2000)
    }
}