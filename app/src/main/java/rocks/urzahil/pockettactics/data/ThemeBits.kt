package rocks.urzahil.pockettactics.data

/**
 * Encodes Lichess tactical themes into a 124-bit mask split across two non-negative SQLite
 * 64-bit integers (`themeMaskLo` for bits 0..61, `themeMaskHi` for bits 62..123).
 *
 * Stopping at bit 61 per word avoids signed 64-bit overflow in both SQLite (`SUM(1 << bit)`) and
 * Kotlin/Python bit shifts, while leaving plenty of headroom beyond the ~62 Lichess themes.
 */
object ThemeBits {
    const val LO_BITS = 62
    const val MAX_THEMES = LO_BITS * 2

    /**
     * Themes appearing on fewer than this many puzzles are indexed in [RarePuzzleThemeEntity] so
     * rare-theme picks never have to scan across millions of rows. Kept at or above
     * [PuzzleRepository.SPARSE_MATCH_CAP] so every theme below the dense-walk threshold is covered.
     */
    const val RARE_THEME_THRESHOLD = 50_000

    data class Mask(val lo: Long = 0L, val hi: Long = 0L) {
        val isEmpty: Boolean get() = lo == 0L && hi == 0L
    }

    /**
     * The space-separated theme names in [themes], first occurrence order, without repeats.
     * Puzzles list a handful of themes, so a list scan beats building a set for each one.
     */
    fun distinctThemes(themes: String): List<String> {
        val result = ArrayList<String>(6)
        var start = 0
        val len = themes.length
        while (start < len) {
            while (start < len && themes[start] == ' ') start++
            if (start >= len) break
            var end = themes.indexOf(' ', start)
            if (end < 0) end = len
            val token = themes.substring(start, end)
            if (token !in result) result.add(token)
            start = end + 1
        }
        return result
    }

    fun maskOf(bitIndices: Iterable<Int>): Mask {
        var lo = 0L
        var hi = 0L
        for (bit in bitIndices) {
            if (bit in 0 until LO_BITS) {
                lo = lo or (1L shl bit)
            } else if (bit in LO_BITS until MAX_THEMES) {
                hi = hi or (1L shl (bit - LO_BITS))
            }
        }
        return Mask(lo, hi)
    }
}

/**
 * Maps theme names to stable bit indices during CSV imports and tests, tracking any newly assigned
 * entries so they can be written to [ThemeDictEntity].
 */
class ThemeBitEncoder(existing: List<ThemeDictEntity> = emptyList()) {
    private val themeToBit = HashMap<String, Int>(existing.size.coerceAtLeast(64))
    private val pendingEntries = ArrayList<ThemeDictEntity>()
    private var nextBit = 0

    init {
        for (entry in existing) {
            themeToBit[entry.theme] = entry.bitIndex
            if (entry.bitIndex >= nextBit) nextBit = entry.bitIndex + 1
        }
    }

    fun bitFor(theme: String): Int? {
        themeToBit[theme]?.let { return it }
        if (nextBit >= ThemeBits.MAX_THEMES) return null
        val bit = nextBit++
        themeToBit[theme] = bit
        pendingEntries.add(ThemeDictEntity(bitIndex = bit, theme = theme))
        return bit
    }

    fun encode(themes: Iterable<String>): ThemeBits.Mask {
        var lo = 0L
        var hi = 0L
        for (theme in themes) {
            val bit = bitFor(theme) ?: continue
            if (bit < ThemeBits.LO_BITS) {
                lo = lo or (1L shl bit)
            } else {
                hi = hi or (1L shl (bit - ThemeBits.LO_BITS))
            }
        }
        return ThemeBits.Mask(lo, hi)
    }

    /** Returns every [ThemeDictEntity] assigned since the last drain and clears the pending list. */
    fun drainNewEntries(): List<ThemeDictEntity> {
        if (pendingEntries.isEmpty()) return emptyList()
        val copy = pendingEntries.toList()
        pendingEntries.clear()
        return copy
    }

    /** Snapshot of all theme-to-bit assignments known to this encoder. */
    fun allBitIndices(): Map<String, Int> = themeToBit.toMap()

    companion object {
        /**
         * An encoder pre-seeded with the known Lichess themes in deterministic alphabetical order.
         * New themes not in [ThemeFormatter.knownThemes] receive subsequent bits automatically.
         */
        fun withKnownThemes(): ThemeBitEncoder = ThemeBitEncoder().apply {
            for (theme in ThemeFormatter.knownThemes) bitFor(theme)
        }
    }
}
