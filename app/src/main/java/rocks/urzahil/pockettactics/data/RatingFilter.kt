package rocks.urzahil.pockettactics.data

/** Rating filter values. [NO_MIN] and [NO_MAX] mean "no limit" at that end of the range. */
object RatingFilter {
    const val NO_MIN = 0
    const val NO_MAX = Int.MAX_VALUE
    const val STEP = 50

    /** Slider bounds used until the catalog holds puzzles. */
    val FALLBACK_BOUNDS = RatingBounds(400, 3000)

    /** How far from the user's rating "My level" serves puzzles, either way. */
    const val MATCH_WINDOW = 200

    /** Lower limit of "My level" for [userRating], rounded down to [STEP]. */
    fun matchMin(userRating: Int): Int =
        (Math.floorDiv(userRating - MATCH_WINDOW, STEP) * STEP).coerceAtLeast(NO_MIN)

    /** Upper limit of "My level" for [userRating], rounded up to [STEP]. */
    fun matchMax(userRating: Int): Int = Math.floorDiv(userRating + MATCH_WINDOW + STEP - 1, STEP) * STEP
}

/**
 * The rating slider's range: the catalog's lowest and highest puzzle rating, rounded out to
 * [RatingFilter.STEP]. A handle at either end means "no limit", so a filter set to the full range
 * keeps matching every puzzle even after a refresh brings new extremes.
 */
data class RatingBounds(val min: Int, val max: Int) {

    /** RangeSlider steps between the ends, one per [RatingFilter.STEP]. */
    val sliderSteps: Int get() = ((max - min) / RatingFilter.STEP - 1).coerceAtLeast(0)

    /** Slider position of a stored lower limit; no limit or a limit outside the range sits at an end. */
    fun sliderMin(storedMin: Int): Int = storedMin.coerceIn(min, max)

    fun sliderMax(storedMax: Int): Int = storedMax.coerceIn(min, max)

    /** Stored lower limit for a slider position: the left end means no limit. */
    fun storedMin(position: Int): Int = if (position <= min) RatingFilter.NO_MIN else position

    fun storedMax(position: Int): Int = if (position >= max) RatingFilter.NO_MAX else position

    companion object {
        fun fromCatalog(lowest: Int?, highest: Int?): RatingBounds {
            if (lowest == null || highest == null) return RatingFilter.FALLBACK_BOUNDS
            val step = RatingFilter.STEP
            val min = Math.floorDiv(lowest, step) * step
            val max = maxOf(Math.floorDiv(highest + step - 1, step) * step, min + step)
            return RatingBounds(min, max)
        }
    }
}

/** Lowest and highest puzzle rating in the catalog; both null when it is empty. */
data class RatingExtremes(val lowest: Int?, val highest: Int?)

/** Lowest and highest rowid in the puzzles table; both null when it is empty. */
data class RowIdRange(val lowest: Long?, val highest: Long?)
