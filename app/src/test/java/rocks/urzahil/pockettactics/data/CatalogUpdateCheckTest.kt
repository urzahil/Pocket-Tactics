package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import rocks.urzahil.pockettactics.testing.FakePuzzleDao
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore

class CatalogUpdateCheckTest {

    private class FakeUpdateChecker(var manifest: PrebuiltCatalogManifest?) : CatalogUpdateChecker {
        var calls = 0
        override suspend fun fetchLatestManifest(): PrebuiltCatalogManifest? {
            calls++
            return manifest
        }
    }

    private fun manifest(shaChar: Char, builtAtMs: Long) = PrebuiltCatalogManifest(
        schemaVersion = AppDatabase.SCHEMA_VERSION,
        identityHash = "hash",
        sha256 = shaChar.toString().repeat(64),
        compressedBytes = 1_000L,
        uncompressedBytes = 4_000L,
        puzzleCount = 100,
        builtAtEpochMs = builtAtMs
    )

    private fun repo(
        dao: FakePuzzleDao,
        prefs: PreferencesStore,
        checker: CatalogUpdateChecker
    ): PuzzleRepository {
        val progressDao = object : ProgressDao by FakeProgressDaoStub() {}
        return PuzzleRepository(
            catalogDb = CatalogDatabase.fixed(dao),
            progressDao = progressDao,
            preferencesStore = prefs,
            downloader = object : CatalogDownloader {
                override suspend fun downloadFullDatabase(
                    isRefresh: Boolean,
                    onProgress: suspend (DownloadProgress) -> Unit
                ): Int = 0
            },
            updateChecker = checker
        )
    }

    @Test
    fun `skips check when catalog is empty, throttles automatic checks to 24h and respects forced cooldown`() = runTest {
        val dao = FakePuzzleDao()
        val prefs = PreferencesStore(InMemoryPreferencesDataStore())
        val day0 = 1_750_000_000_000L
        val checker = FakeUpdateChecker(manifest('a', day0))
        val repository = repo(dao, prefs, checker)

        // Empty catalog: never hits GitHub.
        assertFalse(repository.checkForCatalogUpdate(force = false, nowEpochMs = day0))
        assertEquals(0, checker.calls)

        // Populate catalog and install v1.
        dao.puzzles["0000D"] = PuzzleEntity("0000D", "fen", "e2e4 e7e5", 1500, "endgame", "")
        prefs.recordInstalledPrebuiltCatalog('a'.toString().repeat(64), day0, checkedAtEpochMs = day0)

        // Within 24h: automatic check skips.
        checker.manifest = manifest('b', day0 + 3_600_000L)
        assertFalse(repository.checkForCatalogUpdate(force = false, nowEpochMs = day0 + 3_600_000L))
        assertEquals(0, checker.calls)

        // Forced check (opening Library): fetches immediately and detects newer build.
        assertTrue(repository.checkForCatalogUpdate(force = true, nowEpochMs = day0 + 3_600_000L))
        assertEquals(1, checker.calls)
        assertTrue(prefs.preferencesFlow.first().hasRemoteCatalogUpdate())

        // Another forced check within 60s cooldown is skipped.
        assertFalse(repository.checkForCatalogUpdate(force = true, nowEpochMs = day0 + 3_600_000L + 10_000L))
        assertEquals(1, checker.calls)

        // After 24h: automatic check runs again.
        val day2 = day0 + 2L * UserPreferences.ONE_DAY_MS
        assertTrue(repository.checkForCatalogUpdate(force = false, nowEpochMs = day2))
        assertEquals(2, checker.calls)

        // Offline check returns false without clearing previously detected remote update.
        checker.manifest = null
        assertFalse(repository.checkForCatalogUpdate(force = true, nowEpochMs = day2 + 120_000L))
        assertEquals(3, checker.calls)
        assertTrue(prefs.preferencesFlow.first().hasRemoteCatalogUpdate())

        // A failed forced check still starts the cooldown, so offline Library visits don't retry.
        assertFalse(repository.checkForCatalogUpdate(force = true, nowEpochMs = day2 + 130_000L))
        assertEquals(3, checker.calls)
    }

    private open class FakeProgressDaoStub : ProgressDao {
        override suspend fun insertSolvedRecord(record: SolvedPuzzleEntity) = unused()
        override suspend fun insertRatingHistory(entry: RatingHistoryEntity): Long = unused()
        override suspend fun hasRatingFor(puzzleId: String): Boolean = unused()
        override suspend fun latestRatingHistory(): RatingHistoryEntity? = unused()
        override fun insertMovedSolvedRecords(records: List<SolvedPuzzleEntity>) = unused()
        override fun insertMovedRatingHistory(entries: List<RatingHistoryEntity>) = unused()
        override fun observeSolvedCount() = kotlinx.coroutines.flow.emptyFlow<Int>()
        override suspend fun allSolvedIds(): List<String> = unused()
        override fun observeHistorySummary() = kotlinx.coroutines.flow.emptyFlow<HistorySummary>()
        override fun observeRecentHistory(limit: Int) = kotlinx.coroutines.flow.emptyFlow<List<RatingHistoryEntity>>()
        override fun observeRatingSteps() = kotlinx.coroutines.flow.emptyFlow<List<RatingStep>>()
        override fun observeThemePerformance() = kotlinx.coroutines.flow.emptyFlow<List<ThemePerformanceStats>>()
        private fun unused(): Nothing = throw UnsupportedOperationException()
    }
}
