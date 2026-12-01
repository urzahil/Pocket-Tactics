package rocks.urzahil.pockettactics.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import rocks.urzahil.pockettactics.chess.PieceColor
import rocks.urzahil.pockettactics.testing.SamplePuzzles

class LichessCsvParserTest {
    private val encoder = ThemeBitEncoder.withKnownThemes()

    @Test
    fun `skips the header, blank lines and malformed rows`() {
        assertNull(LichessCsvParser.parseLine(SamplePuzzles.HEADER, themeEncoder = encoder))
        assertNull(LichessCsvParser.parseLine("   ", themeEncoder = encoder))
        assertNull(LichessCsvParser.parseLine("abc,fen,e2e4 e7e5,notANumber,1,1,1,fork", themeEncoder = encoder))
        assertNull("too few columns", LichessCsvParser.parseLine("abc,fen,e2e4 e7e5", themeEncoder = encoder))
        assertNull("needs a setup move and a reply", LichessCsvParser.parseLine("abc,fen,e2e4,1500,1,1,1,fork", themeEncoder = encoder))
        assertNull("needs an id", LichessCsvParser.parseLine(",fen,e2e4 e7e5,1500,1,1,1,fork", themeEncoder = encoder))
    }

    @Test
    fun `parses a row, tags the import, strips lichess origin and de-duplicates themes into bitmask`() {
        val puzzle = requireNotNull(
            LichessCsvParser.parseLine(
                "abc,8/8/8/8/8/8/8/K6k b - - 0 1,e2e4 e7e5,1500,80,90,12,fork fork pin,https://lichess.org/game123#42,Sicilian",
                importId = 42L,
                themeEncoder = encoder
            )
        )
        assertEquals("abc", puzzle.id)
        assertEquals(1500, puzzle.rating)
        assertEquals(42L, puzzle.importId)
        assertEquals("game123#42", puzzle.gameUrl)
        assertEquals("https://lichess.org/game123#42", puzzle.fullGameUrl())
        assertEquals("unused columns are not stored", "", puzzle.openingTags)
        assertEquals(0, puzzle.ratingDeviation)
        assertEquals(listOf("fork", "pin"), puzzle.themeList())
        assertNotEquals(0L, puzzle.themeMaskLo or puzzle.themeMaskHi)
        assertEquals(PieceColor.WHITE, puzzle.playerColor())
    }

    @Test
    fun `handles quoted fields with commas and escaped quotes`() {
        val puzzle = requireNotNull(
            LichessCsvParser.parseLine(
                "abc,fen,e2e4 e7e5,1500,80,90,12,fork,\"https://x/a,b \"\"q\"\"\",\"Opening, Line\"",
                themeEncoder = encoder
            )
        )
        assertEquals("https://x/a,b \"q\"", puzzle.gameUrl)
        assertEquals("https://x/a,b \"q\"", puzzle.fullGameUrl())
        assertEquals("fork", puzzle.themes)
    }

    @Test
    fun `missing optional numbers fall back to defaults`() {
        val puzzle = requireNotNull(LichessCsvParser.parseLine("abc,fen,e2e4 e7e5,1500,,,,", themeEncoder = encoder))
        assertEquals(1500, puzzle.rating)
        assertEquals("", puzzle.gameUrl)
        assertEquals("", puzzle.fullGameUrl())
        assertEquals(emptyList<String>(), puzzle.themeList())
        assertEquals(0L, puzzle.themeMaskLo)
        assertEquals(0L, puzzle.themeMaskHi)
        assertEquals("tactics", puzzle.primaryThemeKey())
    }

    @Test
    fun `primary theme prefers tactical motifs over phase tags`() {
        val puzzle = SamplePuzzles.parse(SamplePuzzles.FORK_ROW)
        assertEquals("fork", puzzle.primaryThemeKey())
    }

    @Test
    fun `recognises the archive header only with the columns in the expected places`() {
        assertTrue(LichessCsvParser.isExpectedHeader(SamplePuzzles.HEADER))
        assertTrue("byte order mark", LichessCsvParser.isExpectedHeader("\uFEFF" + SamplePuzzles.HEADER))
        assertTrue("extra trailing columns", LichessCsvParser.isExpectedHeader(SamplePuzzles.HEADER + ",Extra"))
        assertFalse(LichessCsvParser.isExpectedHeader(SamplePuzzles.HEADER.replace("Rating,RatingDeviation", "RatingDeviation,Rating")))
        assertFalse(LichessCsvParser.isExpectedHeader("PuzzleId,FEN,Moves,Rating"))
        assertFalse(LichessCsvParser.isExpectedHeader(SamplePuzzles.MATE_ROW))
    }
}
