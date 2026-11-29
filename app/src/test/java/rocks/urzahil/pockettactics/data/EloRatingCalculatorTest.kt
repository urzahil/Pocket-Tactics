package rocks.urzahil.pockettactics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EloRatingCalculatorTest {

    @Test
    fun `beating a much easier puzzle still gains at least one point`() {
        val (rating, delta) = EloRatingCalculator.computeNewRating(2800, 600, solvedCleanly = true)
        assertEquals(1, delta)
        assertEquals(2801, rating)
    }

    @Test
    fun `missing a much harder puzzle still loses at least one point`() {
        val (_, delta) = EloRatingCalculator.computeNewRating(600, 2800, solvedCleanly = false)
        assertEquals(-1, delta)
    }

    @Test
    fun `harder puzzles are worth more`() {
        val (_, easy) = EloRatingCalculator.computeNewRating(1500, 1300, solvedCleanly = true)
        val (_, hard) = EloRatingCalculator.computeNewRating(1500, 1700, solvedCleanly = true)
        assertTrue(hard > easy)
    }

    @Test
    fun `rating stays within bounds and the delta reflects the clamp`() {
        val (low, lowDelta) = EloRatingCalculator.computeNewRating(405, 400, solvedCleanly = false)
        assertEquals(400, low)
        assertEquals(-5, lowDelta)
        val (high, highDelta) = EloRatingCalculator.computeNewRating(3495, 3500, solvedCleanly = true)
        assertEquals(3500, high)
        assertEquals(5, highDelta)
    }
}
