package rocks.urzahil.pockettactics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RatingCurveTest {

    @Test
    fun `a short history keeps every point, starting with the rating before the first attempt`() {
        val curve = RatingCurve.of(listOf(RatingStep(1500, 1510), RatingStep(1510, 1498)), maxPoints = 200)
        assertEquals(listOf(1500, 1510, 1498), curve.points)
        assertEquals(2, curve.attempts)
    }

    @Test
    fun `an empty history has no points`() {
        assertEquals(RatingCurve.EMPTY, RatingCurve.of(emptyList(), 200))
    }

    @Test
    fun `a long history is thinned but keeps its ends, its peak and its dip`() {
        val ratings = (0..5000).map { 1500 + (it % 97) }.toMutableList()
        ratings[1234] = 2400 // peak
        ratings[3210] = 900 // dip
        val steps = (1 until ratings.size).map { RatingStep(ratings[it - 1], ratings[it]) }

        val curve = RatingCurve.of(steps, maxPoints = 200)

        assertTrue(curve.points.size <= 200)
        assertEquals(5000, curve.attempts)
        assertEquals(ratings.first(), curve.points.first())
        assertEquals(ratings.last(), curve.points.last())
        assertTrue(2400 in curve.points)
        assertTrue(900 in curve.points)
        val peakAt = curve.points.indexOf(2400)
        val dipAt = curve.points.indexOf(900)
        assertTrue("points stay in time order", peakAt < dipAt)
    }
}
