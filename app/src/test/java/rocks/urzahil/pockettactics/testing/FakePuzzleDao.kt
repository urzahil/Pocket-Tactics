package rocks.urzahil.pockettactics.testing

import kotlinx.coroutines.flow.Flow
import rocks.urzahil.pockettactics.data.CatalogMetaEntity
import rocks.urzahil.pockettactics.data.PuzzleDao
import rocks.urzahil.pockettactics.data.PuzzleEntity
import rocks.urzahil.pockettactics.data.PuzzleThemeEntity
import rocks.urzahil.pockettactics.data.RatingExtremes
import rocks.urzahil.pockettactics.data.RatingThemesRow
import rocks.urzahil.pockettactics.data.RowIdRange
import rocks.urzahil.pockettactics.data.SolvedLedger
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemeRatingCountEntity

/**
 * In-memory [PuzzleDao] covering the import paths, for plain JVM tests. zstd-jni's native code
 * does not run under Robolectric, so the downloader is tested without Room; PuzzleDaoTest covers
 * the real SQL of the same operations.
 */
class FakePuzzleDao : PuzzleDao {
    val puzzles = linkedMapOf<String, PuzzleEntity>()
    val themes = mutableSetOf<PuzzleThemeEntity>()

    /** How many batches asked to replace the themes of their rows. */
    var themeReplacements = 0

    /** Thrown by the next batch insert, e.g. to simulate a full disk. */
    var failNextInsert: Exception? = null

    val themeCounts = mutableListOf<ThemeRatingCountEntity>()
    val meta = mutableMapOf<String, Long>()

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

    override suspend fun insertPuzzleThemes(themes: List<PuzzleThemeEntity>) {
        this.themes += themes
    }

    override suspend fun deleteThemesFor(puzzleIds: List<String>) {
        themes.removeAll { it.puzzleId in puzzleIds }
    }

    override suspend fun insertBatchWithThemes(
        puzzles: List<PuzzleEntity>,
        themes: List<PuzzleThemeEntity>,
        replaceThemes: Boolean
    ) {
        failNextInsert?.let { failNextInsert = null; throw it }
        if (replaceThemes) themeReplacements++
        super.insertBatchWithThemes(puzzles, themes, replaceThemes)
    }

    override suspend fun markSolved(puzzleIds: List<String>) {
        puzzleIds.forEach { id -> puzzles.computeIfPresent(id) { _, p -> p.copy(isSolved = true) } }
    }

    override suspend fun deleteThemesOfOtherImports(currentImportId: Long) {
        val stale = puzzles.values.filter { it.importId != currentImportId }.map { it.id }.toSet()
        themes.removeAll { it.puzzleId in stale }
    }

    override suspend fun deletePuzzlesOfOtherImports(currentImportId: Long): Int {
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
    override fun observeMatchingUnsolvedCount(minRating: Int, maxRating: Int): Flow<Int> = unused()
    override fun observeMatchingUnsolvedCountByThemes(themes: List<String>, minRating: Int, maxRating: Int): Flow<Int> = unused()
    override suspend fun getRowIdRange(): RowIdRange = unused()
    override suspend fun findFirstUnsolvedPuzzle(fromRowId: Long, toRowId: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedPuzzleByThemes(fromRowId: Long, toRowId: Long, themes: List<String>, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun countUnsolvedInRatingCapped(minRating: Int, maxRating: Int, cap: Int): Int = unused()
    override suspend fun countThemeRowsCapped(themes: List<String>, cap: Int): Int = unused()
    override suspend fun findFirstUnsolvedInSparseRating(fromRowId: Long, toRowId: Long, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedInSparseRatingByThemes(fromRowId: Long, toRowId: Long, themes: List<String>, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedWithRareThemes(fromRowId: Long, toRowId: Long, themes: List<String>, minRating: Int, maxRating: Int, excludeIds: List<String>): PuzzleEntity? = unused()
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
