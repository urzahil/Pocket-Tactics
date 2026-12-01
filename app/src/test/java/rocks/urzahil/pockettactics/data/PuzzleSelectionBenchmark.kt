package rocks.urzahil.pockettactics.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore
import rocks.urzahil.pockettactics.testing.inMemoryDatabase
import rocks.urzahil.pockettactics.testing.inMemoryProgressDatabase
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.system.measureNanoTime

/**
 * Times [PuzzleRepository.getNextUnsolvedPuzzle] across the filters that stress its strategies,
 * reporting the median and worst pick. It builds a synthetic catalog, so it only runs on request:
 *
 *     PUZZLE_SELECTION_BENCHMARK=300000 ./gradlew :app:testDebugUnitTest --tests '*PuzzleSelectionBenchmark*'
 *
 * The value is the catalog size. Desktop timings are far below a phone's; compare the scenarios
 * with each other, and run with a catalog well above [PuzzleRepository.SPARSE_MATCH_CAP] matches
 * per filter so the dense strategies are exercised.
 */
@RunWith(RobolectricTestRunner::class)
class PuzzleSelectionBenchmark {

    private val size = System.getenv("PUZZLE_SELECTION_BENCHMARK")?.toIntOrNull() ?: 0
    private val db = inMemoryDatabase()
    private val dao = db.puzzleDao()
    private val progressDb = inMemoryProgressDatabase()

    @Before
    fun requested() = assumeTrue("set PUZZLE_SELECTION_BENCHMARK to the catalog size to run", size > 0)

    @After
    fun tearDown() {
        db.close()
        progressDb.close()
    }

    /**
     * Ratings spread over 600-2800. Theme "common" is on 30% of puzzles, "medium" on 5%, "rare" on
     * 0.1%. "skewed" is on 10%, all rated 2500+ but for five puzzles at 1000-1100: with the dense
     * 1000-1400 band, both filters look dense on their own while their intersection is tiny.
     */
    private fun catalog(encoder: ThemeBitEncoder): List<PuzzleEntity> {
        val random = Random(42)
        var skewedInBand = 0
        return List(size) { i ->
            val id = "P$i"
            val themes = buildList {
                if (random.nextInt(100) < 30) add("common")
                if (random.nextInt(100) < 5) add("medium")
                if (random.nextInt(1000) < 1) add("rare")
                if (random.nextInt(100) < 10) add("skewed")
            }
            val rating = when {
                "skewed" in themes && skewedInBand < 5 && i % 997 == 0 -> 1000 + random.nextInt(100).also { skewedInBand++ }
                "skewed" in themes -> 2500 + random.nextInt(300)
                else -> 600 + random.nextInt(2200)
            }
            val mask = encoder.encode(themes)
            PuzzleEntity(
                id = id,
                fen = "4k3/8/8/8/8/8/8/4K3 w - - 0 1",
                moves = "e1e2 e8e7",
                rating = rating,
                themes = themes.joinToString(" "),
                gameUrl = "",
                isSolved = false,
                importId = 1L,
                themeMaskLo = mask.lo,
                themeMaskHi = mask.hi
            )
        }
    }

    private class Scenario(val name: String, val themes: Set<String>, val min: Int, val max: Int)

    @Test
    fun `selection time per filter`() = runBlocking {
        val encoder = ThemeBitEncoder()
        val rows = catalog(encoder)
        val dictEntries = encoder.drainNewEntries()
        rows.chunked(LichessDownloader.BATCH_SIZE).forEachIndexed { idx, batch ->
            dao.insertBatch(batch, if (idx == 0) dictEntries else emptyList())
        }
        encoder.allBitIndices()["rare"]?.let { rareBit -> dao.rebuildRareThemes(listOf(rareBit)) }
        val repository = PuzzleRepository(
            catalogDb = CatalogDatabase.fixed(dao),
            progressDao = progressDb.progressDao(),
            preferencesStore = PreferencesStore(InMemoryPreferencesDataStore()),
            downloader = LichessDownloader(
                CatalogDatabase.fixed(dao),
                SolvedLedger.of(progressDb.progressDao()),
                archiveDir = createTempDirectory("archive").toFile()
            ),
            random = Random(7)
        )

        val scenarios = listOf(
            Scenario("all puzzles", emptySet(), 0, 4000),
            Scenario("narrow rating range", emptySet(), 1500, 1502),
            Scenario("rare theme", setOf("rare"), 0, 4000),
            Scenario("several themes", setOf("medium", "rare", "common"), 1200, 1800),
            Scenario("dense band, dense theme, tiny overlap", setOf("skewed"), 1000, 1400)
        )
        println("Catalog of $size puzzles; milliseconds per pick (median / worst of $PICKS)")
        scenarios.forEach { report(repository, it) }

        // 90% solved: the unsolved rest is thinner everywhere.
        dao.markAllSolved(rows.map { it.id }.filterIndexed { i, _ -> i % 10 != 0 })
        println("With 90% solved:")
        scenarios.forEach { report(repository, it) }

        // Almost exhausted: a handful of matches left in the whole catalog.
        dao.markAllSolved(rows.map { it.id }.filterIndexed { i, _ -> i % 10 == 0 && i % 50_000 != 0 })
        println("With all but ${(size + 49_999) / 50_000} solved:")
        report(repository, Scenario("all puzzles", emptySet(), 0, 4000))
    }

    private suspend fun report(repository: PuzzleRepository, scenario: Scenario) {
        var excludeId = ""
        val times = List(PICKS) {
            measureNanoTime {
                excludeId = repository.getNextUnsolvedPuzzle(scenario.themes, scenario.min, scenario.max, excludeId)
                    ?.id.orEmpty()
            } / 1_000_000.0
        }.sorted()
        println("  %-40s %8.2f / %8.2f".format(scenario.name, times[times.size / 2], times.last()))
    }

    private companion object {
        const val PICKS = 25
    }
}
