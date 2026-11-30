package rocks.urzahil.pockettactics.data

/**
 * Parses lines from the official Lichess puzzle CSV:
 * PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags
 */
object LichessCsvParser {

    /** The columns [parseLine] reads by position, as the archive's header names them. */
    private val EXPECTED_COLUMNS = listOf(
        "PuzzleId", "FEN", "Moves", "Rating", "RatingDeviation", "Popularity", "NbPlays", "Themes", "GameUrl"
    )

    /** Whether [line] is a header whose columns are where [parseLine] expects them. */
    fun isExpectedHeader(line: String): Boolean {
        val cols = splitCsvLine(line.trim().removePrefix("\uFEFF"))
        return cols.size >= EXPECTED_COLUMNS.size &&
            EXPECTED_COLUMNS.indices.all { cols[it].trim() == EXPECTED_COLUMNS[it] }
    }

    fun parseLine(line: String, importId: Long = 0L): Pair<PuzzleEntity, List<PuzzleThemeEntity>>? {
        if (line.isBlank() || line.startsWith("PuzzleId,")) return null

        val cols = splitCsvLine(line)
        if (cols.size < 8) return null

        val id = cols[0].trim()
        val fen = cols[1].trim()
        val moves = cols[2].trim()
        val rating = cols[3].trim().toIntOrNull() ?: return null
        // Columns 4-6 (RatingDeviation, Popularity, NbPlays) and 9 (OpeningTags) are not used.
        val themes = cols[7].trim()
        val gameUrl = cols.getOrNull(8)?.trim().orEmpty()

        // Must have a valid puzzle ID, FEN, and at least opponent setup move + 1 player reply
        if (id.isEmpty() || fen.isEmpty()) return null
        if (moves.indexOf(' ') < 0) return null

        val entity = PuzzleEntity(
            id = id,
            fen = fen,
            moves = moves,
            rating = rating,
            themes = themes,
            gameUrl = gameUrl,
            isSolved = false,
            importId = importId
        )

        val themeEntities = if (themes.isEmpty()) {
            emptyList()
        } else {
            themes.split(' ')
                .asSequence()
                .filter { it.isNotEmpty() }
                .distinct()
                .map { PuzzleThemeEntity(puzzleId = id, theme = it) }
                .toList()
        }

        return entity to themeEntities
    }

    private fun splitCsvLine(line: String): List<String> {
        // Fast path when no quotes exist (99.9%+ of Lichess puzzle rows)
        if ('"' !in line) {
            return line.split(',')
        }
        val result = ArrayList<String>(10)
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    result.add(current.toString())
                    current.clear()
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString())
        return result
    }
}
