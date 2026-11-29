package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlin.random.Random

class PuzzleRepository(
    private val puzzleDao: PuzzleDao,
    private val preferencesStore: PreferencesStore,
    private val downloader: LichessDownloader,
    private val random: Random = Random.Default
) {
    /**
     * Bumped when an import may have changed how many puzzles the catalog holds. Counting every
     * puzzle reads the whole table, so the total is recounted only then, not after every solve or
     * every import batch.
     */
    private val catalogSizeChanges = MutableStateFlow(0)

    val statsFlow: Flow<DatabaseStats> = combine(
        catalogSizeChanges.map { puzzleDao.countPuzzles() },
        puzzleDao.observeSolvedCount()
    ) { total, solved ->
        DatabaseStats(
            totalCount = total,
            unsolvedCount = (total - solved).coerceAtLeast(0),
            solvedCount = solved
        )
    }
    val solvedHistoryCountFlow: Flow<Int> = puzzleDao.observeTotalSolvedHistoryCount()
    val preferencesFlow: Flow<UserPreferences> = preferencesStore.preferencesFlow
    val ratingHistoryFlow: Flow<List<RatingHistoryEntity>> = puzzleDao.observeRatingHistory()
    val themePerformanceFlow: Flow<List<ThemePerformanceStats>> = puzzleDao.observeThemePerformance()
    val ratingBoundsFlow: Flow<RatingBounds> = puzzleDao.observeRatingExtremes()
        .map { RatingBounds.fromCatalog(it.lowest, it.highest) }
        .distinctUntilChanged()

    fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>> =
        puzzleDao.observeThemeCounts(minRating, maxRating)

    fun observeMatchingUnsolvedCount(
        themes: Set<String>,
        minRating: Int,
        maxRating: Int
    ): Flow<Int> {
        return if (themes.isEmpty()) {
            puzzleDao.observeMatchingUnsolvedCount(minRating, maxRating)
        } else {
            puzzleDao.observeMatchingUnsolvedCountByThemes(themes.toList(), minRating, maxRating)
        }
    }

    /**
     * A random unsolved puzzle in the filter, other than [excludeId] unless it is the only match.
     * Reads forward from a random rowid to the first match, wrapping round to the start, so a
     * load costs about as many rows as lie between two matches rather than the whole catalog.
     * A puzzle that follows a run of non-matching rows is slightly more likely to come up.
     */
    suspend fun getNextUnsolvedPuzzle(
        themes: Set<String>,
        minRating: Int,
        maxRating: Int,
        excludeId: String
    ): PuzzleEntity? {
        val range = puzzleDao.getRowIdRange()
        val lowest = range.lowest ?: return null
        val highest = range.highest ?: return null
        val pivot = random.nextLong(lowest, highest + 1)
        val themeList = themes.toList()

        suspend fun firstMatch(fromRowId: Long, toRowId: Long): PuzzleEntity? =
            if (themeList.isEmpty()) {
                puzzleDao.findFirstUnsolvedPuzzle(fromRowId, toRowId, minRating, maxRating, excludeId)
            } else {
                puzzleDao.findFirstUnsolvedPuzzleByThemes(
                    fromRowId, toRowId, themeList, minRating, maxRating, excludeId
                )
            }

        firstMatch(pivot, highest)?.let { return it }
        if (pivot > lowest) firstMatch(lowest, pivot - 1)?.let { return it }

        // Nothing else matches; the excluded puzzle may still be the one left.
        if (excludeId.isEmpty()) return null
        return puzzleDao.getPuzzleById(excludeId)?.takeIf { puzzle ->
            !puzzle.isSolved &&
                puzzle.rating in minRating..maxRating &&
                (themeList.isEmpty() || puzzle.themeList().any { it in themes })
        }
    }

    /**
     * Records a solved puzzle, updates Elo rating & streak, and returns the rating delta.
     */
    suspend fun recordPuzzleSolved(
        puzzle: PuzzleEntity,
        mistakes: Int,
        usedHint: Boolean,
        alreadyRated: Boolean
    ): Pair<Int, Int>? {
        val now = System.currentTimeMillis()
        puzzleDao.markPuzzleSolved(
            puzzleId = puzzle.id,
            solvedAtEpochMs = now,
            mistakes = mistakes,
            usedHint = usedHint,
            rating = puzzle.rating
        )

        if (alreadyRated) return null

        val cleanSolve = mistakes == 0 && !usedHint
        return applyRatingUpdate(
            puzzle = puzzle,
            nowEpochMs = now,
            cleanSolve = cleanSolve,
            mistakes = mistakes,
            usedHint = usedHint
        )
    }

    /**
     * Records a failed/revealed puzzle attempt into the user's Elo rating history without marking it solved.
     */
    suspend fun recordPuzzleFailedAttempt(
        puzzle: PuzzleEntity,
        mistakes: Int,
        usedHint: Boolean
    ): Pair<Int, Int> {
        return applyRatingUpdate(
            puzzle = puzzle,
            nowEpochMs = System.currentTimeMillis(),
            cleanSolve = false,
            mistakes = mistakes,
            usedHint = usedHint
        )
    }

    private suspend fun applyRatingUpdate(
        puzzle: PuzzleEntity,
        nowEpochMs: Long,
        cleanSolve: Boolean,
        mistakes: Int,
        usedHint: Boolean
    ): Pair<Int, Int> {
        val currentRating = preferencesStore.getCurrentRating()
        val (newRating, delta) = EloRatingCalculator.computeNewRating(
            userRating = currentRating,
            puzzleRating = puzzle.rating,
            solvedCleanly = cleanSolve
        )
        puzzleDao.insertRatingHistory(
            RatingHistoryEntity(
                puzzleId = puzzle.id,
                timestampEpochMs = nowEpochMs,
                ratingBefore = currentRating,
                ratingAfter = newRating,
                ratingDelta = delta,
                puzzleRating = puzzle.rating,
                solvedCleanly = cleanSolve,
                usedHint = usedHint,
                mistakes = mistakes,
                primaryTheme = puzzle.primaryThemeKey()
            )
        )
        preferencesStore.recordRatedOutcome(newRating = newRating, cleanSolve = cleanSolve)
        return newRating to delta
    }

    suspend fun setBoardStyle(style: BoardStyle) = preferencesStore.setBoardStyle(style)

    suspend fun setFilters(minRating: Int, maxRating: Int, themes: Set<String>) =
        preferencesStore.setFilters(minRating, maxRating, themes)

    suspend fun downloadFullLichessDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int {
        var lastRecountMs = 0L
        val imported = try {
            downloader.downloadFullDatabase(isRefresh = isRefresh) { progress ->
                val now = System.currentTimeMillis()
                if (progress.isImporting && now - lastRecountMs >= CATALOG_RECOUNT_INTERVAL_MS) {
                    lastRecountMs = now
                    catalogSizeChanges.update { it + 1 }
                }
                onProgress(progress)
            }
        } finally {
            catalogSizeChanges.update { it + 1 }
        }
        if (imported > 0) {
            preferencesStore.setLastDownloadedAt(System.currentTimeMillis())
        }
        return imported
    }

    /**
     * After a stopped or failed download: a first download that stored puzzles counts as
     * downloaded, but an interrupted refresh leaves the refresh reminder as it was.
     */
    suspend fun recordPartialDownload() {
        if (puzzleDao.hasUnsolved()) {
            preferencesStore.setLastDownloadedAtIfUnset(System.currentTimeMillis())
        }
    }

    companion object {
        /** How often the catalog's total is recounted while an import is adding puzzles. */
        const val CATALOG_RECOUNT_INTERVAL_MS = 15_000L
    }
}
