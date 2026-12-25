package sk.simondev.tabula.core.calendar

import sk.simondev.tabula.core.support.Decode
import sk.simondev.tabula.core.support.JSONDecodable
import sk.simondev.tabula.core.support.JSONEncodable
import sk.simondev.tabula.core.support.JSONValue
import sk.simondev.tabula.core.support.jsonObject
import sk.simondev.tabula.core.support.need
import sk.simondev.tabula.core.support.unknownKind
import java.time.DateTimeException
import java.time.ZoneId

/**
 * How Tabula picks the time zone that wall-clock school times are interpreted in.
 * JSON: `{"kind":"followDevice"}` or `{"kind":"fixed","identifier":"Europe/Bratislava"}`. Closed union.
 */
sealed interface TimeZoneMode : JSONEncodable {
    /** Use the device's current zone (default): a lesson at 08:00 stays at 08:00 local time after travelling. */
    data object FollowDevice : TimeZoneMode
    /** Always use this IANA zone. */
    data class Fixed(val identifier: String) : TimeZoneMode

    /** The zone to use. An unknown identifier falls back to [deviceTimeZone] (validation reports it). */
    fun resolve(deviceTimeZone: ZoneId): ZoneId = when (this) {
        FollowDevice -> deviceTimeZone
        is Fixed -> timeZone(identifier) ?: deviceTimeZone
    }

    override fun toJSON() = when (this) {
        FollowDevice -> jsonObject("kind" to "followDevice")
        is Fixed -> jsonObject("kind" to "fixed", "identifier" to identifier)
    }

    companion object : JSONDecodable<TimeZoneMode> {
        override fun fromJSON(json: JSONValue): TimeZoneMode = when (val kind = json.need("kind", Decode.string)) {
            "followDevice" -> FollowDevice
            "fixed" -> Fixed(json.need("identifier", Decode.string))
            else -> unknownKind(kind, "TimeZoneMode")
        }
    }
}

/** The zone with [identifier], or null when it is unknown (Swift `TimeZone(identifier:)`; bare offsets are no identifiers). */
fun timeZone(identifier: String): ZoneId? {
    if (identifier == "Z" || identifier.startsWith('+') || identifier.startsWith('-')) return null
    return try {
        ZoneId.of(identifier)
    } catch (_: DateTimeException) {
        null
    }
}
