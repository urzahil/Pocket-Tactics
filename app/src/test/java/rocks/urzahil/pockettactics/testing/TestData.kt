package rocks.urzahil.pockettactics.testing

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import rocks.urzahil.pockettactics.data.AppDatabase
import rocks.urzahil.pockettactics.data.LichessCsvParser
import rocks.urzahil.pockettactics.data.PreferencesStore
import rocks.urzahil.pockettactics.data.ProgressDatabase
import rocks.urzahil.pockettactics.data.PuzzleDao
import rocks.urzahil.pockettactics.data.PuzzleEntity
import rocks.urzahil.pockettactics.data.ThemeBitEncoder
import java.io.File
import kotlin.coroutines.CoroutineContext

/** Real Lichess rows. In each, the first move is the opponent's; the player answers after it. */
object SamplePuzzles {
    const val HEADER =
        "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags"

    // Black to move first (f2g3), so the player is White; four plies, the last one is mate.
    const val MATE_ROW =
        "00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1877,76,95,7211," +
            "crushing hangingPiece long middlegame,https://lichess.org/787zsVup/black#48,"
    const val ENDGAME_ROW =
        "0000D,5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27,d3d6 f8d8 d6d8 f6d8,1501,74,96,29420," +
            "advantage endgame short,https://lichess.org/F8M8OS71#53,"
    const val FORK_ROW =
        "0008Q,8/4R3/1p2P3/p4r2/P6p/1P3Pk1/4K3/8 w - - 1 64,e7f7 f5e5 e2f1 e5e6,1320,76,91,580," +
            "advantage rookEndgame fork short,https://lichess.org/abc#127,"

    /** [ENDGAME_ROW] under another id and rating, e.g. to test the rating filter's edges. */
    fun withRating(id: String, rating: Int): String =
        ENDGAME_ROW.replaceFirst("0000D,", "$id,").replaceFirst(",1501,", ",$rating,")

    fun parse(
        row: String,
        importId: Long = 0L,
        encoder: ThemeBitEncoder = ThemeBitEncoder.withKnownThemes()
    ): PuzzleEntity = requireNotNull(LichessCsvParser.parseLine(row, importId, encoder))

    /** Parses [rows] and inserts both the puzzles and their theme dictionary entries into [dao]. */
    suspend fun insert(dao: PuzzleDao, importId: Long = 0L, vararg rows: String) {
        val existing = dao.getAllThemeDict()
        val encoder = if (existing.isEmpty()) ThemeBitEncoder.withKnownThemes() else ThemeBitEncoder(existing)
        val parsed = rows.map { parse(it, importId, encoder) }
        dao.insertBatch(parsed, encoder.drainNewEntries())
    }

    fun csv(vararg rows: String): String = (listOf(HEADER) + rows).joinToString("\n", postfix = "\n")
}

fun inMemoryDatabase(queryContext: CoroutineContext? = null): AppDatabase {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val builder = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
        .allowMainThreadQueries()
        .addCallback(AppDatabase.openCallback)
    if (queryContext != null) builder.setQueryCoroutineContext(queryContext)
    return builder.build()
}

fun inMemoryProgressDatabase(queryContext: CoroutineContext? = null): ProgressDatabase {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val builder = Room.inMemoryDatabaseBuilder(context, ProgressDatabase::class.java).allowMainThreadQueries()
    if (queryContext != null) builder.setQueryCoroutineContext(queryContext)
    return builder.build()
}

fun testPreferencesStore(scope: CoroutineScope, dir: File): PreferencesStore =
    PreferencesStore(
        PreferenceDataStoreFactory.create(scope = scope) { File(dir, "test.preferences_pb") }
    )

/** A DataStore kept in memory, with no file I/O or background threads, for virtual-time tests. */
class InMemoryPreferencesDataStore : DataStore<Preferences> {
    private val state = MutableStateFlow(emptyPreferences())
    override val data: Flow<Preferences> = state

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
        transform(state.value).also { state.value = it }
}
