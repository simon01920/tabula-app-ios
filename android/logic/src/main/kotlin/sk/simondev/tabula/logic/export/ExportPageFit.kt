package sk.simondev.tabula.logic.export

import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Sizing rules of the image and PDF export. The PNG scale drops so the bitmap stays within a pixel budget (stacked A4 pages at scale 3 would
 * need over 100 MB). The hour height of a time-block page is the available height ÷ the hours shown, never above the on-screen height.
 */
object ExportPageFit {
    /** Rasterisation scale of a PNG that fits the budget. */
    const val preferredImageScale = 3.0
    /** Largest PNG bitmap, in pixels: 12 MP ≈ 48 MB RGBA. */
    const val imagePixelBudget = 12_000_000.0
    /** Longest bitmap side. */
    const val maximumImageSide = 16_384.0
    /** Lowest scale the budget may force (text below 1x is unreadable); [maximumImageSide] still wins. */
    const val minimumImageScale = 1.0

    /**
     * The scale for a bitmap of [width] × [height] points: [preferred], lowered until it fits [pixelBudget] and the longer side fits
     * [maximumSide]; at least [minimumImageScale] unless the side limit needs less. Rounded down to 1/100 so the budget is never exceeded.
     */
    fun imageScale(
        width: Double, height: Double, preferred: Double = preferredImageScale, pixelBudget: Double = imagePixelBudget,
        maximumSide: Double = maximumImageSide,
    ): Double {
        if (width <= 0 || height <= 0) return preferred
        val byBudget = sqrt(pixelBudget / (width * height))
        val scale = minOf(maximumSide / maxOf(width, height), maxOf(minimumImageScale, minOf(preferred, byBudget)))
        return floor(scale * 100) / 100
    }

    /** Lowest hour height on a page, in points. Below it the last hours of a very long day are clipped. */
    const val minimumHourHeight = 20.0

    /** The hour height that fits [visibleMinutes] into [availableHeight]: [preferred] when the day already fits, never below [minimum]. */
    fun hourHeight(availableHeight: Double, visibleMinutes: Int, preferred: Double, minimum: Double = minimumHourHeight): Double =
        if (visibleMinutes <= 0) preferred else minOf(preferred, maxOf(minimum, maxOf(0.0, availableHeight) / (visibleMinutes / 60.0)))
}
