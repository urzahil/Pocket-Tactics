package rocks.urzahil.pockettactics.data

/**
 * Parses lines from the official Lichess puzzle CSV:
 * PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags
 */
object LichessCsvParser {

    fun parseLine(line: String, importId: Long = 0L): Pair<PuzzleEntity, List<PuzzleThemeEntity>>? {
        if (line.isBlank() || line.startsWith("PuzzleId,")) return null

        val cols = splitCsvLine(line)
        if (cols.size < 8) return null

        val id = cols[0].trim()
        val fen = cols[1].trim()
        val moves = cols[2].trim()
        val rating = cols[3].trim().toIntOrNull() ?: return null
        val ratingDeviation = cols[4].trim().toIntOrNull() ?: 75
        val popularity = cols[5].trim().toIntOrNull() ?: 0
        val nbPlays = cols[6].trim().toIntOrNull() ?: 0
        val themes = cols[7].trim()
        val gameUrl = cols.getOrNull(8)?.trim().orEmpty()
        val openingTags = cols.getOrNull(9)?.trim().orEmpty()

        // Must have a valid puzzle ID, FEN, and at least opponent setup move + 1 player reply
        if (id.isEmpty() || fen.isEmpty()) return null
        if (moves.indexOf(' ') < 0) return null

        val entity = PuzzleEntity(
            id = id,
            fen = fen,
            moves = moves,
            rating = rating,
            ratingDeviation = ratingDeviation,
            popularity = popularity,
            nbPlays = nbPlays,
            themes = themes,
            gameUrl = gameUrl,
            openingTags = openingTags,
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
