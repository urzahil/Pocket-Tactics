package rocks.urzahil.pockettactics.testing

import kotlinx.coroutines.flow.Flow
import rocks.urzahil.pockettactics.data.CatalogMetaEntity
import rocks.urzahil.pockettactics.data.PuzzleDao
import rocks.urzahil.pockettactics.data.PuzzleEntity
import rocks.urzahil.pockettactics.data.RatingExtremes
import rocks.urzahil.pockettactics.data.RatingThemesRow
import rocks.urzahil.pockettactics.data.RowIdRange
import rocks.urzahil.pockettactics.data.SolvedLedger
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemeDictEntity
import rocks.urzahil.pockettactics.data.ThemeRatingCountEntity

/**
 * In-memory [PuzzleDao] covering the import paths, for plain JVM tests. zstd-jni's native code
 * does not run under Robolectric, so the downloader is tested without Room; PuzzleDaoTest covers
 * the real SQL of the same operations.
 */
class FakePuzzleDao : PuzzleDao {
    val puzzles = linkedMapOf<String, PuzzleEntity>()
    val themeDict = linkedMapOf<Int, ThemeDictEntity>()
    val rareThemes = mutableSetOf<Pair<Int, String>>()

    /** Thrown by the next batch insert, e.g. to simulate a full disk. */
    var failNextInsert: Exception? = null

    val themeCounts = mutableListOf<ThemeRatingCountEntity>()
    val meta = mutableMapOf<String, Long>()

    /** How many times [pruneCatalogToImport] was called. */
    var pruneCalls = 0

    override suspend fun bumpCatalogGeneration() {
        meta[PuzzleDao.KEY_CATALOG_GENERATION] = catalogGeneration() + 1
    }

    override suspend fun catalogGeneration(): Long = meta[PuzzleDao.KEY_CATALOG_GENERATION] ?: 0L

    override suspend fun themeCountsReady(): Boolean =
        (meta[PuzzleDao.KEY_THEME_COUNTS_FOR] ?: -1L) == catalogGeneration()

    override suspend fun clearThemeCounts() = themeCounts.clear()

    override suspend fun insertThemeCounts(counts: List<ThemeRatingCountEntity>) {
        themeCounts += counts
    }

    override suspend fun insertCatalogMeta(entry: CatalogMetaEntity) {
        meta[entry.key] = entry.value
    }

    override suspend fun insertPuzzles(puzzles: List<PuzzleEntity>) {
        puzzles.forEach { this.puzzles[it.id] = it }
    }

    override suspend fun getAllThemeDict(): List<ThemeDictEntity> =
        themeDict.values.sortedBy { it.bitIndex }

    override suspend fun getThemeDictByNames(themes: List<String>): List<ThemeDictEntity> =
        themeDict.values.filter { it.theme in themes }

    override suspend fun insertThemeDict(entries: List<ThemeDictEntity>) {
        for (entry in entries) {
            themeDict.putIfAbsent(entry.bitIndex, entry)
        }
    }

    override suspend fun clearRareThemeFlags() {
        themeDict.replaceAll { _, e -> e.copy(isRare = false) }
    }

    override suspend fun markRareThemeFlags(rareBitIndices: List<Int>) {
        val set = rareBitIndices.toSet()
        themeDict.replaceAll { bit, e -> if (bit in set) e.copy(isRare = true) else e }
    }

    override suspend fun clearRarePuzzleThemes() {
        rareThemes.clear()
    }

    override suspend fun populateRareTheme(bitIndex: Int) {
        val theme = themeDict[bitIndex]?.theme ?: return
        for (puzzle in puzzles.values) {
            if (theme in puzzle.themeList()) rareThemes += bitIndex to puzzle.id
        }
    }

    override suspend fun insertBatch(
        puzzles: List<PuzzleEntity>,
        newThemeDictEntries: List<ThemeDictEntity>
    ) {
        failNextInsert?.let { failNextInsert = null; throw it }
        super.insertBatch(puzzles, newThemeDictEntries)
    }

    override suspend fun markSolved(puzzleIds: List<String>) {
        puzzleIds.forEach { id -> puzzles.computeIfPresent(id) { _, p -> p.copy(isSolved = true) } }
    }

    override suspend fun deletePuzzlesOfOtherImports(currentImportId: Long): Int {
        pruneCalls++
        val stale = puzzles.values.filter { it.importId != currentImportId }.map { it.id }
        stale.forEach(puzzles::remove)
        return stale.size
    }

    override suspend fun markPuzzleFlagSolved(puzzleId: String) = markSolved(listOf(puzzleId))

    override suspend fun hasUnsolved(): Boolean = puzzles.values.any { !it.isSolved }
    override suspend fun hasAnyPuzzle(): Boolean = puzzles.isNotEmpty()

    override suspend fun countPuzzles(): Int = puzzles.size
    override suspend fun countSolved(): Int = puzzles.values.count { it.isSolved }
    override suspend fun solvedRatingThemes(): List<RatingThemesRow> = unused()
    override fun observeSolvedCount(): Flow<Int> = unused()
    override fun observeRatingExtremes(): Flow<RatingExtremes> = unused()
    override fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>> = unused()
    override fun observeMatchingUnsolvedCountForTheme(theme: String, minRating: Int, maxRating: Int): Flow<Int> = unused()
    override fun observeMatchingUnsolvedCount(minRating: Int, maxRating: Int): Flow<Int> = unused()
    override fun observeMatchingUnsolvedCountByThemeMask(maskLo: Long, maskHi: Long, minRating: Int, maxRating: Int): Flow<Int> = unused()
    override fun observeThemeDict(): Flow<List<ThemeDictEntity>> = unused()
    override suspend fun getRowIdRange(): RowIdRange = unused()
    override suspend fun findFirstUnsolvedPuzzle(fromRowId: Long, toRowId: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedPuzzleByThemeMask(fromRowId: Long, toRowId: Long, maskLo: Long, maskHi: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun countUnsolvedInRatingCapped(minRating: Int, maxRating: Int, cap: Int): Int = unused()
    override suspend fun findFirstUnsolvedInSparseRating(fromRowId: Long, toRowId: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedInSparseRatingByThemeMask(fromRowId: Long, toRowId: Long, maskLo: Long, maskHi: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedWithRareThemes(fromRowId: Long, toRowId: Long, themeIds: List<Int>, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun getPuzzleById(puzzleId: String): PuzzleEntity? = puzzles[puzzleId]
    override fun observeThemeCountsReady(): Flow<Boolean> = unused()
    override suspend fun unsolvedRatingThemesAfter(afterRowId: Long, limit: Int): List<RatingThemesRow> = unused()
    override fun observeHasAnyPuzzle(): Flow<Boolean> = unused()
    override fun observeHasUnsolved(): Flow<Boolean> = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not needed by the import tests")
}

/** An in-memory solved ledger standing in for the progress database. */
class FakeSolvedLedger : SolvedLedger {
    val solved = linkedSetOf<String>()

    override suspend fun solvedAmong(puzzleIds: List<String>): Set<String> =
        puzzleIds.filterTo(mutableSetOf()) { it in solved }

    override suspend fun allSolvedIds(): List<String> = solved.toList()
}
