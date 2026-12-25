package sk.simondev.tabula.logic.components

/**
 * Width rule of the week time-block view: it falls back to the alternative layout (the periods × days grid) when a day column or a lane of
 * overlapping lessons would be too narrow for a name.
 */
enum class TimeBlockFit {
    /** Draw the proportional blocks. */
    blocks,
    /** Show the alternative layout. */
    fallback;

    companion object {
        /** Narrowest day column (the grid's rule: one tap target per day). */
        const val minimumColumnWidth = GridMode.minimumColumnWidth
        /** Narrowest lane of overlapping lessons. */
        const val minimumLaneWidth = 24.0

        /** [maximumLaneCount]: the most crowded overlap. [availableWidth]: the view's width without its horizontal padding. */
        fun choose(columnCount: Int, maximumLaneCount: Int, availableWidth: Double, gutterWidth: Double): TimeBlockFit {
            if (columnCount <= 0) return blocks
            val column = (availableWidth - gutterWidth) / columnCount
            return if (column >= minimumColumnWidth && column / maxOf(1, maximumLaneCount) >= minimumLaneWidth) blocks else fallback
        }
    }
}
