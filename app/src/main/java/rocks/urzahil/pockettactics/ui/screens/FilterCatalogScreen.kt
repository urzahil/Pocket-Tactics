package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemeFormatter
import rocks.urzahil.pockettactics.data.RatingBounds
import rocks.urzahil.pockettactics.data.RatingFilter
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

/** A preset rating filter, as stored: [RatingFilter.NO_MIN] / [RatingFilter.NO_MAX] mean no limit. */
private data class RatingPreset(val label: String, val min: Int, val max: Int)

private val ratingPresets = listOf(
    RatingPreset("All", RatingFilter.NO_MIN, RatingFilter.NO_MAX),
    RatingPreset("<1200", RatingFilter.NO_MIN, 1200),
    RatingPreset("1200–1700", 1200, 1700),
    RatingPreset("1700–2200", 1700, 2200),
    RatingPreset("2200+", 2200, RatingFilter.NO_MAX)
)

/** "All ratings", "≤ 1200", "2200+" or "1200 – 1700" for a stored filter. */
internal fun ratingRangeLabel(storedMin: Int, storedMax: Int): String = when {
    storedMin == RatingFilter.NO_MIN && storedMax == RatingFilter.NO_MAX -> "All ratings"
    storedMin == RatingFilter.NO_MIN -> "≤ $storedMax"
    storedMax == RatingFilter.NO_MAX -> "$storedMin+"
    else -> "$storedMin – $storedMax"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterCatalogScreen(
    preferences: UserPreferences,
    ratingBounds: RatingBounds,
    themeCounts: List<ThemeCount>,
    matchingUnsolvedCount: Int,
    onDraftChanged: (minRating: Int, maxRating: Int, themes: Set<String>) -> Unit,
    onUpdateFilters: (minRating: Int, maxRating: Int, themes: Set<String>, jumpToPlay: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    fun sliderRangeFor(storedMin: Int, storedMax: Int): ClosedFloatingPointRange<Float> =
        ratingBounds.sliderMin(storedMin).toFloat()..ratingBounds.sliderMax(storedMax).toFloat()

    var sliderRange by remember {
        mutableStateOf(sliderRangeFor(preferences.minRating, preferences.maxRating))
    }
    var selectedThemes by remember { mutableStateOf(preferences.selectedThemes) }

    LaunchedEffect(preferences.minRating, preferences.maxRating, preferences.selectedThemes, ratingBounds) {
        sliderRange = sliderRangeFor(preferences.minRating, preferences.maxRating)
        selectedThemes = preferences.selectedThemes
    }

    val step = RatingFilter.STEP.toFloat()
    // A handle at either end of the slider means no limit on that side.
    val minInt = ratingBounds.storedMin((sliderRange.start / step).roundToInt() * RatingFilter.STEP)
    val maxInt = ratingBounds.storedMax((sliderRange.endInclusive / step).roundToInt() * RatingFilter.STEP)

    // Keep the match count live while the slider is dragged, before the range is saved.
    LaunchedEffect(minInt, maxInt, selectedThemes) {
        onDraftChanged(minInt, maxInt, selectedThemes)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("filter_topics_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header + Play Filtered CTA
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.topics_title),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "%,d unsolved puzzles match".format(matchingUnsolvedCount),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Button(
                onClick = { onUpdateFilters(minInt, maxInt, selectedThemes, true) },
                enabled = matchingUnsolvedCount > 0,
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 14.dp, bottom = 8.dp),
                modifier = Modifier.testTag("apply_filter_play_button")
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.apply_and_play))
            }
        }

        // Rating Range Filter Card
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.rating_range_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = ratingRangeLabel(minInt, maxInt),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                RangeSlider(
                    value = sliderRange,
                    onValueChange = { sliderRange = it },
                    onValueChangeFinished = { onUpdateFilters(minInt, maxInt, selectedThemes, false) },
                    valueRange = ratingBounds.min.toFloat()..ratingBounds.max.toFloat(),
                    steps = ratingBounds.sliderSteps,
                    modifier = Modifier.testTag("rating_range_slider")
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ratingPresets.forEach { preset ->
                        val isSelected = minInt == preset.min && maxInt == preset.max
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                sliderRange = sliderRangeFor(preset.min, preset.max)
                                onUpdateFilters(preset.min, preset.max, selectedThemes, false)
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }
            }
        }

        // Multi-Select Tactical Themes Card
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.themes_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (selectedThemes.isEmpty()) {
                                stringResource(R.string.themes_multiselect_hint)
                            } else {
                                "${selectedThemes.size} selected"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (selectedThemes.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                selectedThemes = emptySet()
                                onUpdateFilters(minInt, maxInt, emptySet(), false)
                            },
                            modifier = Modifier.testTag("clear_themes_button")
                        ) {
                            Text(stringResource(R.string.clear_themes))
                        }
                    }
                }

                if (themeCounts.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp)
                        )
                        Text(
                            text = "No themes available in this rating range",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = selectedThemes.isEmpty(),
                            onClick = {
                                selectedThemes = emptySet()
                                onUpdateFilters(minInt, maxInt, emptySet(), false)
                            },
                            leadingIcon = if (selectedThemes.isEmpty()) {
                                {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else null,
                            label = { Text(stringResource(R.string.all_themes)) },
                            modifier = Modifier.testTag("theme_chip_all")
                        )

                        themeCounts.forEach { tc ->
                            val isSelected = tc.theme in selectedThemes
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    val next = if (isSelected) {
                                        selectedThemes - tc.theme
                                    } else {
                                        selectedThemes + tc.theme
                                    }
                                    selectedThemes = next
                                    onUpdateFilters(minInt, maxInt, next, false)
                                },
                                leadingIcon = if (isSelected) {
                                    {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                label = {
                                    Text("${ThemeFormatter.format(tc.theme)} (${tc.unsolvedCount})")
                                },
                                modifier = Modifier.testTag("theme_chip_${tc.theme}")
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}
