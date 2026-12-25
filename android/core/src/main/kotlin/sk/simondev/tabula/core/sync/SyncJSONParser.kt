package sk.simondev.tabula.core.sync

import sk.simondev.tabula.core.support.*

/** Parses sync records: like `TabulaJSON.parse`, but the last duplicate key wins and trailing commas are refused (as on iOS). */
internal object SyncJSONParser {
    /** Throws [DecodingError]. */
    fun parse(data: ByteArray): JSONValue = TabulaJSON.parse(data, strict = true)
}
