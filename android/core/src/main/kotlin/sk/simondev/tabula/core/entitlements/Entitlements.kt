package sk.simondev.tabula.core.entitlements

/** Features that the Free/Pro split can gate. The names are stable identifiers (logs only). */
enum class ProFeature {
    /** More than the free number of timetables. */
    unlimitedTimetables,
    /** Large widget family (small/medium stay free). */
    largeWidgets,
    lockScreenWidgets,
    /** Live Activity / Dynamic Island; on Android the ongoing lesson notification. */
    liveActivity,
    watchApp,
    loudAlarms,
    /** On-device AI timetable import. */
    aiImport,
    /** Image/PDF/CSV/XLSX/ICS exports. */
    exports,
    /** Wallpapers and palette packs beyond Classic. */
    themePacks,
    extraAttachmentCapacity,
    statistics,
}

/** Purchase tier. */
enum class Tier { free, pro }

/** Numeric limits that depend on the tier. Null from `limit(…)` means unlimited. */
enum class Limit {
    /** Maximum number of live timetables. */
    maxTimetables,
    /** Attachment storage quota in megabytes (10⁶ bytes). */
    attachmentQuotaMB,
}

/** The Free/Pro split as data, mirroring PRODUCT.md "Free vs Pro". The split is a human decision; change it only here. */
data class FeaturePolicy(
    /** Features available only on Pro. */
    val proFeatures: Set<ProFeature>,
    /** Limits per tier; a missing entry means unlimited. */
    val limits: Map<Tier, Map<Limit, Int>>,
) {
    fun isAllowed(feature: ProFeature, tier: Tier): Boolean = tier == Tier.pro || feature !in proFeatures

    /** The limit on [tier], or null for unlimited. */
    fun limit(limit: Limit, tier: Tier): Int? = limits[tier]?.get(limit)

    companion object {
        /** The shipping policy. Attachment quotas are placeholders pending a human decision. */
        val standard = FeaturePolicy(
            proFeatures = ProFeature.entries.toSet(),
            limits = mapOf(
                Tier.free to mapOf(Limit.maxTimetables to 1, Limit.attachmentQuotaMB to 100),
                Tier.pro to mapOf(Limit.attachmentQuotaMB to 2_000),
            ),
        )
    }
}

/** The app-wide entitlement query surface. Billing lives in the app; core only sees this interface. */
interface EntitlementsProvider {
    val tier: Tier
    fun isAllowed(feature: ProFeature): Boolean
    /** The numeric limit, or null for unlimited. */
    fun limit(limit: Limit): Int?
}

/** Entitlements computed from a tier and a [FeaturePolicy]. */
data class PolicyEntitlements(override val tier: Tier, val policy: FeaturePolicy = FeaturePolicy.standard) : EntitlementsProvider {
    override fun isAllowed(feature: ProFeature): Boolean = policy.isAllowed(feature, tier)
    override fun limit(limit: Limit): Int? = policy.limit(limit, tier)
}

/** Development entitlements: Pro, everything allowed, no limits. Never ship as the default provider. */
object AllAccessEntitlements : EntitlementsProvider {
    override val tier: Tier get() = Tier.pro
    override fun isAllowed(feature: ProFeature): Boolean = true
    override fun limit(limit: Limit): Int? = null
}
