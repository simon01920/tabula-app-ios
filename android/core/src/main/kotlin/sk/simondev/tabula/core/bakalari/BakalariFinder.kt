package sk.simondev.tabula.core.bakalari

import sk.simondev.tabula.core.imports.ICSExpansion
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.schoolsync.SchoolURL
import sk.simondev.tabula.core.support.*

/**
 * The vendor's public school finder (`sluzby.bakalari.cz/api/v1/municipality`): towns, then the schools of a town with the address of
 * each school's Bakaláři web. The app caches both answers; [search] filters the cache.
 */
object BakalariFinder {
    const val host = "sluzby.bakalari.cz"
    /** The whole town list is about 80 kB; a town's schools a few kB. */
    internal const val maxBytes = 2 * 1024 * 1024
    internal const val maxRows = 20_000

    data class Town(val name: String, val schoolCount: Long) : JSONEncodable {
        override fun toJSON() = jsonObject("name" to name, "schoolCount" to schoolCount)

        companion object : JSONDecodable<Town> {
            override fun fromJSON(json: JSONValue) = Town(json.need("name", Decode.string), json.need("schoolCount", Decode.long))
        }
    }

    data class School(
        /** The finder's ID of the school. */
        val id: String,
        val name: String,
        val town: String,
        /** `schoolUrl` as the finder gives it (may have a port and a folder); [school] checks it. */
        val address: String,
    ) : JSONEncodable {
        /** Throws [BakalariError]. */
        fun school(): BakalariSchool = BakalariSchool.of(address)

        override fun toJSON() = jsonObject("id" to id, "name" to name, "town" to town, "address" to address)

        companion object : JSONDecodable<School> {
            override fun fromJSON(json: JSONValue) = School(
                json.need("id", Decode.string), json.need("name", Decode.string), json.need("town", Decode.string), json.need("address", Decode.string),
            )
        }
    }

    /** Numbers as numbers ("2.A" before "10.A"); names equal in that ("1", "01") by their characters, so the order never changes. */
    internal val byName = Comparator<String> { a, b -> compareNumeric(a, b) }.thenByCanonical { it }

    /** True only for an https address on the finder's host, without user, port or fragment. */
    fun owns(url: String): Boolean {
        val parts = SchoolURL.parse(url) ?: return false
        return parts.isHttps && parts.host?.lowercase() == host && parts.port == null && !parts.hasUser && parts.fragment == null
    }

    private class RawSchool(val id: String?, val name: String?, val schoolUrl: String?)

    private val rawTown = JSONDecodable { it.opt("name", Decode.string) to it.opt("schoolCount", Decode.long) }
    private val rawSchool = JSONDecodable { RawSchool(it.opt("id", Decode.string), it.opt("name", Decode.string), it.opt("schoolUrl", Decode.string)) }
    private val rawTownSchools = JSONDecodable { it.opt("name", Decode.string) to it.opt("schools", Decode.list(rawSchool)) }

    /** The towns, by name. The nameless entry (schools without a town) cannot be asked for and is left out. Throws [BakalariError]. */
    fun towns(answer: ByteArray): List<Town> {
        val rows = decode(Decode.list(rawTown), answer)
        if (rows.size > maxRows) throw BakalariError.TooLarge
        return rows.mapNotNull { (rawName, count) ->
            val name = rawName?.let(ICSExpansion::cleanAsWritten).orEmpty()
            if (name.isEmpty()) null else Town(name, maxOf(count ?: 0, 0))
        }.sortedWith(compareBy(byName) { it.name })
    }

    /** The schools of the answer to `BakalariRequest.schools(inTown)`, by name; rows without a name or address are left out. Throws [BakalariError]. */
    fun schools(answer: ByteArray): List<School> {
        val (townName, rows) = decode(rawTownSchools, answer)
        if (rows == null) throw BakalariError.Unreadable
        if (rows.size > maxRows) throw BakalariError.TooLarge
        val town = townName?.let(ICSExpansion::cleanAsWritten).orEmpty()
        return rows.mapNotNull { row ->
            val name = row.name?.let(ICSExpansion::cleanAsWritten).orEmpty()
            val address = row.schoolUrl?.trimBlank().orEmpty()
            if (name.isEmpty() || address.isEmpty() || address.toByteArray().size > 300) null
            else School(ICSExpansion.cleanAsWritten(row.id.orEmpty()), name, town, address)
        }.sortedWith(compareBy(byName) { it.name })
    }

    /**
     * The items whose text contains every word of [query], ignoring case and diacritics ("plzen zs" finds "ZŠ Plzeň"); texts that start
     * with the first word come first. An empty query keeps everything.
     */
    fun <Item> search(query: String, items: List<Item>, text: (Item) -> String): List<Item> {
        val words = ImportText.fold(query).partsWhere(::isWhitespace)
        val first = words.firstOrNull() ?: return items
        val found = items.map { it to ImportText.fold(text(it)) }.filter { (_, folded) -> words.all { it in folded } }
        val (starting, containing) = found.partition { it.second.startsWith(first) }
        return (starting + containing).map { it.first }
    }

    private fun <T> decode(type: JSONDecodable<T>, answer: ByteArray): T {
        if (answer.size > maxBytes) throw BakalariError.TooLarge
        return try { TabulaJSON.decode(type, answer) } catch (_: DecodingError) { throw BakalariError.Unreadable }
    }
}
