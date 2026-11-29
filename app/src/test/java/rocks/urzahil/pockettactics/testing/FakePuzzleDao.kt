package rocks.urzahil.pockettactics.testing

import kotlinx.coroutines.flow.Flow
import rocks.urzahil.pockettactics.data.PuzzleDao
import rocks.urzahil.pockettactics.data.PuzzleEntity
import rocks.urzahil.pockettactics.data.PuzzleThemeEntity
import rocks.urzahil.pockettactics.data.RatingExtremes
import rocks.urzahil.pockettactics.data.RatingHistoryEntity
import rocks.urzahil.pockettactics.data.RowIdRange
import rocks.urzahil.pockettactics.data.SolvedPuzzleEntity
import rocks.urzahil.pockettactics.data.ThemeCount
import rocks.urzahil.pockettactics.data.ThemePerformanceStats

/**
 * In-memory [PuzzleDao] covering the import paths, for plain JVM tests. zstd-jni's native code
 * does not run under Robolectric, so the downloader is tested without Room; PuzzleDaoTest covers
 * the real SQL of the same operations.
 */
class FakePuzzleDao : PuzzleDao {
    val puzzles = linkedMapOf<String, PuzzleEntity>()
    val themes = mutableSetOf<PuzzleThemeEntity>()
    val solved = linkedMapOf<String, SolvedPuzzleEntity>()

    override suspend fun insertPuzzles(puzzles: List<PuzzleEntity>) {
        puzzles.forEach { this.puzzles[it.id] = it }
    }

    override suspend fun insertPuzzleThemes(themes: List<PuzzleThemeEntity>) {
        this.themes += themes
    }

    override suspend fun deleteThemesFor(puzzleIds: List<String>) {
        themes.removeAll { it.puzzleId in puzzleIds }
    }

    override suspend fun restoreSolvedFlagsFor(puzzleIds: List<String>) {
        puzzleIds.filter { it in solved }.forEach { id -> puzzles.computeIfPresent(id) { _, p -> p.copy(isSolved = true) } }
    }

    override suspend fun syncSolvedFlagsFromHistory() = restoreSolvedFlagsFor(puzzles.keys.toList())

    override suspend fun deleteThemesOfOtherImports(currentImportId: Long) {
        val stale = puzzles.values.filter { it.importId != currentImportId }.map { it.id }.toSet()
        themes.removeAll { it.puzzleId in stale }
    }

    override suspend fun deletePuzzlesOfOtherImports(currentImportId: Long): Int {
        val stale = puzzles.values.filter { it.importId != currentImportId }.map { it.id }
        stale.forEach(puzzles::remove)
        return stale.size
    }

    override suspend fun insertSolvedRecord(record: SolvedPuzzleEntity) {
        solved[record.puzzleId] = record
    }

    override suspend fun markPuzzleFlagSolved(puzzleId: String) {
        puzzles.computeIfPresent(puzzleId) { _, p -> p.copy(isSolved = true) }
    }

    override suspend fun hasUnsolved(): Boolean = puzzles.values.any { !it.isSolved }

    override suspend fun countPuzzles(): Int = puzzles.size
    override fun observeSolvedCount(): Flow<Int> = unused()
    override fun observeRatingExtremes(): Flow<RatingExtremes> = unused()
    override fun observeTotalSolvedHistoryCount(): Flow<Int> = unused()
    override fun observeThemeCounts(minRating: Int, maxRating: Int): Flow<List<ThemeCount>> = unused()
    override fun observeMatchingUnsolvedCount(minRating: Int, maxRating: Int): Flow<Int> = unused()
    override fun observeMatchingUnsolvedCountByThemes(themes: List<String>, minRating: Int, maxRating: Int): Flow<Int> = unused()
    override suspend fun getRowIdRange(): RowIdRange = unused()
    override suspend fun findFirstUnsolvedPuzzle(fromRowId: Long, toRowId: Long, minRating: Int, maxRating: Int, excludeId: String): PuzzleEntity? = unused()
    override suspend fun findFirstUnsolvedPuzzleByThemes(fromRowId: Long, toRowId: Long, themes: List<String>, minRating: Int, maxRating: Int, excludeId: String): PuzzleEntity? = unused()
    override suspend fun getPuzzleById(puzzleId: String): PuzzleEntity? = puzzles[puzzleId]
    override suspend fun insertRatingHistory(entry: RatingHistoryEntity) = unused()
    override fun observeRatingHistory(): Flow<List<RatingHistoryEntity>> = unused()
    override fun observeThemePerformance(): Flow<List<ThemePerformanceStats>> = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not needed by the import tests")
}
