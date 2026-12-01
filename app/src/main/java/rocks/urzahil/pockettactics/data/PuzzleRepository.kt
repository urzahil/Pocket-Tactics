package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/** Downloads and installs the offline puzzle catalog (either prebuilt SQLite or direct CSV). */
interface CatalogDownloader {
    suspend fun downloadFullDatabase(
        isRefresh: Boolean,
        onProgress: suspend (DownloadProgress) -> Unit
    ): Int
}

@OptIn(ExperimentalCoroutinesApi::class)
class PuzzleRepository(
    private val catalogDb: CatalogDatabase,
    private val progressDao: ProgressDao,
    private val preferencesStore: PreferencesStore,
    private val downloader: CatalogDownloader,
    private val updateChecker: CatalogUpdateChecker? = null,
    private val random: Random = Random.Default,
    private val sparseMatchCap: Int = SPARSE_MATCH_CAP
) {
    /** Convenience constructor for unit tests operating on a fixed [PuzzleDao]. */
    constructor(
        puzzleDao: PuzzleDao,
        progressDao: ProgressDao,
        preferencesStore: PreferencesStore,
        downloader: CatalogDownloader,
        updateChecker: CatalogUpdateChecker? = null,
        random: Random = Random.Default,
        sparseMatchCap: Int = SPARSE_MATCH_CAP
    ) : this(
        catalogDb = CatalogDatabase.fixed(puzzleDao),
        progressDao = progressDao,
        preferencesStore = preferencesStore,
        downloader = downloader,
        updateChecker = updateChecker,
        random = random,
        sparseMatchCap = sparseMatchCap
    )

    private fun <T> withDaoFlow(block: (PuzzleDao) -> Flow<T>): Flow<T> =
        catalogDb.daoFlow.flatMapLatest { dao -> if (dao == null) emptyFlow() else block(dao) }

    /**
     * Bumped when an import may have changed how many puzzles the catalog holds. Counting every
     * puzzle reads the whole table, so the total is recounted only then, not after every solve or
     * every import batch.
     */
    private val catalogSizeChanges = MutableStateFlow(0)

    val statsFlow: Flow<DatabaseStats> = withDaoFlow { dao ->
        combine(
            catalogSizeChanges.map { dao.countPuzzles() },
            dao.observeSolvedCount()
        ) { total, solved ->
            DatabaseStats(
                totalCount = total,
                unsolvedCount = (total - solved).coerceAtLeast(0),
                solvedCount = solved
            )
        }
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
    val ratingBoundsFlow: Flow<RatingBounds> = withDaoFlow { it.observeRatingExtremes() }
        .map { RatingBounds.fromCatalog(it.lowest, it.highest) }
        .distinctUntilChanged()

    /** Whether the catalog holds any puzzle; answers at once, unlike counting them. */
    val hasCatalogFlow: Flow<Boolean> = withDaoFlow { it.observeHasAnyPuzzle() }.distinctUntilChanged()

    val hasUnsolvedFlow: Flow<Boolean> = withDaoFlow { it.observeHasUnsolved() }.distinctUntilChanged()

    /** Whether [observeThemeCounts] is current; while not, [ensureThemeCounts] brings it up to date. */
    val themeCountsReadyFlow: Flow<Boolean> = withDaoFlow { it.observeThemeCountsReady() }.distinctUntilChanged()

    fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>> =
        withDaoFlow { it.observeThemeCounts(minRating, maxRating) }

    private val themeCountsMutex = Mutex()

    /** Serialises rating updates; see [applyRatingUpdate]. */
    private val ratingMutex = Mutex()

    /** Coalesces concurrent catalog update checks. */
    private val updateCheckMutex = Mutex()
    private var lastForcedCheckAtMs = 0L

    /**
     * Checks GitHub Releases (`catalog_v7.json`, ~300 bytes) for a newer prebuilt catalog and
     * persists the result so the UI can show an accurate update banner/badge.
     *
     * Runs silently and returns `false` if offline, if no catalog is installed yet, or if a recent
     * check already happened (within 24h for automatic checks, or 60s for forced Library checks).
     */
    suspend fun checkForCatalogUpdate(
        force: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        val checker = updateChecker ?: return false
        return updateCheckMutex.withLock {
            if (!catalogDb.withDao { it.hasAnyPuzzle() }) return@withLock false
            val prefs = preferencesStore.preferencesFlow.first()
            if (!force && !prefs.needsAutomaticUpdateCheck(nowEpochMs)) return@withLock false
            if (force && lastForcedCheckAtMs > 0L &&
                (nowEpochMs - lastForcedCheckAtMs) < MANUAL_UPDATE_CHECK_COOLDOWN_MS
            ) {
                return@withLock false
            }
            val manifest = checker.fetchLatestManifest() ?: return@withLock false
            if (force) lastForcedCheckAtMs = nowEpochMs
            preferencesStore.recordRemoteCatalogCheck(
                remoteSha256 = manifest.sha256,
                remoteBuiltAtEpochMs = manifest.builtAtEpochMs,
                checkedAtEpochMs = nowEpochMs
            )
            true
        }
    }

    /** Rebuilds the per-theme counts if no complete import wrote them for the current catalog. */
    suspend fun ensureThemeCounts() = themeCountsMutex.withLock {
        catalogDb.withDao { dao ->
            if (!dao.themeCountsReady()) ThemeCountsBuilder(dao).rebuild()
        }
    }

    fun observeMatchingUnsolvedCount(
        themes: Set<String>,
        minRating: Int,
        maxRating: Int
    ): Flow<Int> = withDaoFlow { dao ->
        when {
            themes.isEmpty() -> dao.observeMatchingUnsolvedCount(minRating, maxRating)
            themes.size == 1 -> {
                val singleTheme = themes.first()
                dao.observeThemeCountsReady().flatMapLatest { ready ->
                    if (ready) {
                        dao.observeMatchingUnsolvedCountForTheme(singleTheme, minRating, maxRating)
                    } else {
                        observeMatchingByThemeMask(dao, themes, minRating, maxRating)
                    }
                }
            }
            else -> observeMatchingByThemeMask(dao, themes, minRating, maxRating)
        }
    }

    private fun observeMatchingByThemeMask(
        dao: PuzzleDao,
        themes: Set<String>,
        minRating: Int,
        maxRating: Int
    ): Flow<Int> = dao.observeThemeDict().flatMapLatest { dict ->
        val bits = dict.asSequence().filter { it.theme in themes }.map { it.bitIndex }.toList()
        val mask = ThemeBits.maskOf(bits)
        if (mask.isEmpty) {
            flowOf(0)
        } else {
            dao.observeMatchingUnsolvedCountByThemeMask(mask.lo, mask.hi, minRating, maxRating)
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
    ): PuzzleEntity? = catalogDb.withDao { dao ->
        val range = dao.getRowIdRange()
        val lowest = range.lowest ?: return@withDao null
        val highest = range.highest ?: return@withDao null
        val pivot = random.nextLong(lowest, highest + 1)
        val themeList = themes.toList()
        val excludeIds = (skipIds + excludeId).toList()

        // Walking rowids is quick only when matches are dense; for a narrow rating band or rare
        // themes it would read most of the catalog, so those start from an index instead.
        val ratingMatches = dao.countUnsolvedInRatingCapped(minRating, maxRating, sparseMatchCap)
        if (ratingMatches == 0) return@withDao null

        val dictEntries = if (themeList.isEmpty()) emptyList() else dao.getThemeDictByNames(themeList)
        if (themeList.isNotEmpty() && dictEntries.isEmpty()) return@withDao null

        val mask = ThemeBits.maskOf(dictEntries.map { it.bitIndex })
        val allRare = dictEntries.isNotEmpty() && dictEntries.all { it.isRare }
        val rareThemeIds = if (allRare) dictEntries.map { it.bitIndex } else emptyList()

        suspend fun firstMatch(fromRowId: Long, toRowId: Long): PuzzleEntity? = when {
            ratingMatches < sparseMatchCap && themeList.isEmpty() ->
                dao.findFirstUnsolvedInSparseRating(fromRowId, toRowId, minRating, maxRating, excludeIds)
            ratingMatches < sparseMatchCap ->
                dao.findFirstUnsolvedInSparseRatingByThemeMask(
                    fromRowId, toRowId, mask.lo, mask.hi, minRating, maxRating, excludeIds
                )
            themeList.isEmpty() ->
                dao.findFirstUnsolvedPuzzle(fromRowId, toRowId, minRating, maxRating, excludeIds)
            allRare ->
                dao.findFirstUnsolvedWithRareThemes(
                    fromRowId, toRowId, rareThemeIds, minRating, maxRating, excludeIds
                )
            else ->
                dao.findFirstUnsolvedPuzzleByThemeMask(
                    fromRowId, toRowId, mask.lo, mask.hi, minRating, maxRating, excludeIds
                )
        }

        firstMatch(pivot, highest)?.let { return@withDao it }
        if (pivot > lowest) firstMatch(lowest, pivot - 1)?.let { return@withDao it }

        // Nothing else matches; the excluded puzzle may still be the one left.
        if (excludeId.isEmpty() || excludeId in skipIds) return@withDao null
        dao.getPuzzleById(excludeId)?.takeIf { puzzle ->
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
        catalogDb.withDao { it.markPuzzleFlagSolved(puzzle.id) }
    }

    suspend fun getPuzzleById(puzzleId: String): PuzzleEntity? =
        catalogDb.withDao { it.getPuzzleById(puzzleId) }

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
        var alreadyUpToDate = false
        val imported = try {
            downloader.downloadFullDatabase(isRefresh = isRefresh) { progress ->
                if (progress.alreadyUpToDate) alreadyUpToDate = true
                onProgress(progress)
            }
        } finally {
            catalogSizeChanges.update { it + 1 }
        }
        if (imported > 0 && !alreadyUpToDate) {
            preferencesStore.setLastDownloadedAt(System.currentTimeMillis())
        }
        return imported
    }

    /**
     * After a stopped or failed download: a first download that stored puzzles counts as
     * downloaded, but an interrupted refresh leaves the refresh reminder as it was.
     */
    suspend fun recordPartialDownload() {
        if (catalogDb.withDao { it.hasUnsolved() }) {
            preferencesStore.setLastDownloadedAtIfUnset(System.currentTimeMillis())
        }
    }

    companion object {
        /**
         * Below this many matches a filter counts as sparse. A rowid walk then reads about
         * catalog size / matches rows per pick, over 300 for 6 million puzzles; an index lookup
         * reads at most this many entries.
         */
        internal const val SPARSE_MATCH_CAP = 20_000

        const val RECENT_HISTORY_SIZE = 10

        /** The rating chart draws at most this many points, however long the history grows. */
        const val MAX_CHART_POINTS = 200

        /** Minimum gap between forced checks triggered by switching to the Library tab. */
        const val MANUAL_UPDATE_CHECK_COOLDOWN_MS = 60_000L
    }
}
