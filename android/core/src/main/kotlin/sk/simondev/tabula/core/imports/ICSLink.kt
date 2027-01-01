package sk.simondev.tabula.core.imports

import sk.simondev.tabula.core.support.WebAddress
import sk.simondev.tabula.core.support.isSpaceOrNewline

/** Why pasted text is not a calendar link. */
sealed class ICSLinkProblem(val rawValue: String) : Exception(rawValue, null, false, false) {
    data object NotALink : ICSLinkProblem("notALink") { private fun readResolve(): Any = NotALink }
    /** A user name or password inside the address: it would be sent and kept in system logs. */
    data object HasLogin : ICSLinkProblem("hasLogin") { private fun readResolve(): Any = HasLogin }

    val l10nKey: String get() = "import.calendar.link.$rawValue"

    companion object {
        val allCases: List<ICSLinkProblem> get() = listOf(NotALink, HasLogin)
    }
}

/**
 * The address of a calendar feed. Such links are often private: never log one. A one-time import does not keep it; a link kept up to
 * date is stored only in the app's secret store (docs/specs/CALENDAR_LINKS.md §6).
 */
object ICSLink {
    /** The HTTPS address in pasted [text]; `webcal:`, `webcals:`, `http:` and a missing scheme become `https:`. Throws [ICSLinkProblem]. */
    fun url(text: String): String {
        val trimmed = text.trim { it in "<>\"'" || isSpaceOrNewline(it) }
        if (trimmed.isEmpty() || trimmed.toByteArray().size > 4096 || trimmed.any(::isSpaceOrNewline)) throw ICSLinkProblem.NotALink
        val scheme = if ("://" in trimmed) trimmed.substringBefore("://").lowercase() else null
        if (scheme != null && scheme !in listOf("https", "http", "webcal", "webcals")) throw ICSLinkProblem.NotALink
        val address = trimmed.substringAfter("://")
        val server = address.takeWhile { it !in "/?#" }
        if ('@' in server) throw ICSLinkProblem.HasLogin
        val url = WebAddress.normalized("https://" + server.removeSuffix(":80") + address.drop(server.length)) ?: throw ICSLinkProblem.NotALink
        val host = url.removePrefix("https://").takeWhile { it !in ":/?#" }
        if ('.' !in host || host.startsWith('.') || host.endsWith('.')) throw ICSLinkProblem.NotALink
        return url
    }
}
