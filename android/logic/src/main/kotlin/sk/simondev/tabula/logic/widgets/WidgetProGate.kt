package sk.simondev.tabula.logic.widgets

import sk.simondev.tabula.core.entitlements.FeaturePolicy
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.entitlements.Tier

/** Widget sizes as iOS names them (small 2×2, medium 4×2, large 4×4; the accessory ones are the Lock Screen's and the watch's). */
enum class WidgetFamilyKind {
    systemSmall, systemMedium, systemLarge, systemExtraLarge, accessoryCircular, accessoryRectangular, accessoryInline;

    val isLarge: Boolean get() = this == systemLarge || this == systemExtraLarge
}

/** Whether a family may show its content. */
sealed interface WidgetGateDecision {
    data object Allowed : WidgetGateDecision
    /** Show the Pro placeholder for [feature]. A gated family is never removed from the widget picker. */
    data class RequiresPro(val feature: ProFeature) : WidgetGateDecision
}

/** Free/Pro gate of widget families: small and medium are free; large and Lock Screen widgets are Pro. The tier comes from the snapshot. */
object WidgetProGate {
    /** The Pro feature a family needs, or null for free families. */
    fun feature(family: WidgetFamilyKind): ProFeature? = when (family) {
        WidgetFamilyKind.systemSmall, WidgetFamilyKind.systemMedium -> null
        WidgetFamilyKind.systemLarge, WidgetFamilyKind.systemExtraLarge -> ProFeature.largeWidgets
        else -> ProFeature.lockScreenWidgets
    }

    fun decision(family: WidgetFamilyKind, tier: Tier, policy: FeaturePolicy = FeaturePolicy.standard): WidgetGateDecision {
        val feature = feature(family)
        return if (feature == null || policy.isAllowed(feature, tier)) WidgetGateDecision.Allowed else WidgetGateDecision.RequiresPro(feature)
    }

    /** Without a snapshot the content is the "Open Tabula" view, which is never gated (it carries no Pro content). */
    fun decision(family: WidgetFamilyKind, snapshot: WidgetSnapshot?, policy: FeaturePolicy = FeaturePolicy.standard): WidgetGateDecision =
        if (snapshot == null) WidgetGateDecision.Allowed else decision(family, snapshot.tier, policy)
}
