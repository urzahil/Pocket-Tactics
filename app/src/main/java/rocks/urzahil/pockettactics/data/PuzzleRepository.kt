package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

class PuzzleRepository(
    private val puzzleDao: PuzzleDao,
    private val progressDao: ProgressDao,
    private val preferencesStore: PreferencesStore,
    private val downloader: LichessDownloader,
    private val random: Random = Random.Default,
    private val sparseMatchCap: Int = SPARSE_MATCH_CAP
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
    val solvedHistoryCountFlow: Flow<Int> = progressDao.observeSolvedCount()
    val preferencesFlow: Flow<UserPreferences> = preferencesStore.preferencesFlow
    val historySummaryFlow: Flow<HistorySummary> = progressDao.observeHistorySummary()
    val recentHistoryFlow: Flow<List<RatingHistoryEntity>> = progressDao.observeRecentHistory(RECENT_HISTORY_SIZE)

    /** The rating after each rated attempt, preceded by the rating before the first one. */
    val ratingCurveFlow: Flow<RatingCurve> = progressDao.observeRatingSteps()
        .map { steps -> RatingCurve.of(steps, MAX_CHART_POINTS) }
        .flowOn(Dispatchers.Default)
    val themePerformanceFlow: Flow<List<ThemePerformanceStats>> = progressDao.observeThemePerformance()
    val ratingBoundsFlow: Flow<RatingBounds> = puzzleDao.observeRatingExtremes()
        .map { RatingBounds.fromCatalog(it.lowest, it.highest) }
        .distinctUntilChanged()

    /** Whether the catalog holds any puzzle; answers at once, unlike counting them. */
    val hasCatalogFlow: Flow<Boolean> = puzzleDao.observeHasAnyPuzzle().distinctUntilChanged()

    val hasUnsolvedFlow: Flow<Boolean> = puzzleDao.observeHasUnsolved().distinctUntilChanged()

    /** Whether [observeThemeCounts] is current; while not, [ensureThemeCounts] brings it up to date. */
    val themeCountsReadyFlow: Flow<Boolean> = puzzleDao.observeThemeCountsReady().distinctUntilChanged()

    fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>> =
        puzzleDao.observeThemeCounts(minRating, maxRating)

    private val themeCountsMutex = Mutex()

    /** Serialises rating updates; see [applyRatingUpdate]. */
    private val ratingMutex = Mutex()

    /** Rebuilds the per-theme counts if no complete import wrote them for the current catalog. */
    suspend fun ensureThemeCounts() = themeCountsMutex.withLock {
        if (!puzzleDao.themeCountsReady()) ThemeCountsBuilder(puzzleDao).rebuild()
    }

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
     * A random unsolved puzzle in the filter, other than [excludeId] unless it is the only match,
     * and never one of [skipIds] (puzzles found unplayable this session).
     * Reads forward from a random rowid to the first match, wrapping round to the start, so a
     * load costs about as many rows as lie between two matches rather than the whole catalog.
     * A puzzle that follows a run of non-matching rows is slightly more likely to come up.
     */
    suspend fun getNextUnsolvedPuzzle(
        themes: Set<String>,
        minRating: Int,
        maxRating: Int,
        excludeId: String,
        skipIds: Set<String> = emptySet()
    ): PuzzleEntity? {
        val range = puzzleDao.getRowIdRange()
        val lowest = range.lowest ?: return null
        val highest = range.highest ?: return null
        val pivot = random.nextLong(lowest, highest + 1)
        val themeList = themes.toList()
        val excludeIds = (skipIds + excludeId).toList()

        // Walking rowids is quick only when matches are dense; for a narrow rating band or a rare
        // theme it would read most of the catalog, so those start from an index instead.
        val ratingMatches = puzzleDao.countUnsolvedInRatingCapped(minRating, maxRating, sparseMatchCap)
        if (ratingMatches == 0) return null
        val themeRows = if (themeList.isEmpty() || ratingMatches < sparseMatchCap) {
            -1
        } else {
            puzzleDao.countThemeRowsCapped(themeList, sparseMatchCap)
        }
        if (themeRows == 0) return null

        suspend fun firstMatch(fromRowId: Long, toRowId: Long): PuzzleEntity? = when {
            ratingMatches < sparseMatchCap && themeList.isEmpty() ->
                puzzleDao.findFirstUnsolvedInSparseRating(fromRowId, toRowId, minRating, maxRating, excludeIds)
            ratingMatches < sparseMatchCap ->
                puzzleDao.findFirstUnsolvedInSparseRatingByThemes(
                    fromRowId, toRowId, themeList, minRating, maxRating, excludeIds
                )
            themeList.isEmpty() ->
                puzzleDao.findFirstUnsolvedPuzzle(fromRowId, toRowId, minRating, maxRating, excludeIds)
            themeRows < sparseMatchCap ->
                puzzleDao.findFirstUnsolvedWithRareThemes(
                    fromRowId, toRowId, themeList, minRating, maxRating, excludeIds
                )
            else ->
                puzzleDao.findFirstUnsolvedPuzzleByThemes(
                    fromRowId, toRowId, themeList, minRating, maxRating, excludeIds
                )
        }

        firstMatch(pivot, highest)?.let { return it }
        if (pivot > lowest) firstMatch(lowest, pivot - 1)?.let { return it }

        // Nothing else matches; the excluded puzzle may still be the one left.
        if (excludeId.isEmpty() || excludeId in skipIds) return null
        return puzzleDao.getPuzzleById(excludeId)?.takeIf { puzzle ->
            !puzzle.isSolved &&
                puzzle.rating in minRating..maxRating &&
                (themeList.isEmpty() || puzzle.themeList().any { it in themes })
        }
    }

    /**
     * Records a solved puzzle and, unless it was rated before, rates the solve. Returns the new
     * rating and its change, or null when the solve was not rated.
     */
    suspend fun recordPuzzleSolved(
        puzzle: PuzzleEntity,
        mistakes: Int,
        usedHint: Boolean,
        alreadyRated: Boolean
    ): Pair<Int, Int>? {
        val now = System.currentTimeMillis()
        markPuzzleSolved(puzzle, now, mistakes, usedHint)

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
     * Rates a missed puzzle (a mistake, a hint or the solution revealed) without marking it
     * solved. Returns the new rating and its change, or null if the puzzle was rated before:
     * a missed puzzle can come up again, but it is never rated again.
     */
    suspend fun recordPuzzleFailedAttempt(
        puzzle: PuzzleEntity,
        mistakes: Int,
        usedHint: Boolean
    ): Pair<Int, Int>? {
        return applyRatingUpdate(
            puzzle = puzzle,
            nowEpochMs = System.currentTimeMillis(),
            cleanSolve = false,
            mistakes = mistakes,
            usedHint = usedHint
        )
    }

    /** Whether [puzzleId] was rated before, solved or missed; it is then not rated again. */
    suspend fun hasBeenRated(puzzleId: String): Boolean = progressDao.hasRatingFor(puzzleId)

    /**
     * Brings the rating, peak and streaks up to date with the rating history, which is the record
     * of what was rated. Each rating writes the history first; if the app died before the rating
     * itself was saved, this applies the attempt it missed.
     */
    suspend fun reconcileRating() = ratingMutex.withLock { reconcileRatingLocked() }

    private suspend fun reconcileRatingLocked() {
        val latest = progressDao.latestRatingHistory() ?: return
        val applied = preferencesStore.appliedRatingHistoryId()
        when {
            // Saved by a version that wrote both at once; take them as matching.
            applied == null -> preferencesStore.setAppliedRatingHistoryId(latest.id)
            applied < latest.id -> preferencesStore.recordRatedOutcome(
                newRating = latest.ratingAfter,
                cleanSolve = latest.solvedCleanly,
                historyId = latest.id
            )
        }
    }

    /**
     * Records the solve in the progress ledger first, then flags the catalog row. The two live in
     * different databases; if only the first write lands, the next import's flag sync fixes it.
     */
    suspend fun markPuzzleSolved(puzzle: PuzzleEntity, solvedAtEpochMs: Long, mistakes: Int, usedHint: Boolean) {
        progressDao.insertSolvedRecord(
            SolvedPuzzleEntity(
                puzzleId = puzzle.id,
                solvedAtEpochMs = solvedAtEpochMs,
                mistakes = mistakes,
                usedHint = usedHint,
                rating = puzzle.rating
            )
        )
        puzzleDao.markPuzzleFlagSolved(puzzle.id)
    }

    suspend fun getPuzzleById(puzzleId: String): PuzzleEntity? = puzzleDao.getPuzzleById(puzzleId)

    /** Rates one attempt at [puzzle], unless it was rated before. */
    private suspend fun applyRatingUpdate(
        puzzle: PuzzleEntity,
        nowEpochMs: Long,
        cleanSolve: Boolean,
        mistakes: Int,
        usedHint: Boolean
    ): Pair<Int, Int>? = ratingMutex.withLock {
        // Two attempts rated at once would both start from the same rating, and one change
        // would be lost; the lock also keeps the history and the stored rating in step.
        reconcileRatingLocked()
        if (progressDao.hasRatingFor(puzzle.id)) return@withLock null
        val currentRating = preferencesStore.getCurrentRating()
        val (newRating, delta) = EloRatingCalculator.computeNewRating(
            userRating = currentRating,
            puzzleRating = puzzle.rating,
            solvedCleanly = cleanSolve
        )
        // The history is written first: it is what counts as rated, and reconcileRating
        // applies it to the stored rating if the app dies before the next line.
        val historyId = progressDao.insertRatingHistory(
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
        preferencesStore.recordRatedOutcome(newRating = newRating, cleanSolve = cleanSolve, historyId = historyId)
        newRating to delta
    }

    suspend fun setBoardStyle(style: BoardStyle) = preferencesStore.setBoardStyle(style)

    suspend fun setFilters(minRating: Int, maxRating: Int, themes: Set<String>, matchMyRating: Boolean = false) =
        preferencesStore.setFilters(minRating, maxRating, themes, matchMyRating)

    suspend fun setHideThemesUntilSolved(enabled: Boolean) = preferencesStore.setHideThemesUntilSolved(enabled)

    suspend fun setMoveSounds(enabled: Boolean) = preferencesStore.setMoveSounds(enabled)

    suspend fun setHaptics(enabled: Boolean) = preferencesStore.setHaptics(enabled)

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

        /**
         * Below this many matches a filter counts as sparse. A rowid walk then reads about
         * catalog size / matches rows per pick, over 300 for 6 million puzzles; an index lookup
         * reads at most this many entries.
         */
        internal const val SPARSE_MATCH_CAP = 20_000

        const val RECENT_HISTORY_SIZE = 10

        /** The rating chart draws at most this many points, however long the history grows. */
        const val MAX_CHART_POINTS = 200
    }
}
