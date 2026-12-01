package rocks.urzahil.pockettactics

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import rocks.urzahil.pockettactics.ui.AppDestination
import rocks.urzahil.pockettactics.ui.MainViewModel
import rocks.urzahil.pockettactics.ui.icons.CloudDownload
import rocks.urzahil.pockettactics.ui.icons.Extension
import rocks.urzahil.pockettactics.ui.icons.Insights
import rocks.urzahil.pockettactics.ui.icons.Tune
import rocks.urzahil.pockettactics.ui.screens.DashboardScreen
import rocks.urzahil.pockettactics.ui.screens.DatabaseSyncScreen
import rocks.urzahil.pockettactics.ui.screens.FilterCatalogScreen
import rocks.urzahil.pockettactics.ui.screens.PuzzlePlayScreen
import rocks.urzahil.pockettactics.ui.theme.PocketTacticsTheme

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels { MainViewModel.Factory }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // A restored activity keeps the screen it was on rather than re-applying the old intent.
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            PocketTacticsTheme {
                PocketTacticsApp(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_LIBRARY, false) == true) {
            viewModel.selectDestination(AppDestination.LIBRARY)
        }
    }

    companion object {
        /** Set by the download notification: open the Library screen, which shows the progress. */
        const val EXTRA_OPEN_LIBRARY = "rocks.urzahil.pockettactics.OPEN_LIBRARY"
    }
}

@Composable
fun PocketTacticsApp(viewModel: MainViewModel = viewModel(factory = MainViewModel.Factory)) {
    val destination by viewModel.selectedDestination.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val hasCatalog by viewModel.hasCatalog.collectAsStateWithLifecycle()
    val solvedHistoryCount by viewModel.solvedHistoryCount.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val activePuzzle by viewModel.activePuzzle.collectAsStateWithLifecycle()
    val isLoadingPuzzle by viewModel.isLoadingPuzzle.collectAsStateWithLifecycle()
    val noMatchingPuzzles by viewModel.noMatchingPuzzles.collectAsStateWithLifecycle()
    val showRefreshBanner by viewModel.showRefreshBanner.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()

    // The download shows a progress notification; ask for permission to post it first (Android
    // 13+). The download starts whatever the answer.
    val context = LocalContext.current
    var pendingDownloadIsRefresh by remember { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { viewModel.startDownload(pendingDownloadIsRefresh) }
    val startDownload: (Boolean) -> Unit = { isRefresh ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            pendingDownloadIsRefresh = isRefresh
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startDownload(isRefresh)
        }
    }

    BackHandler(enabled = destination != AppDestination.PLAY) {
        viewModel.selectDestination(AppDestination.PLAY)
    }

    val refreshBadgeVisible = preferences.shouldSuggestRefresh() && stats.totalCount > 0

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 720.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        BottomNavItems(
                            current = destination,
                            refreshBadgeVisible = refreshBadgeVisible,
                            onSelect = viewModel::selectDestination
                        )
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        RailNavItems(
                            current = destination,
                            refreshBadgeVisible = refreshBadgeVisible,
                            onSelect = viewModel::selectDestination
                        )
                    }
                }

                when (destination) {
                    AppDestination.PLAY -> {
                        PuzzlePlayScreen(
                            stats = stats,
                            hasCatalog = hasCatalog,
                            preferences = preferences,
                            activePuzzle = activePuzzle,
                            isLoadingPuzzle = isLoadingPuzzle,
                            noMatchingPuzzles = noMatchingPuzzles,
                            showRefreshBanner = showRefreshBanner,
                            downloadProgress = downloadProgress,
                            onSquareTap = viewModel::onSquareTapped,
                            onPieceDrag = viewModel::onPieceDragged,
                            onPromotionSelected = viewModel::onPromotionSelected,
                            onDismissPromotion = viewModel::dismissPromotionPicker,
                            onRequestHint = viewModel::requestHint,
                            onRevealSolution = viewModel::revealSolution,
                            onRetryPuzzle = viewModel::retryCurrentPuzzle,
                            onNextPuzzle = { viewModel.loadNextPuzzle() },
                            onReturnToSolution = viewModel::returnToSolutionLine,
                            onStepBack = viewModel::stepHistoryBack,
                            onStepForward = viewModel::stepHistoryForward,
                            onJumpToPly = viewModel::jumpToPly,
                            onResetFilters = viewModel::resetFiltersAndPlay,
                            onStartDownload = startDownload,
                            onStopDownload = viewModel::stopDownload,
                            onDismissRefreshBanner = viewModel::dismissRefreshBanner,
                            onOpenLibrary = { viewModel.selectDestination(AppDestination.LIBRARY) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    AppDestination.TOPICS -> {
                        // Collected only here: these queries re-run after every solve, and the
                        // per-theme counts read the whole catalog, so they must not run while playing.
                        val themeCounts by viewModel.themeCounts.collectAsStateWithLifecycle()
                        val draftMatchingCount by viewModel.draftMatchingCount.collectAsStateWithLifecycle()
                        val ratingBounds by viewModel.ratingBounds.collectAsStateWithLifecycle()
                        val themeCountsLoading by viewModel.themeCountsLoading.collectAsStateWithLifecycle()
                        FilterCatalogScreen(
                            preferences = preferences,
                            ratingBounds = ratingBounds,
                            themeCounts = themeCounts,
                            matchingUnsolvedCount = draftMatchingCount,
                            themeCountsLoading = themeCountsLoading,
                            onDraftChanged = viewModel::updateDraftFilter,
                            onUpdateFilters = viewModel::applyFilters,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    AppDestination.DASHBOARD -> {
                        // Collected only here, like the Topics queries above.
                        val historySummary by viewModel.historySummary.collectAsStateWithLifecycle()
                        val recentHistory by viewModel.recentHistory.collectAsStateWithLifecycle()
                        val ratingCurve by viewModel.ratingCurve.collectAsStateWithLifecycle()
                        val themePerformance by viewModel.themePerformance.collectAsStateWithLifecycle()
                        DashboardScreen(
                            preferences = preferences,
                            stats = stats,
                            solvedHistoryCount = solvedHistoryCount,
                            historySummary = historySummary,
                            recentHistory = recentHistory,
                            ratingCurve = ratingCurve,
                            themePerformance = themePerformance,
                            onReplayPuzzle = viewModel::playPuzzle,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    AppDestination.LIBRARY -> {
                        DatabaseSyncScreen(
                            stats = stats,
                            solvedHistoryCount = solvedHistoryCount,
                            preferences = preferences,
                            downloadProgress = downloadProgress,
                            onStartDownload = startDownload,
                            onStopDownload = viewModel::stopDownload,
                            onSelectBoardStyle = viewModel::setBoardStyle,
                            onSetHideThemesUntilSolved = viewModel::setHideThemesUntilSolved,
                            onSetMoveSounds = viewModel::setMoveSounds,
                            onSetHaptics = viewModel::setHaptics,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

private val appNavDestinations = listOf(
    Triple(AppDestination.PLAY, R.string.nav_play, Icons.Filled.Extension to Icons.Outlined.Extension),
    Triple(AppDestination.TOPICS, R.string.nav_topics, Icons.Filled.Tune to Icons.Outlined.Tune),
    Triple(AppDestination.DASHBOARD, R.string.nav_dashboard, Icons.Filled.Insights to Icons.Outlined.Insights),
    Triple(AppDestination.LIBRARY, R.string.nav_library, Icons.Filled.CloudDownload to Icons.Outlined.CloudDownload)
)

@Composable
private fun androidx.compose.foundation.layout.RowScope.BottomNavItems(
    current: AppDestination,
    refreshBadgeVisible: Boolean,
    onSelect: (AppDestination) -> Unit
) {
    appNavDestinations.forEach { (dest, labelRes, icons) ->
        val selected = current == dest
        NavigationBarItem(
            selected = selected,
            onClick = { onSelect(dest) },
            icon = {
                if (dest == AppDestination.LIBRARY && refreshBadgeVisible) {
                    BadgedBox(badge = { Badge() }) {
                        Icon(
                            imageVector = if (selected) icons.first else icons.second,
                            contentDescription = stringResource(labelRes)
                        )
                    }
                } else {
                    Icon(
                        imageVector = if (selected) icons.first else icons.second,
                        contentDescription = stringResource(labelRes)
                    )
                }
            },
            label = { Text(stringResource(labelRes)) },
            modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.RailNavItems(
    current: AppDestination,
    refreshBadgeVisible: Boolean,
    onSelect: (AppDestination) -> Unit
) {
    appNavDestinations.forEach { (dest, labelRes, icons) ->
        val selected = current == dest
        NavigationRailItem(
            selected = selected,
            onClick = { onSelect(dest) },
            icon = {
                if (dest == AppDestination.LIBRARY && refreshBadgeVisible) {
                    BadgedBox(badge = { Badge() }) {
                        Icon(
                            imageVector = if (selected) icons.first else icons.second,
                            contentDescription = stringResource(labelRes)
                        )
                    }
                } else {
                    Icon(
                        imageVector = if (selected) icons.first else icons.second,
                        contentDescription = stringResource(labelRes)
                    )
                }
            },
            label = { Text(stringResource(labelRes)) },
            modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
        )
    }
}
