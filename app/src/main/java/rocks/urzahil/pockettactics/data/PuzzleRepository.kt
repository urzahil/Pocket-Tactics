package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class PuzzleRepository(
    private val puzzleDao: PuzzleDao,
    private val preferencesStore: PreferencesStore,
    private val downloader: LichessDownloader
) {
    val statsFlow: Flow<DatabaseStats> = puzzleDao.observeStats()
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

    suspend fun getNextUnsolvedPuzzle(
        themes: Set<String>,
        minRating: Int,
        maxRating: Int,
        excludeId: String
    ): PuzzleEntity? {
        val themeList = themes.toList()
        val candidate = if (themeList.isEmpty()) {
            puzzleDao.getRandomUnsolvedPuzzle(minRating, maxRating, excludeId)
        } else {
            puzzleDao.getRandomUnsolvedPuzzleByThemes(themeList, minRating, maxRating, excludeId)
        }
        if (candidate != null) return candidate
        if (excludeId.isNotEmpty()) {
            return if (themeList.isEmpty()) {
                puzzleDao.getRandomUnsolvedPuzzle(minRating, maxRating, "")
            } else {
                puzzleDao.getRandomUnsolvedPuzzleByThemes(themeList, minRating, maxRating, "")
            }
        }
        return null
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
        val imported = downloader.downloadFullDatabase(isRefresh = isRefresh, onProgress = onProgress)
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
        if (puzzleDao.countUnsolved() > 0) {
            preferencesStore.setLastDownloadedAtIfUnset(System.currentTimeMillis())
        }
    }
}
