package sk.simondev.tabula.logic.components

import kotlin.math.floor

/**
 * How much horizontal room a screen has (phones, foldables, tablets), decided from the available width, never from the device model or the
 * orientation. Lengths are in dp.
 * - `expanded`: a list column fits beside a detail column, so list + detail screens split. Needs regular width AND height: a landscape phone
 *   keeps its one-column layout.
 * - `medium`: one column with room to spare; long content is capped at a readable width.
 * - `compact`: every phone in portrait or landscape.
 */
enum class LayoutWidth {
    compact, medium, expanded;

    /** True when list + detail screens show both side by side. */
    val showsSplit: Boolean get() = this == expanded

    /** True when a side panel of `listColumn.ideal` fits beside [wideContentMinimum] of content. */
    fun fitsSidePanel(containerWidth: Double): Boolean = showsSplit && containerWidth >= wideContentMinimum + ListColumn.ideal

    /**
     * Extra leading and trailing inset that centres one column of at most [readableMaximum] in a container of [containerWidth]. Zero in
     * compact layouts and at accessibility text sizes (large text needs the width).
     */
    fun readableInset(containerWidth: Double, isAccessibilitySize: Boolean): Double =
        if (this == compact || isAccessibilitySize || containerWidth <= readableMaximum) 0.0 else floor((containerWidth - readableMaximum) / 2)

    /** The list column of a list + detail split. */
    object ListColumn {
        const val min = 320.0
        const val ideal = 360.0
        const val max = 440.0
    }

    companion object {
        /** List (320) + detail (380): below this two columns would truncate rows. */
        const val expandedMinimum = 700.0
        /** Below this a single column is phone-like; caps would only add margins. */
        const val mediumMinimum = 600.0
        /** Readable line length for one column of rows. */
        const val readableMaximum = 672.0
        /** Wide content that keeps a side panel beside it (the timetable grid beside a lesson's detail) needs this much. */
        const val wideContentMinimum = 600.0

        /**
         * [width]: available width without the leading / trailing safe area. The size classes are Android's window size classes: width at
         * least medium, height at least medium. [isAccessibilityText]: such sizes need the whole width for one column, so they never split.
         */
        fun of(width: Double, isHorizontallyRegular: Boolean, isVerticallyRegular: Boolean, isAccessibilityText: Boolean = false): LayoutWidth =
            when {
                !isHorizontallyRegular || !isVerticallyRegular || width < mediumMinimum -> compact
                width >= expandedMinimum && !isAccessibilityText -> expanded
                else -> medium
            }
    }
}
