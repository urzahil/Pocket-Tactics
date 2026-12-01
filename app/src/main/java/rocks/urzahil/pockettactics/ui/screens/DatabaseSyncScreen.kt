package rocks.urzahil.pockettactics.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import rocks.urzahil.pockettactics.R
import rocks.urzahil.pockettactics.data.BoardStyle
import rocks.urzahil.pockettactics.data.DatabaseStats
import rocks.urzahil.pockettactics.data.DownloadProgress
import rocks.urzahil.pockettactics.data.UserPreferences
import rocks.urzahil.pockettactics.ui.icons.CloudDownload
import rocks.urzahil.pockettactics.ui.icons.Schedule
import rocks.urzahil.pockettactics.ui.theme.JetBrainsMonoFontFamily
import rocks.urzahil.pockettactics.ui.theme.SuccessGreen
import rocks.urzahil.pockettactics.ui.theme.WarningAmber
import java.text.DateFormat
import java.util.Date

@Composable
fun DatabaseSyncScreen(
    stats: DatabaseStats,
    solvedHistoryCount: Int,
    preferences: UserPreferences,
    downloadProgress: DownloadProgress,
    onStartDownload: (replaceExisting: Boolean) -> Unit,
    onStopDownload: () -> Unit,
    onSelectBoardStyle: (BoardStyle) -> Unit,
    onSetHideThemesUntilSolved: (Boolean) -> Unit,
    onSetMoveSounds: (Boolean) -> Unit,
    onSetHaptics: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val hasRemoteUpdate = preferences.hasRemoteCatalogUpdate()
    val shouldSuggestRefresh = preferences.shouldSuggestRefresh()
    val daysOld = preferences.daysSinceLastDownload()
    val locale = LocalConfiguration.current.locales[0]
    val formattedDate = remember(preferences.lastDownloadedAtEpochMs, locale) {
        if (preferences.lastDownloadedAtEpochMs <= 0L) {
            null
        } else {
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale)
                .format(Date(preferences.lastDownloadedAtEpochMs))
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero Banner with Database Freshness Status
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .height(172.dp),
            shape = RoundedCornerShape(22.dp),
            tonalElevation = 3.dp
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Image(
                    painter = painterResource(id = R.drawable.img_chess_hero),
                    contentDescription = stringResource(R.string.cd_chess_hero),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.18f),
                                    Color(0xFF0E1D15).copy(alpha = 0.90f)
                                )
                            )
                        )
                )
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.library_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White
                    )
                    val (badgeColor, badgeIcon, badgeText) = when {
                        formattedDate == null -> Triple(
                            Color(0xFFD6E5DC),
                            Icons.Default.CloudDownload,
                            stringResource(R.string.last_updated_never)
                        )
                        hasRemoteUpdate -> Triple(
                            WarningAmber,
                            Icons.Default.Refresh,
                            stringResource(R.string.library_update_available, formattedDate)
                        )
                        shouldSuggestRefresh -> Triple(
                            WarningAmber,
                            Icons.Default.Schedule,
                            pluralStringResource(R.plurals.library_refresh_due, daysOld, formattedDate, daysOld)
                        )
                        else -> Triple(
                            Color(0xFF8BE2AA),
                            Icons.Default.CheckCircle,
                            stringResource(R.string.library_synced, formattedDate)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = badgeIcon,
                            contentDescription = null,
                            tint = badgeColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor
                        )
                    }
                }
            }
        }

        // Room Database Telemetry Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StatTile(
                label = stringResource(R.string.stat_unsolved),
                value = "%,d".format(stats.unsolvedCount),
                accent = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = stringResource(R.string.stat_solved),
                value = "%,d".format(maxOf(stats.solvedCount, solvedHistoryCount)),
                accent = SuccessGreen,
                modifier = Modifier.weight(1f)
            )
            StatTile(
                label = stringResource(R.string.stat_total),
                value = "%,d".format(stats.totalCount),
                accent = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.weight(1f)
            )
        }

        // Lichess Full Database Download & Monthly Refresh Card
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
                    text = stringResource(R.string.library_source_title),
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = stringResource(R.string.library_source_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (downloadProgress.isRunning || downloadProgress.errorMessage != null || downloadProgress.statusText.isNotEmpty()) {
                    DownloadStatusCard(progress = downloadProgress)
                }

                if (downloadProgress.isRunning) {
                    OutlinedButton(
                        onClick = onStopDownload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("library_stop_download_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(stringResource(R.string.action_stop_download))
                    }
                } else {
                    Button(
                        onClick = { onStartDownload(stats.totalCount > 0) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("library_download_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = if (stats.totalCount > 0) Icons.Default.Refresh else Icons.Default.CloudDownload,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (stats.totalCount > 0) R.string.action_refresh_database
                                else R.string.action_download_puzzles
                            )
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.source_attribution),
                    fontFamily = JetBrainsMonoFontFamily,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Board Palette Picker Card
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
                    text = stringResource(R.string.board_style_title),
                    style = MaterialTheme.typography.titleMedium
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    BoardStyleOptionCard(
                        style = BoardStyle.WALNUT,
                        label = stringResource(R.string.board_style_walnut),
                        selected = preferences.boardStyle == BoardStyle.WALNUT,
                        onClick = { onSelectBoardStyle(BoardStyle.WALNUT) },
                        modifier = Modifier.weight(1f)
                    )
                    BoardStyleOptionCard(
                        style = BoardStyle.TOURNAMENT,
                        label = stringResource(R.string.board_style_tournament),
                        selected = preferences.boardStyle == BoardStyle.TOURNAMENT,
                        onClick = { onSelectBoardStyle(BoardStyle.TOURNAMENT) },
                        modifier = Modifier.weight(1f)
                    )
                    BoardStyleOptionCard(
                        style = BoardStyle.SLATE,
                        label = stringResource(R.string.board_style_slate),
                        selected = preferences.boardStyle == BoardStyle.SLATE,
                        onClick = { onSelectBoardStyle(BoardStyle.SLATE) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Play options
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 640.dp)
                .testTag("play_options_card"),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier.padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.play_options_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp)
                )
                SettingSwitchRow(
                    title = stringResource(R.string.setting_hide_themes),
                    subtitle = stringResource(R.string.setting_hide_themes_body),
                    checked = preferences.hideThemesUntilSolved,
                    onCheckedChange = onSetHideThemesUntilSolved,
                    tag = "setting_hide_themes"
                )
                SettingSwitchRow(
                    title = stringResource(R.string.setting_move_sounds),
                    subtitle = null,
                    checked = preferences.moveSounds,
                    onCheckedChange = onSetMoveSounds,
                    tag = "setting_move_sounds"
                )
                SettingSwitchRow(
                    title = stringResource(R.string.setting_haptics),
                    subtitle = null,
                    checked = preferences.haptics,
                    onCheckedChange = onSetHaptics,
                    tag = "setting_haptics"
                )
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

/** A setting with a switch; the whole row toggles it, and reads as one switch to TalkBack. */
@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 18.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun StatTile(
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
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = accent,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BoardStyleOptionCard(
    style: BoardStyle,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = style.palette()
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag("board_style_${style.storageKey}"),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.5.dp, palette.borderColor, RoundedCornerShape(8.dp))
            ) {
                Row(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(palette.lightSquare))
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(palette.darkSquare))
                }
                Row(modifier = Modifier.weight(1f)) {
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(palette.darkSquare))
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(palette.lightSquare))
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1
            )
        }
    }
}
