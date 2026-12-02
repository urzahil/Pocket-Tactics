package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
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
                    themeCountsLoading = false,
                    onDraftChanged = { min, max, themes -> drafts += Draft(min, max, themes) },
                    onUpdateFilters = { min, max, themes, play, _ -> if (play) applied += Draft(min, max, themes) }
                )
            }
        }

        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, emptySet()), drafts.last())
        compose.onNodeWithTag("apply_filter_play_button").assertIsNotEnabled()

        compose.onNodeWithTag("themes_dropdown").performScrollTo().performClick()
        compose.onNodeWithTag("theme_option_fork").performClick()
        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, setOf("fork")), drafts.last())

        // Dropdown stays open so multiple themes can be chosen in one pass.
        compose.onNodeWithTag("theme_option_pin").performClick()
        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, setOf("fork", "pin")), drafts.last())

        // Clicking a selected option unselects it.
        compose.onNodeWithTag("theme_option_pin").performClick()
        compose.waitForIdle()
        assertEquals(Draft(1000, 2000, setOf("fork")), drafts.last())

        // Close dropdown before clicking Play Filtered.
        compose.onNodeWithTag("themes_dropdown").performClick()
        compose.waitForIdle()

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
                    themeCountsLoading = false,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { min, max, themes, _, _ -> saved += Draft(min, max, themes) }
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
    fun `choosing All themes clears the selected themes`() {
        val saved = mutableListOf<Draft>()
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(selectedThemes = setOf("fork", "pin")),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = listOf(ThemeCount("fork", 12), ThemeCount("pin", 4)),
                    matchingUnsolvedCount = 5,
                    themeCountsLoading = false,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { min, max, themes, _, _ -> saved += Draft(min, max, themes) }
                )
            }
        }

        compose.onNodeWithTag("themes_dropdown").performScrollTo().performClick()
        compose.onNodeWithTag("theme_option_all").performClick()
        compose.waitForIdle()
        assertEquals(emptySet<String>(), saved.last().themes)
    }

    @Test
    fun `selected theme chip exposes a remove description`() {
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(selectedThemes = setOf("fork")),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = listOf(ThemeCount("fork", 12)),
                    matchingUnsolvedCount = 5,
                    themeCountsLoading = false,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { _, _, _, _, _ -> }
                )
            }
        }

        compose.onNodeWithContentDescription("Remove theme filter", useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `range labels show open ends`() {
        assertEquals("All ratings", ratingRangeLabel(RatingFilter.NO_MIN, RatingFilter.NO_MAX, "All ratings"))
        assertEquals("≤ 1200", ratingRangeLabel(RatingFilter.NO_MIN, 1200, "All ratings"))
        assertEquals("2200+", ratingRangeLabel(2200, RatingFilter.NO_MAX, "All ratings"))
        assertEquals("1200 – 1700", ratingRangeLabel(1200, 1700, "All ratings"))
    }

    @Test
    fun `a selected theme with no puzzles in the range stays listed and can be turned off`() {
        assertEquals(
            listOf(ThemeCount("smotheredMate", 0), ThemeCount("fork", 12)),
            themeChips(listOf(ThemeCount("fork", 12)), setOf("smotheredMate", "fork"))
        )

        val saved = mutableListOf<Draft>()
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(minRating = 2500, selectedThemes = setOf("smotheredMate")),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = listOf(ThemeCount("fork", 3)),
                    matchingUnsolvedCount = 0,
                    themeCountsLoading = false,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { min, max, themes, _, _ -> saved += Draft(min, max, themes) }
                )
            }
        }

        compose.onNodeWithTag("selected_theme_chip_smotheredMate").performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(emptySet<String>(), saved.last().themes)
    }

    @Test
    fun `my level follows the user's rating and keeps the saved limits`() {
        val saved = mutableListOf<Pair<Draft, Boolean>>()
        val drafts = mutableListOf<Draft>()
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(minRating = 1000, maxRating = 2000, userRating = 1730),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = emptyList(),
                    matchingUnsolvedCount = 5,
                    themeCountsLoading = false,
                    onDraftChanged = { min, max, themes -> drafts += Draft(min, max, themes) },
                    onUpdateFilters = { min, max, themes, _, match -> saved += Draft(min, max, themes) to match }
                )
            }
        }

        compose.onNodeWithTag("rating_preset_my_level").performClick()
        compose.waitForIdle()

        assertEquals(Draft(1000, 2000, emptySet()) to true, saved.last())
        assertEquals("the count follows the window around 1730", Draft(1500, 1950, emptySet()), drafts.last())
        compose.onNodeWithText("1500 – 1950").assertIsDisplayed()

        // Clicking My level again unselects it and reverts to All.
        compose.onNodeWithTag("rating_preset_my_level").performClick()
        compose.waitForIdle()

        assertEquals(Draft(RatingFilter.NO_MIN, RatingFilter.NO_MAX, emptySet()) to false, saved.last())
        compose.onNodeWithText("All ratings").assertIsDisplayed()
    }

    @Test
    fun `clicking a selected rating preset again reverts to All`() {
        val saved = mutableListOf<Draft>()
        compose.setContent {
            PocketTacticsTheme {
                FilterCatalogScreen(
                    preferences = UserPreferences(),
                    ratingBounds = RatingBounds(350, 3350),
                    themeCounts = emptyList(),
                    matchingUnsolvedCount = 5,
                    themeCountsLoading = false,
                    onDraftChanged = { _, _, _ -> },
                    onUpdateFilters = { min, max, themes, _, _ -> saved += Draft(min, max, themes) }
                )
            }
        }

        compose.onNodeWithText("1200–1700").performClick()
        compose.waitForIdle()
        assertEquals(Draft(1200, 1700, emptySet()), saved.last())
        compose.onNodeWithText("1200 – 1700").assertIsDisplayed()

        compose.onNodeWithText("1200–1700").performClick()
        compose.waitForIdle()
        assertEquals(Draft(RatingFilter.NO_MIN, RatingFilter.NO_MAX, emptySet()), saved.last())
        compose.onNodeWithText("All ratings").assertIsDisplayed()
    }
}
