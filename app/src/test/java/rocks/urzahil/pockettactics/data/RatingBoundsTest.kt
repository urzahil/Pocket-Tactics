package rocks.urzahil.pockettactics.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RatingBoundsTest {

    @Test
    fun `bounds round the catalog's extremes out to the slider step`() {
        // The Lichess archive of November 2026 spans 399 to 3330.
        val bounds = RatingBounds.fromCatalog(399, 3330)
        assertEquals(RatingBounds(350, 3350), bounds)
        assertEquals(59, bounds.sliderSteps)
        assertEquals(RatingBounds(400, 3000), RatingBounds.fromCatalog(400, 3000))
    }

    @Test
    fun `an empty catalog uses the fallback bounds`() {
        assertEquals(RatingFilter.FALLBACK_BOUNDS, RatingBounds.fromCatalog(null, null))
    }

    @Test
    fun `a catalog with a single rating still gets a usable range`() {
        assertEquals(RatingBounds(1500, 1550), RatingBounds.fromCatalog(1500, 1500))
    }

    @Test
    fun `slider ends mean no limit and no limit sits at the ends`() {
        val bounds = RatingBounds(350, 3350)
        assertEquals(RatingFilter.NO_MIN, bounds.storedMin(350))
        assertEquals(RatingFilter.NO_MAX, bounds.storedMax(3350))
        assertEquals(1200, bounds.storedMin(1200))
        assertEquals(1700, bounds.storedMax(1700))

        assertEquals(350, bounds.sliderMin(RatingFilter.NO_MIN))
        assertEquals(3350, bounds.sliderMax(RatingFilter.NO_MAX))
        assertEquals(1200, bounds.sliderMin(1200))
    }

    @Test
    fun `a custom limit outside new bounds is clamped to the nearest end`() {
        val bounds = RatingBounds(400, 3000)
        assertEquals(3000, bounds.sliderMin(3200))
        assertEquals(400, bounds.sliderMax(300))
    }
}
