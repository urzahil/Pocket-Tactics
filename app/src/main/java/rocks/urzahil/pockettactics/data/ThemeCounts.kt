package rocks.urzahil.pockettactics.data

/**
 * Tallies unsolved puzzles per theme and rating, for [ThemeRatingCountEntity]. One array of
 * counts per theme keeps a whole catalog in about a megabyte.
 */
class ThemeRatingCounter {
    private val byTheme = HashMap<String, IntArray>()
    // Ratings outside the array, should any appear.
    private val outliers = HashMap<Pair<String, Int>, Int>()

    /** Counts one puzzle; a theme listed twice counts once, as in puzzle_themes. */
    fun add(themes: Iterable<String>, rating: Int) {
        for (theme in themes.toSet()) {
            if (theme.isEmpty()) continue
            if (rating in 0 until MAX_RATING) {
                byTheme.getOrPut(theme) { IntArray(MAX_RATING) }[rating]++
            } else {
                outliers.merge(theme to rating, 1, Int::plus)
            }
        }
    }

    fun addSpaceSeparated(themes: String, rating: Int) =
        add(themes.splitToSequence(' ').asIterable(), rating)

    fun toEntities(): List<ThemeRatingCountEntity> = buildList {
        for ((theme, counts) in byTheme) {
            for (rating in counts.indices) {
                if (counts[rating] > 0) add(ThemeRatingCountEntity(theme, rating, counts[rating]))
            }
        }
        for ((key, count) in outliers) add(ThemeRatingCountEntity(key.first, key.second, count))
    }

    private companion object {
        const val MAX_RATING = 4000
    }
}

/**
 * Rebuilds [ThemeRatingCountEntity] from the catalog, for when no complete import wrote it: after
 * upgrading from a version without it, or after an import that stopped part-way.
 *
 * Reads the puzzles in rowid pages outside any transaction, so solving stays possible meanwhile,
 * then swaps the table in one transaction. It takes about a second per 400,000 puzzles on a
 * desktop, so tens of seconds for the whole catalog on a phone.
 */
class ThemeCountsBuilder(private val puzzleDao: PuzzleDao) {
    suspend fun rebuild() {
        val generation = puzzleDao.catalogGeneration()
        val counter = ThemeRatingCounter()
        var after = 0L
        while (true) {
            val page = puzzleDao.unsolvedRatingThemesAfter(after, PAGE_SIZE)
            if (page.isEmpty()) break
            page.forEach { counter.addSpaceSeparated(it.themes, it.rating) }
            after = page.last().rowId
        }
        puzzleDao.replaceThemeCounts(counter.toEntities(), generation)
    }

    private companion object {
        const val PAGE_SIZE = 5_000
    }
}
