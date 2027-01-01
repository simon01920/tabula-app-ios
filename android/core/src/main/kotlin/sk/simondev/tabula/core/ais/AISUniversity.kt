package sk.simondev.tabula.core.ais

import sk.simondev.tabula.core.sync.TabulaSHA256

// "AIS" is two unrelated products (docs/specs/SCHOOL_SYNC_AIS.md): AiS2 (made by UPJŠ Košice) and UIS (made by IS4U, Brno). The user
// picks a university, never a product. Neither has a public API: everything about them lives in this folder, so it can be repaired or
// removed alone. Facts come from open-source clients (named at each field) and from the public start pages; no signed-in answer has been
// seen by us, so decoders refuse what could change the data (header of AISDecoding.kt) and never write a guess.

/** The product a university runs. */
enum class AISProduct(
    /**
     * The cookie that carries the session. Its presence alone does not prove a sign-in (AiS2 sets `JSESSIONID` before it): signed in = one
     * read request with it is not answered as a dead session (`AiS2.studiesRequest`, `UIS.homeRequest`).
     */
    val sessionCookie: String,
    /** Where the web view starts (the university's own page; Tabula never sees the password). */
    internal val signInPath: String,
) {
    /** AiS2: JSON under `/ais/rest/`, session cookie plus the `AISAuth` header. */
    ais2("JSESSIONID", "/ais/start.do"),
    /** UIS: pages under `/auth/`; the timetable page answers JSON with `format=json`. */
    uis("UISAuth", "/system/login.pl?lang=sk");

    /** `SchoolSnapshot.source`, part of every derived ID. */
    val source: String get() = name
}

/** A university with a known AiS2 or UIS address. */
@ConsistentCopyVisibility
data class AISUniversity internal constructor(
    /** Stable key ("uniba"), never shown. */
    val id: String,
    /** Official name, as the university writes it. */
    val name: String,
    val product: AISProduct,
    /** The only host requests go to. */
    val host: String,
    /** Other hosts the sign-in web view may show (single sign-on), never sent a request by Tabula. */
    val signInHosts: List<String> = emptyList(),
    /** False: the address is known but did not answer on 2026-12-31; listed, marked as not checked. */
    val isConfirmed: Boolean = true,
) {
    /** UIS page language (`lang=`). */
    internal val language: String get() = "sk"

    /** The page the sign-in web view opens. */
    val signInURL: String get() = "https://" + host + product.signInPath

    /**
     * `SchoolSnapshot.scope` for one person: the host plus 8 bytes (hex) of SHA-256 of "tabula.ais.person.v1|<host>|<person>", the person being
     * the AiS2 study ID or the UIS student number. Never the number itself (the scope is in the connection file and in every derived ID), and not
     * the AiS2 enrolment sheet, which is new every year and would make every ID new. Exactly as on iOS, so both apps derive the same IDs.
     */
    fun scope(person: String): String = "$host|person:" + TabulaSHA256.hexDigest("tabula.ais.person.v1|$host|$person".toByteArray()).take(16)

    companion object {
        /** Every known university (SCHOOL_SYNC_AIS.md §1, checked 2026-12-31 by opening each start page once). */
        val all: List<AISUniversity> = listOf(
            // AiS2. Comenius signs in through SAML at its own identity provider; the others use the AiS2 form.
            AISUniversity("uniba", "Univerzita Komenského v Bratislave", AISProduct.ais2, "ais2.uniba.sk", signInHosts = listOf("idp.uniba.sk")),
            AISUniversity("upjs", "Univerzita Pavla Jozefa Šafárika v Košiciach", AISProduct.ais2, "ais2.upjs.sk"),
            AISUniversity("umb", "Univerzita Mateja Bela v Banskej Bystrici", AISProduct.ais2, "ais2.umb.sk"),
            AISUniversity("euba", "Ekonomická univerzita v Bratislave", AISProduct.ais2, "ais2.euba.sk"),
            AISUniversity("ucm", "Univerzita sv. Cyrila a Metoda v Trnave", AISProduct.ais2, "ais2.ucm.sk"),
            AISUniversity("ukf", "Univerzita Konštantína Filozofa v Nitre", AISProduct.ais2, "ais2.ukf.sk"),
            AISUniversity("uvlf", "Univerzita veterinárskeho lekárstva a farmácie v Košiciach", AISProduct.ais2, "ais2.uvlf.sk"),
            AISUniversity("aku", "Akadémia umení v Banskej Bystrici", AISProduct.ais2, "ais2.aku.sk"),
            AISUniversity("ujs", "Univerzita J. Selyeho", AISProduct.ais2, "ais2.ujs.sk"),
            AISUniversity("vsvu", "Vysoká škola výtvarných umení v Bratislave", AISProduct.ais2, "ais2.vsvu.sk"),
            AISUniversity("tnuni", "Trenčianska univerzita Alexandra Dubčeka v Trenčíne", AISProduct.ais2, "ais2.tnuni.sk", isConfirmed = false),
            AISUniversity("ku", "Katolícka univerzita v Ružomberku", AISProduct.ais2, "ais2.ku.sk", isConfirmed = false),
            AISUniversity("vsmu", "Vysoká škola múzických umení v Bratislave", AISProduct.ais2, "ais2.vsmu.sk", isConfirmed = false),
            // UIS (IS4U). The same code serves the Czech UIS universities later.
            AISUniversity("stuba", "Slovenská technická univerzita v Bratislave", AISProduct.uis, "is.stuba.sk"),
            AISUniversity("uniag", "Slovenská poľnohospodárska univerzita v Nitre", AISProduct.uis, "is.uniag.sk"),
            AISUniversity("tuzvo", "Technická univerzita vo Zvolene", AISProduct.uis, "is.tuzvo.sk"),
            AISUniversity("paneurouni", "Paneurópska vysoká škola", AISProduct.uis, "is.paneurouni.com"),
        )

        /** A university that does not exist, for tests and the screenshots of debug builds (release builds do not contain one). */
        fun madeUp(id: String, name: String, product: AISProduct, host: String) = AISUniversity(id, name, product, host)

        /** The university with this [id]. */
        fun named(id: String): AISUniversity? = all.firstOrNull { it.id == id }
    }
}

/** Why talking to an AIS did not work. [l10nKey] is the catalog key of the message. */
sealed class AISError(val rawValue: String) : Exception(rawValue, null, false, false) {
    /** The address, an ID in it or a cookie value is not on the fixed read-only list; nothing was sent. */
    data object NotAllowed : AISError("notAllowed") { private fun readResolve(): Any = NotAllowed }
    /** The session is over: "Sign in again". Never answered by an automatic sign-in (accounts lock after 5 wrong passwords). */
    data object SessionExpired : AISError("sessionExpired") { private fun readResolve(): Any = SessionExpired }
    /** The system is down or asks to slow down (5xx, 429). */
    data object Unavailable : AISError("unavailable") { private fun readResolve(): Any = Unavailable }
    /**
     * The answer is not in a form Tabula knows. [fields] are names of fields (never their values) that were unknown, missing or had an
     * unknown value, e.g. `data[].pravidelnost`, for the user's report.
     */
    data class UnexpectedAnswer(val fields: List<String>) : AISError("unexpectedAnswer")
    /** Lessons run in odd or even weeks: the user must say which week is odd ([AISWeekAnchor]), again when the term changed. */
    data object WeekParityNeeded : AISError("weekParityNeeded") { private fun readResolve(): Any = WeekParityNeeded }
    /** The session belongs to another student (or another study) than the connection: nothing is read into it. */
    data object WrongPerson : AISError("wrongPerson") { private fun readResolve(): Any = WrongPerson }

    val l10nKey: String get() = "ais.error.$rawValue"
}
