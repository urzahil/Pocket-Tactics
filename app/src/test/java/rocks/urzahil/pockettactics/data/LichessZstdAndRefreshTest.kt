package rocks.urzahil.pockettactics.data

import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader

class LichessZstdAndRefreshTest {

    @Test
    fun `zstd stream decompresses and parses real Lichess CSV rows accurately`() {
        val sampleCsv = """
            PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags
            00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1877,76,95,7211,crushing hangingPiece long middlegame,https://lichess.org/787zsVup/black#48,
            0000D,5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27,d3d6 f8d8 d6d8 f6d8,1501,74,96,29420,advantage endgame short,https://lichess.org/F8M8OS71#53,
            0008Q,8/4R3/1p2P3/p4r2/P6p/1P3Pk1/4K3/8 w - - 1 64,e7f7 f5e5 e2f1 e5e6,1320,76,91,580,advantage rookEndgame fork short,https://lichess.org/abc#127,
        """.trimIndent()

        val compressed = ByteArrayOutputStream().use { baos ->
            ZstdOutputStream(baos).use { zstdOut ->
                zstdOut.write(sampleCsv.toByteArray(Charsets.UTF_8))
            }
            baos.toByteArray()
        }

        val parsedRows = mutableListOf<PuzzleEntity>()
        val encoder = ThemeBitEncoder.withKnownThemes()
        ZstdInputStream(ByteArrayInputStream(compressed)).use { zstdIn ->
            BufferedReader(InputStreamReader(zstdIn, Charsets.UTF_8)).use { reader ->
                reader.lineSequence().forEach { line ->
                    LichessCsvParser.parseLine(line, themeEncoder = encoder)?.let(parsedRows::add)
                }
            }
        }

        assertEquals(3, parsedRows.size)
        val first = parsedRows[0]
        assertEquals("00008", first.id)
        assertEquals(1877, first.rating)
        assertEquals(4, first.themeList().size)

        val second = parsedRows[1]
        assertEquals("0000D", second.id)
        // Raw FEN has 'w' -> opponent is White -> player to move is Black!
        assertEquals(rocks.urzahil.pockettactics.chess.PieceColor.BLACK, second.playerColor())

        assertEquals("Back-Rank Mate", ThemeFormatter.format("backRankMate"))
        assertEquals("Mate in 2", ThemeFormatter.format("mateIn2"))
        assertNotNull(ThemeFormatter.format("discoveredAttack"))
    }

    @Test
    fun `monthly refresh threshold triggers after 30 days`() {
        val now = 1_800_000_000_000L
        val freshPrefs = UserPreferences(lastDownloadedAtEpochMs = now - 29L * UserPreferences.ONE_DAY_MS)
        val stalePrefs = UserPreferences(lastDownloadedAtEpochMs = now - 31L * UserPreferences.ONE_DAY_MS)
        val neverPrefs = UserPreferences(lastDownloadedAtEpochMs = 0L)

        assertFalse(freshPrefs.isRefreshDue(now))
        assertTrue(stalePrefs.isRefreshDue(now))
        assertFalse(neverPrefs.isRefreshDue(now))
    }

    @Test
    fun `elo rating updates positively on clean solve and negatively on miss`() {
        val (ratingAfterWin, winDelta) = EloRatingCalculator.computeNewRating(
            userRating = 1500,
            puzzleRating = 1500,
            solvedCleanly = true
        )
        assertEquals(16, winDelta)
        assertEquals(1516, ratingAfterWin)

        val (ratingAfterLoss, lossDelta) = EloRatingCalculator.computeNewRating(
            userRating = 1500,
            puzzleRating = 1500,
            solvedCleanly = false
        )
        assertEquals(-16, lossDelta)
        assertEquals(1484, ratingAfterLoss)
    }
}
