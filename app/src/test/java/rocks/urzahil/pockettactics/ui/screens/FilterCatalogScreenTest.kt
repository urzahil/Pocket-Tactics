package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.data.RatingBounds
import rocks.urzahil.pockettactics.data.RatingFilter
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.theme.PocketTacticsTheme

@RunWith(RobolectricTestRunner::class)
class FilterCatalogScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private data class Draft(val min: Int, val max: Int, val themes: Set<String>)

    @Test
    fun `editing the selection reports the draft and play uses its count`() {
        val drafts = mutableListOf<Draft>()
        val applied = mutableListOf<Draft>()
        var count by mutableIntStateOf(0)

        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(minRating = 1000, maxRating = 2000),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = listOf(ThemeCount("fork", 12), ThemeCount("pin", 4)),
                    matchingUnsolvedCount = count,
                    onDraftChanged = { min, max, themes -> drafts += Draft(min, max, themes) },
                    onUpdateFilters = { min, max, themes, play -> if (play) applied += Draft(min, max, themes) }
                )
            }
        }

        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, emptySet()), drafts.last())
        compose.onNodeWithTag("apply_filter_play_button").assertIsNotEnabled()

        compose.onNodeWithTag("theme_chip_fork").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, setOf("fork")), drafts.last())

        count = 12
        compose.onNodeWithTag("apply_filter_play_button").assertIsEnabled().performClick()
        assertEquals(listOf(Draft(1000, 2000, setOf("fork"))), applied)
    }

    @Test
    fun `the All preset saves no rating limits`() {
        val saved = mutableListOf<Draft>()
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(minRating = 1000, maxRating = 2000),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = emptyList(),
                    matchingUnsolvedCount = 5,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { min, max, themes, _ -> saved += Draft(min, max, themes) }
                )
            }
        }
        compose.onNodeWithText("1000 – 2000").assertIsDisplayed()

        compose.onNodeWithText("All").performClick()
        compose.waitForIdle()

        assertEquals(Draft(RatingFilter.NO_MIN, RatingFilter.NO_MAX, emptySet()), saved.last())
        compose.onNodeWithText("All ratings").assertIsDisplayed()
    }

    @Test
    fun `range labels show open ends`() {
        assertEquals("All ratings", ratingRangeLabel(RatingFilter.NO_MIN, RatingFilter.NO_MAX))
        assertEquals("≤ 1200", ratingRangeLabel(RatingFilter.NO_MIN, 1200))
        assertEquals("2200+", ratingRangeLabel(2200, RatingFilter.NO_MAX))
        assertEquals("1200 – 1700", ratingRangeLabel(1200, 1700))
    }
}
