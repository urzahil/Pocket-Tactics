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

    /**
     * Parses one Lichess CSV row into a [PuzzleEntity] with encoded theme bitmasks.
     * Uses a zero-split fast path for unquoted rows (99.9%+ of the archive).
     */
    fun parseLine(
        line: String,
        importId: Long = 0L,
        themeEncoder: ThemeBitEncoder = ThemeBitEncoder.withKnownThemes()
    ): PuzzleEntity? {
        if (line.isBlank() || line.startsWith("PuzzleId,")) return null

        val id: String
        val fen: String
        val moves: String
        val ratingStr: String
        val themesRaw: String
        val gameUrlRaw: String

        if ('"' !in line) {
            // Fast path: locate the first 9 comma boundaries without allocating a split List.
            val c0 = line.indexOf(',')
            if (c0 < 0) return null
            val c1 = line.indexOf(',', c0 + 1)
            if (c1 < 0) return null
            val c2 = line.indexOf(',', c1 + 1)
            if (c2 < 0) return null
            val c3 = line.indexOf(',', c2 + 1)
            if (c3 < 0) return null
            val c4 = line.indexOf(',', c3 + 1)
            if (c4 < 0) return null
            val c5 = line.indexOf(',', c4 + 1)
            if (c5 < 0) return null
            val c6 = line.indexOf(',', c5 + 1)
            if (c6 < 0) return null
            val c7 = line.indexOf(',', c6 + 1)
            val c8 = if (c7 >= 0) line.indexOf(',', c7 + 1) else -1

            id = line.substring(0, c0).trim()
            fen = line.substring(c0 + 1, c1).trim()
            moves = line.substring(c1 + 1, c2).trim()
            ratingStr = line.substring(c2 + 1, c3).trim()
            themesRaw = if (c7 >= 0) line.substring(c6 + 1, c7).trim() else line.substring(c6 + 1).trim()
            gameUrlRaw = when {
                c7 < 0 -> ""
                c8 >= 0 -> line.substring(c7 + 1, c8).trim()
                else -> line.substring(c7 + 1).trim()
            }
        } else {
            val cols = splitCsvLine(line)
            if (cols.size < 8) return null
            id = cols[0].trim()
            fen = cols[1].trim()
            moves = cols[2].trim()
            ratingStr = cols[3].trim()
            themesRaw = cols[7].trim()
            gameUrlRaw = cols.getOrNull(8)?.trim().orEmpty()
        }

        val rating = ratingStr.toIntOrNull() ?: return null
        // Must have a valid puzzle ID, FEN, and at least opponent setup move + 1 player reply
        if (id.isEmpty() || fen.isEmpty()) return null
        if (moves.indexOf(' ') < 0) return null

        val gameUrl = gameUrlRaw.removePrefix(PuzzleEntity.LICHESS_ORIGIN)

        val dedupedThemes: String
        val mask: ThemeBits.Mask
        if (themesRaw.isEmpty()) {
            dedupedThemes = ""
            mask = ThemeBits.Mask()
        } else {
            val unique = parseUniqueThemes(themesRaw)
            dedupedThemes = unique.joinToString(" ")
            mask = themeEncoder.encode(unique)
        }

        return PuzzleEntity(
            id = id,
            fen = fen,
            moves = moves,
            rating = rating,
            themes = dedupedThemes,
            gameUrl = gameUrl,
            isSolved = false,
            importId = importId,
            themeMaskLo = mask.lo,
            themeMaskHi = mask.hi
        )
    }

    private fun parseUniqueThemes(raw: String): List<String> {
        val result = ArrayList<String>(6)
        var start = 0
        val len = raw.length
        while (start < len) {
            while (start < len && raw[start] == ' ') start++
            if (start >= len) break
            var end = raw.indexOf(' ', start)
            if (end < 0) end = len
            val token = raw.substring(start, end)
            if (token !in result) result.add(token)
            start = end + 1
        }
        return result
    }

    private fun splitCsvLine(line: String): List<String> {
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
