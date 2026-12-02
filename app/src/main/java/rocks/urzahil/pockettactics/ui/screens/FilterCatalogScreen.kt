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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.data.RatingBounds
import rocks.urzahil.pockettactics.data.RatingFilter
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemeFormatter
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.icons.Tune
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.roundToInt

/**
 * A preset rating filter, as stored: [RatingFilter.NO_MIN] / [RatingFilter.NO_MAX] mean no limit.
 * [label] is shown as is, or [labelRes] when it is set.
 */
private data class RatingPreset(val label: String, val min: Int, val max: Int, val labelRes: Int? = null)

private val ratingPresets = listOf(
    RatingPreset("", RatingFilter.NO_MIN, RatingFilter.NO_MAX, labelRes = R.string.rating_preset_all),
    RatingPreset("<1200", RatingFilter.NO_MIN, 1200),
    RatingPreset("1200–1700", 1200, 1700),
    RatingPreset("1700–2200", 1700, 2200),
    RatingPreset("2200+", 2200, RatingFilter.NO_MAX)
)

/** [allRatings], "≤ 1200", "2200+" or "1200 – 1700" for a stored filter. */
internal fun ratingRangeLabel(storedMin: Int, storedMax: Int, allRatings: String): String = when {
    storedMin == RatingFilter.NO_MIN && storedMax == RatingFilter.NO_MAX -> allRatings
    storedMin == RatingFilter.NO_MIN -> "≤ $storedMax"
    storedMax == RatingFilter.NO_MAX -> "$storedMin+"
    else -> "$storedMin – $storedMax"
}

/**
 * The theme chips to show: every theme with puzzles in the range, then any selected theme that
 * has none there (with a count of 0), so an active filter can always be seen and turned off.
 */
internal fun themeChips(themeCounts: List<ThemeCount>, selectedThemes: Set<String>): List<ThemeCount> {
    val listed = themeCounts.mapTo(HashSet()) { it.theme }
    val missing = selectedThemes.filter { it !in listed }.sorted().map { ThemeCount(it, 0) }
    return missing + themeCounts
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FilterCatalogScreen(
    preferences: UserPreferences,
    ratingBounds: RatingBounds,
    themeCounts: List<ThemeCount>,
    matchingUnsolvedCount: Int,
    /** The per-theme counts are being rebuilt (once after an update, or after a stopped download). */
    themeCountsLoading: Boolean,
    onDraftChanged: (minRating: Int, maxRating: Int, themes: Set<String>) -> Unit,
    onUpdateFilters: (minRating: Int, maxRating: Int, themes: Set<String>, jumpToPlay: Boolean, matchMyRating: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    fun sliderRangeFor(storedMin: Int, storedMax: Int): ClosedFloatingPointRange<Float> =
        ratingBounds.sliderMin(storedMin).toFloat()..ratingBounds.sliderMax(storedMax).toFloat()

    var sliderRange by remember {
        mutableStateOf(sliderRangeFor(preferences.minRating, preferences.maxRating))
    }
    var selectedThemes by remember { mutableStateOf(preferences.selectedThemes) }
    // "My level": the range follows the user's rating; moving the slider or picking a preset ends it.
    var matchMyRating by remember { mutableStateOf(preferences.matchMyRating) }
    val myLevelMin = RatingFilter.matchMin(preferences.userRating)
    val myLevelMax = RatingFilter.matchMax(preferences.userRating)

    LaunchedEffect(
        preferences.effectiveMinRating,
        preferences.effectiveMaxRating,
        preferences.selectedThemes,
        preferences.matchMyRating,
        ratingBounds
    ) {
        sliderRange = sliderRangeFor(preferences.effectiveMinRating, preferences.effectiveMaxRating)
        selectedThemes = preferences.selectedThemes
        matchMyRating = preferences.matchMyRating
    }

    val step = RatingFilter.STEP.toFloat()
    // A handle at either end of the slider means no limit on that side.
    val sliderMin = ratingBounds.storedMin((sliderRange.start / step).roundToInt() * RatingFilter.STEP)
    val sliderMax = ratingBounds.storedMax((sliderRange.endInclusive / step).roundToInt() * RatingFilter.STEP)
    // In "My level" the exact window is used, even where the slider clamps it to the catalog.
    val minInt = if (matchMyRating) myLevelMin else sliderMin
    val maxInt = if (matchMyRating) myLevelMax else sliderMax

    /** Saves the selection; "My level" keeps the limits saved before it for when it is turned off. */
    fun save(themes: Set<String>, play: Boolean) {
        if (matchMyRating) {
            onUpdateFilters(preferences.minRating, preferences.maxRating, themes, play, true)
        } else {
            onUpdateFilters(minInt, maxInt, themes, play, false)
        }
    }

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
                    text = pluralStringResource(
                        R.plurals.topics_matching_count,
                        matchingUnsolvedCount,
                        matchingUnsolvedCount
                    ),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Button(
                onClick = { save(selectedThemes, play = true) },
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
                            text = if (matchMyRating) {
                                stringResource(R.string.rating_preset_my_level_range, minInt, maxInt)
                            } else {
                                ratingRangeLabel(minInt, maxInt, stringResource(R.string.rating_range_all))
                            },
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                RangeSlider(
                    value = sliderRange,
                    onValueChange = {
                        sliderRange = it
                        matchMyRating = false
                    },
                    onValueChangeFinished = { save(selectedThemes, play = false) },
                    valueRange = ratingBounds.min.toFloat()..ratingBounds.max.toFloat(),
                    steps = ratingBounds.sliderSteps,
                    modifier = Modifier.testTag("rating_range_slider")
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = matchMyRating,
                        onClick = {
                            if (matchMyRating) {
                                matchMyRating = false
                                sliderRange = sliderRangeFor(RatingFilter.NO_MIN, RatingFilter.NO_MAX)
                                onUpdateFilters(RatingFilter.NO_MIN, RatingFilter.NO_MAX, selectedThemes, false, false)
                            } else {
                                matchMyRating = true
                                sliderRange = sliderRangeFor(myLevelMin, myLevelMax)
                                onUpdateFilters(preferences.minRating, preferences.maxRating, selectedThemes, false, true)
                            }
                        },
                        label = { Text(stringResource(R.string.rating_preset_my_level, RatingFilter.MATCH_WINDOW)) },
                        modifier = Modifier.testTag("rating_preset_my_level")
                    )
                    ratingPresets.forEach { preset ->
                        val isSelected = !matchMyRating && minInt == preset.min && maxInt == preset.max
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                val targetMin = if (isSelected) RatingFilter.NO_MIN else preset.min
                                val targetMax = if (isSelected) RatingFilter.NO_MAX else preset.max
                                matchMyRating = false
                                sliderRange = sliderRangeFor(targetMin, targetMax)
                                onUpdateFilters(targetMin, targetMax, selectedThemes, false, false)
                            },
                            label = { Text(preset.labelRes?.let { stringResource(it) } ?: preset.label) }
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
                                pluralStringResource(
                                    R.plurals.themes_selected_count,
                                    selectedThemes.size,
                                    selectedThemes.size
                                )
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (selectedThemes.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                selectedThemes = emptySet()
                                save(emptySet(), play = false)
                            },
                            modifier = Modifier.testTag("clear_themes_button")
                        ) {
                            Text(stringResource(R.string.clear_themes))
                        }
                    }
                }

                val chips = themeChips(themeCounts, selectedThemes)
                if (themeCountsLoading) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("theme_counts_loading"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.themes_counting),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                // While counting, the row above says what is happening.
                if (chips.isEmpty() && !themeCountsLoading) {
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
                            text = stringResource(R.string.themes_none_in_range),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (chips.isNotEmpty()) {
                    var themesDropdownExpanded by remember { mutableStateOf(false) }
                    val selectedItems = chips.filter { it.theme in selectedThemes }
                    val dropdownText = if (selectedItems.isEmpty()) {
                        stringResource(R.string.all_themes)
                    } else {
                        selectedItems.joinToString(", ") { ThemeFormatter.format(it.theme) }
                    }

                    ExposedDropdownMenuBox(
                        expanded = themesDropdownExpanded,
                        onExpandedChange = { themesDropdownExpanded = it },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedTextField(
                            value = dropdownText,
                            onValueChange = {},
                            readOnly = true,
                            singleLine = true,
                            trailingIcon = {
                                ExposedDropdownMenuDefaults.TrailingIcon(expanded = themesDropdownExpanded)
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                            modifier = Modifier
                                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                                .fillMaxWidth()
                                .testTag("themes_dropdown")
                        )

                        DropdownMenu(
                            expanded = themesDropdownExpanded,
                            onDismissRequest = { themesDropdownExpanded = false },
                            modifier = Modifier
                                .exposedDropdownSize()
                                .heightIn(max = 360.dp)
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.all_themes)) },
                                leadingIcon = {
                                    Checkbox(
                                        checked = selectedThemes.isEmpty(),
                                        onCheckedChange = null
                                    )
                                },
                                onClick = {
                                    selectedThemes = emptySet()
                                    save(emptySet(), play = false)
                                },
                                modifier = Modifier.testTag("theme_option_all")
                            )
                            HorizontalDivider()
                            chips.forEach { tc ->
                                val isSelected = tc.theme in selectedThemes
                                DropdownMenuItem(
                                    text = { Text(ThemeFormatter.format(tc.theme)) },
                                    leadingIcon = {
                                        Checkbox(
                                            checked = isSelected,
                                            onCheckedChange = null
                                        )
                                    },
                                    trailingIcon = {
                                        Text(
                                            text = tc.unsolvedCount.toString(),
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    },
                                    onClick = {
                                        val next = if (isSelected) {
                                            selectedThemes - tc.theme
                                        } else {
                                            selectedThemes + tc.theme
                                        }
                                        selectedThemes = next
                                        save(next, play = false)
                                    },
                                    modifier = Modifier.testTag("theme_option_${tc.theme}")
                                )
                            }
                        }
                    }

                    if (selectedItems.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            selectedItems.forEach { tc ->
                                InputChip(
                                    selected = true,
                                    onClick = {
                                        val next = selectedThemes - tc.theme
                                        selectedThemes = next
                                        save(next, play = false)
                                    },
                                    label = {
                                        Text("${ThemeFormatter.format(tc.theme)} (${tc.unsolvedCount})")
                                    },
                                    trailingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.remove_theme_filter),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier.testTag("selected_theme_chip_${tc.theme}")
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}
