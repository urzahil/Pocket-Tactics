package rocks.urzahil.pockettactics.data

import java.util.BitSet

/**
 * Tallies unsolved puzzles per theme and rating, for [ThemeRatingCountEntity]. One array of
 * counts per theme keeps a whole catalog in about a megabyte.
 */
class ThemeRatingCounter {
    private val byTheme = HashMap<String, IntArray>()
    // Ratings outside the array, should any appear.
    private val outliers = HashMap<Pair<String, Int>, Int>()

    /** Counts one puzzle; a theme listed twice counts once. */
    fun addSpaceSeparated(themes: String, rating: Int) {
        if (themes.isEmpty()) return
        val len = themes.length
        var start = 0
        var seenCount = 0
        var firstTheme: String? = null
        var seenList: ArrayList<String>? = null
        while (start < len) {
            while (start < len && themes[start] == ' ') start++
            if (start >= len) break
            var end = themes.indexOf(' ', start)
            if (end < 0) end = len
            val token = themes.substring(start, end)
            val isDuplicate = when {
                seenCount == 0 -> {
                    firstTheme = token
                    seenCount = 1
                    false
                }
                seenCount == 1 -> {
                    if (token == firstTheme) {
                        true
                    } else {
                        seenList = ArrayList<String>(6).apply {
                            add(firstTheme!!)
                            add(token)
                        }
                        seenCount = 2
                        false
                    }
                }
                else -> {
                    val list = seenList!!
                    if (token in list) {
                        true
                    } else {
                        list.add(token)
                        false
                    }
                }
            }
            if (!isDuplicate) count(token, rating)
            start = end + 1
        }
    }

    private fun count(theme: String, rating: Int) {
        if (rating in 0 until MAX_RATING) {
            byTheme.getOrPut(theme) { IntArray(MAX_RATING) }[rating]++
        } else {
            outliers.merge(theme to rating, 1, Int::plus)
        }
    }

    private fun countOf(theme: String, rating: Int): Int =
        if (rating in 0 until MAX_RATING) byTheme[theme]?.get(rating) ?: 0 else outliers[theme to rating] ?: 0

    /** Total counted puzzles per theme across all ratings, used to identify rare themes. */
    fun totalByTheme(): Map<String, Int> {
        val totals = HashMap<String, Int>(byTheme.size + outliers.size)
        for ((theme, counts) in byTheme) {
            var sum = 0
            for (c in counts) sum += c
            if (sum > 0) totals[theme] = sum
        }
        for ((key, total) in outliers) {
            if (total > 0) totals[key.first] = (totals[key.first] ?: 0) + total
        }
        return totals
    }

    /** The tally as rows, less whatever [minus] counted. */
    fun toEntities(minus: ThemeRatingCounter? = null): List<ThemeRatingCountEntity> = buildList {
        for ((theme, counts) in byTheme) {
            for (rating in counts.indices) {
                val count = counts[rating] - (minus?.countOf(theme, rating) ?: 0)
                if (counts[rating] > 0 && count > 0) add(ThemeRatingCountEntity(theme, rating, count))
            }
        }
        for ((key, total) in outliers) {
            val count = total - (minus?.countOf(key.first, key.second) ?: 0)
            if (count > 0) add(ThemeRatingCountEntity(key.first, key.second, count))
        }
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
 *
 * A puzzle solved during the scan may already have been counted as unsolved, and the solve
 * trigger only updated the table being replaced. So the scan notes which rows it counted, and
 * before the swap takes out those that are solved by then.
 */
class ThemeCountsBuilder(private val puzzleDao: PuzzleDao) {
    suspend fun rebuild() {
        val generation = puzzleDao.catalogGeneration()
        val base = puzzleDao.getRowIdRange().lowest ?: 0L
        val counter = ThemeRatingCounter()
        // The rows counted as unsolved, by rowid from base: about a megabyte for the catalog.
        val counted = BitSet()
        var after = 0L
        while (true) {
            val page = puzzleDao.unsolvedRatingThemesAfter(after, PAGE_SIZE)
            if (page.isEmpty()) break
            for (row in page) {
                counter.addSpaceSeparated(row.themes, row.rating)
                bitOf(row.rowId, base)?.let(counted::set)
            }
            after = page.last().rowId
        }

        repeat(MAX_SWAP_ATTEMPTS) {
            val solved = puzzleDao.countSolved()
            val solvedSinceCounted = ThemeRatingCounter()
            for (row in puzzleDao.solvedRatingThemes()) {
                val bit = bitOf(row.rowId, base)
                if (bit != null && counted[bit]) solvedSinceCounted.addSpaceSeparated(row.themes, row.rating)
            }
            // Fails, to go round again, if a puzzle was solved since the solved rows were read.
            if (puzzleDao.replaceThemeCountsIfSolvedCount(counter.toEntities(minus = solvedSinceCounted), generation, solved)) {
                return
            }
        }
        // Puzzles kept being solved: the counts stay stale and are rebuilt on the next start.
    }

    private fun bitOf(rowId: Long, base: Long): Int? = (rowId - base).takeIf { it in 0..Int.MAX_VALUE }?.toInt()

    private companion object {
        const val PAGE_SIZE = 5_000

        /** Each attempt reads only the solved rows, so a solve has to land in a short window. */
        const val MAX_SWAP_ATTEMPTS = 5
    }
}
