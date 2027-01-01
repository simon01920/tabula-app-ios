package sk.simondev.tabula.logic.schoolsync

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.edupage.EduPageSchool
import sk.simondev.tabula.core.support.trimBlank
import java.io.IOException
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Schools whose EduPage runs under their own domain (SCHOOL_SYNC §3a): the pupil types the school's website ("myschool.sk",
 * "www.myschool.sk/timetable"), and the EduPage name is found from it. EduPage serves the timetable on `<name>.edupage.org` also for these
 * schools; only its home page redirects to the school's site.
 * 1. Guess: the label before the top-level domain (generic second levels such as `edu` skipped), then GET https://<label>.edupage.org/ without
 *    following: a redirect to the typed host (www ignored) confirms it.
 * 2. Else one GET of the typed site's home page (at most 3 redirects, https, only within the typed domain with or without www; a redirect to
 *    `<name>.edupage.org` names the school and is not followed): every `<name>.edupage.org` in it, EduPage's own service names skipped; each is
 *    confirmed like 1, or taken (marked as not confirmed) when it is the only one.
 *
 * Safety (the one exception to S2/S4, SCHOOL_SYNC §5a): only on the user's tap, https, GET, no cookies or session, 2 MB, 30 s in all, public host
 * names only (no IP address, localhost, .local, port or user); the page is only searched for that name and nothing is kept. A public name can still
 * point to a private address (RISKS #138). Session, password and every timetable request still go only to `<name>.edupage.org`.
 */
object EduPageSiteLookup {
    /** A school's own website as typed: its host in lower case. */
    data class Site internal constructor(val host: String) {
        /** The host without a leading "www.", for comparing with where EduPage redirects. */
        internal val bare: String get() = host.removePrefix("www.")
    }

    /** What was found. Several schools = the user chooses; none = ask the school or import a photo. */
    data class Found(
        val schools: List<EduPageSchool>,
        /** False: the only name on the page, which EduPage did not confirm (the row says so). */
        val isConfirmed: Boolean,
    )

    internal const val maxBytes = 2 * 1024 * 1024
    private const val maxRedirects = 3
    /** The page scan stops after this many `.edupage.org` (a hostile page cannot keep it busy). */
    private const val maxHits = 200
    private const val suffix = ".edupage.org"
    /** Second-level labels that are never a school's name (skola.edu.sk, school.co.uk …). */
    private val genericLabels = setOf("www", "edu", "gov", "ac", "co", "com", "org", "net", "sch", "school", "k12", "mil", "edupage")
    private val localDomains = setOf("local", "localhost", "internal", "lan", "arpa", "home", "test", "invalid")
    private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

    /**
     * What the field holds when it is not an EduPage name or address: a public website, or null (then the usual error).
     * shortcut: international (non-ASCII) host names are not looked up, the pupil is asked for the EduPage name; add IDN when a school needs it.
     */
    fun site(input: String): Site? {
        val text = input.trimBlank().lowercase(Locale.ROOT)
        val scheme = text.substringBefore("://", "https")
        val host = text.substringAfter("://").takeWhile { it !in "/?#" }.removeSuffix(".")
        return if (scheme in setOf("https", "http") && isPublicHost(host) && !isEduPage(host)) Site(host) else null
    }

    private fun isEduPage(host: String) = ".$host".endsWith(suffix)

    /** Letters, digits and hyphens in two or more labels, an alphabetic top-level domain (so never an IP address), not a local name. */
    private fun isPublicHost(host: String): Boolean {
        val labels = host.split('.')
        val domain = labels.last()
        return labels.size >= 2 && host.length <= 253 && labels.all(label::matches) && domain.length >= 2 && domain.all { it in 'a'..'z' } && domain !in localDomains
    }

    private fun school(name: String): EduPageSchool? = try { EduPageSchool.of(name) } catch (_: EduPageError) { null }

    /** The EduPage names to try from the host alone, closest to the top-level domain first, at most two. */
    internal fun guesses(site: Site): List<EduPageSchool> =
        site.bare.split('.').dropLast(1).reversed().filter { it !in genericLabels }.mapNotNull(::school).take(2)

    /**
     * Every `<name>.edupage.org` in a page, in order, without service names and repeats; at most 10, from the first 200 hits. One linear pass over the
     * bytes (ASCII, case ignored).
     */
    internal suspend fun names(page: ByteArray): List<EduPageSchool> {
        val context = currentCoroutineContext()
        val size = minOf(page.size, maxBytes)
        fun at(index: Int): Char = page[index].toInt().toChar().let { if (it in 'A'..'Z') it + 32 else it }
        val found = LinkedHashSet<EduPageSchool>()
        var hits = 0
        var start = 0   // of the name the scan is in
        var index = 0
        while (index < size && found.size < 10 && hits < maxHits) {
            if (index % 65_536 == 0) context.ensureActive()
            val byte = at(index)
            if (byte in 'a'..'z' || byte in '0'..'9' || byte == '-') {
                index += 1
                continue
            }
            val isHit = byte == '.' && index + suffix.length <= size && suffix.indices.all { at(index + it) == suffix[it] }
            if (isHit) {
                hits += 1
                if (index - start in 1..63) String(page, start, index - start, Charsets.US_ASCII).lowercase(Locale.ROOT).takeIf(label::matches)?.let(::school)?.let(found::add)
            }
            index += if (isHit) suffix.length else 1
            start = index
        }
        return found.toList()
    }

    /**
     * Finds the school's EduPage name (on the user's tap). Throws [EduPageError.Unreachable] when the website cannot be read at all or [limit]
     * passes.
     */
    suspend fun find(site: Site, wire: EduPageWire, limit: Duration = 30.seconds): Found = withTimeoutOrNull(limit) { search(site, wire) } ?: throw EduPageError.Unreachable

    private suspend fun search(site: Site, wire: EduPageWire): Found {
        for (school in guesses(site)) if (isConfirmed(school, site, wire)) return Found(listOf(school), true)
        val named = names(homePage(site, wire))
        val confirmed = named.take(3).filter { isConfirmed(it, site, wire) }
        return if (confirmed.isEmpty() && named.size == 1) Found(named, false) else Found(confirmed, true)
    }

    /** True when EduPage's home page for a name redirects to the school's own site. */
    private suspend fun isConfirmed(school: EduPageSchool, site: Site, wire: EduPageWire): Boolean {
        val url = school.baseURL + "/"
        val answer = try { wire.send(EduPageWireRequest(url), maxBytes) } catch (_: IOException) { return false }
        return answer.status in 300..399 && redirectTarget(answer.location, url)?.host?.lowercase(Locale.ROOT)?.removePrefix("www.") == site.bare
    }

    /**
     * The site's home page: redirects followed only to https within the typed domain (with or without www), at most three. A redirect to
     * `<name>.edupage.org` is not followed: its host is what is searched (it names the school).
     */
    private suspend fun homePage(site: Site, wire: EduPageWire): ByteArray {
        val nothing = ByteArray(0)
        var url = "https://${site.host}/"
        repeat(maxRedirects + 1) {
            val answer = try { wire.send(EduPageWireRequest(url), maxBytes) } catch (_: IOException) { throw EduPageError.Unreachable }
            if (answer.status !in 300..399) return if (answer.status == 200) answer.body else nothing
            val next = redirectTarget(answer.location, url) ?: return nothing
            val host = next.rawAuthority?.lowercase(Locale.ROOT).orEmpty()   // with a user or a port it is no public host
            if (!next.scheme.equals("https", ignoreCase = true) || !isPublicHost(host)) return nothing
            if (isEduPage(host)) return host.toByteArray()
            if (host.removePrefix("www.") != site.bare) return nothing
            url = next.toString()
        }
        return nothing
    }
}
