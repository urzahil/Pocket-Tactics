package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.Insights
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.data.DatabaseStats
import rocks.urzahil.pockettactics.data.EloRatingCalculator
import rocks.urzahil.pockettactics.data.RatingHistoryEntity
import rocks.urzahil.pockettactics.data.ThemeFormatter
import rocks.urzahil.pockettactics.data.ThemePerformanceStats
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.theme.ErrorCrimson
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import rocks.urzahil.pockettactics.ui.theme.SuccessGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun DashboardScreen(
    preferences: UserPreferences,
    stats: DatabaseStats,
    solvedHistoryCount: Int,
    ratingHistory: List<RatingHistoryEntity>,
    themePerformance: List<ThemePerformanceStats>,
    modifier: Modifier = Modifier
) {
    val totalAttempts = ratingHistory.size
    val cleanSolves = remember(ratingHistory) { ratingHistory.count { it.solvedCleanly } }
    val accuracyPercent = remember(totalAttempts, cleanSolves) {
        if (totalAttempts > 0) ((cleanSolves * 100.0) / totalAttempts).roundToInt() else 0
    }
    val hardestSolved = remember(ratingHistory) {
        ratingHistory.filter { it.solvedCleanly }.maxOfOrNull { it.puzzleRating }
    }
    val avgSolvedRating = remember(ratingHistory) {
        val clean = ratingHistory.filter { it.solvedCleanly }
        if (clean.isEmpty()) null else clean.map { it.puzzleRating }.average().roundToInt()
    }
    val netChange = preferences.userRating - EloRatingCalculator.INITIAL_RATING
    val recentEntries = remember(ratingHistory) { ratingHistory.takeLast(10).reversed() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("dashboard_screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = stringResource(R.string.dashboard_title),
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = stringResource(R.string.dashboard_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Hero Rating Card
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .testTag("dashboard_rating_card"),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.current_rating_label).uppercase(),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f)
                        )
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = preferences.userRating.toString(),
                                style = MaterialTheme.typography.displayLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.testTag("dashboard_current_rating")
                            )
                            if (totalAttempts > 0) {
                                val positive = netChange >= 0
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (positive) {
                                        SuccessGreen.copy(alpha = 0.2f)
                                    } else {
                                        ErrorCrimson.copy(alpha = 0.2f)
                                    },
                                    modifier = Modifier.padding(bottom = 6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (positive) {
                                                Icons.AutoMirrored.Filled.TrendingUp
                                            } else {
                                                Icons.AutoMirrored.Filled.TrendingDown
                                            },
                                            contentDescription = null,
                                            tint = if (positive) SuccessGreen else ErrorCrimson,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = if (positive) "+$netChange" else "$netChange",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = if (positive) SuccessGreen else ErrorCrimson
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Peak + Streak quick pills
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.EmojiEvents,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "${stringResource(R.string.peak_rating_label)} ${preferences.peakRating}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.45f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LocalFireDepartment,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "${preferences.currentStreak} streak",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }
        }

        // Rating Over Time Chart Card
        RatingTrajectoryCard(
            history = ratingHistory,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
        )

        // Statistics Grid (2 rows x 3 columns)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricCard(
                    label = stringResource(R.string.stat_solved),
                    value = "%,d".format(maxOf(stats.solvedCount, solvedHistoryCount)),
                    accent = SuccessGreen,
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    label = stringResource(R.string.accuracy_label),
                    value = if (totalAttempts > 0) "$accuracyPercent%" else "—",
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    label = stringResource(R.string.best_streak_label),
                    value = preferences.bestStreak.toString(),
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricCard(
                    label = stringResource(R.string.highest_solved_label),
                    value = hardestSolved?.toString() ?: "—",
                    accent = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    label = stringResource(R.string.avg_solved_rating_label),
                    value = avgSolvedRating?.toString() ?: "—",
                    accent = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                MetricCard(
                    label = stringResource(R.string.total_attempts_label),
                    value = "%,d".format(totalAttempts),
                    accent = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Theme Accuracy Breakdown
        if (themePerformance.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = stringResource(R.string.theme_performance_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    themePerformance.forEach { stat ->
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = ThemeFormatter.format(stat.theme),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "${stat.cleanSolves}/${stat.attempts} · ${stat.accuracyPercent}%",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            LinearProgressIndicator(
                                progress = { stat.accuracyPercent / 100f },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                                color = if (stat.accuracyPercent >= 70) SuccessGreen else MaterialTheme.colorScheme.secondary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                drawStopIndicator = {}
                            )
                        }
                    }
                }
            }
        }

        // Recent Rated Puzzles Activity
        if (recentEntries.isNotEmpty()) {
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
                    Text(
                        text = stringResource(R.string.recent_activity_title),
                        style = MaterialTheme.typography.titleMedium
                    )
                    val timeFormat = remember { SimpleDateFormat("dd/MM/yyyy, HH:mm", Locale.UK) }
                    recentEntries.forEach { entry ->
                        RecentActivityRow(
                            entry = entry,
                            formattedTime = timeFormat.format(Date(entry.timestampEpochMs))
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun RatingTrajectoryCard(
    history: List<RatingHistoryEntity>,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag("rating_chart_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.rating_over_time_title),
                    style = MaterialTheme.typography.titleMedium
                )
                if (history.isNotEmpty()) {
                    Text(
                        text = "${history.size} puzzles",
                        fontFamily = JetBrainsMonoFontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (history.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Insights,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = stringResource(R.string.rating_chart_empty_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.rating_chart_empty_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                // Build series starting from initial ratingBefore followed by each ratingAfter
                val points = remember(history) {
                    val list = ArrayList<Int>(history.size + 1)
                    list.add(history.first().ratingBefore)
                    history.forEach { list.add(it.ratingAfter) }
                    list
                }
                val rawMin = points.minOrNull() ?: 1400
                val rawMax = points.maxOrNull() ?: 1600
                val pad = maxOf(25, ((rawMax - rawMin) * 0.2f).roundToInt())
                val minVal = ((rawMin - pad) / 10) * 10
                val maxVal = (((rawMax + pad) + 9) / 10) * 10
                val midVal = (minVal + maxVal) / 2

                val lineColor = MaterialTheme.colorScheme.primary
                val gridColor = MaterialTheme.colorScheme.outlineVariant
                val dotSurface = MaterialTheme.colorScheme.surfaceContainerLow

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(186.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Y-axis labels
                    Column(
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .height(178.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                        horizontalAlignment = Alignment.End
                    ) {
                        Text(
                            text = maxVal.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = midVal.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = minVal.toString(),
                            fontFamily = JetBrainsMonoFontFamily,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Canvas(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .padding(vertical = 10.dp, horizontal = 4.dp)
                    ) {
                        val w = size.width
                        val h = size.height
                        val span = (maxVal - minVal).coerceAtLeast(1).toFloat()

                        // Dashed horizontal reference gridlines
                        val dash = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                        listOf(0f, 0.5f, 1f).forEach { ratio ->
                            val y = h * ratio
                            drawLine(
                                color = gridColor.copy(alpha = 0.7f),
                                start = Offset(0f, y),
                                end = Offset(w, y),
                                strokeWidth = 1.5f,
                                pathEffect = dash
                            )
                        }

                        val stepX = if (points.size > 1) w / (points.size - 1) else w
                        val coords = points.mapIndexed { idx, rating ->
                            val x = idx * stepX
                            val normY = (rating - minVal) / span
                            val y = h - (normY * h)
                            Offset(x, y)
                        }

                        // Area fill under curve
                        val areaPath = Path().apply {
                            moveTo(coords.first().x, h)
                            coords.forEach { pt -> lineTo(pt.x, pt.y) }
                            lineTo(coords.last().x, h)
                            close()
                        }
                        drawPath(
                            path = areaPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    lineColor.copy(alpha = 0.28f),
                                    lineColor.copy(alpha = 0.02f)
                                )
                            )
                        )

                        // Rating line
                        val linePath = Path().apply {
                            moveTo(coords.first().x, coords.first().y)
                            for (i in 1 until coords.size) {
                                lineTo(coords[i].x, coords[i].y)
                            }
                        }
                        drawPath(
                            path = linePath,
                            color = lineColor,
                            style = Stroke(
                                width = 5f,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )

                        // Data dots (only show all dots when <= 25 points, otherwise start + latest)
                        if (coords.size <= 25) {
                            coords.forEachIndexed { idx, pt ->
                                val isLast = idx == coords.lastIndex
                                drawCircle(
                                    color = lineColor,
                                    radius = if (isLast) 8f else 4.5f,
                                    center = pt
                                )
                                if (isLast) {
                                    drawCircle(
                                        color = dotSurface,
                                        radius = 3.5f,
                                        center = pt
                                    )
                                }
                            }
                        } else {
                            val last = coords.last()
                            drawCircle(color = lineColor, radius = 8f, center = last)
                            drawCircle(color = dotSurface, radius = 3.5f, center = last)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun RecentActivityRow(
    entry: RatingHistoryEntity,
    formattedTime: String
) {
    val positive = entry.ratingDelta >= 0
    val deltaColor = if (positive) SuccessGreen else ErrorCrimson
    val deltaText = if (positive) "+${entry.ratingDelta}" else "${entry.ratingDelta}"

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(
                        if (entry.solvedCleanly) SuccessGreen.copy(alpha = 0.16f)
                        else ErrorCrimson.copy(alpha = 0.16f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (entry.solvedCleanly) Icons.Default.CheckCircle else Icons.Default.Close,
                    contentDescription = null,
                    tint = if (entry.solvedCleanly) SuccessGreen else ErrorCrimson,
                    modifier = Modifier.size(16.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${ThemeFormatter.format(entry.primaryTheme)} · Puzzle ${entry.puzzleRating}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = deltaText,
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = deltaColor
                )
                Text(
                    text = entry.ratingAfter.toString(),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
