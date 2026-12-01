package rocks.urzahil.pockettactics.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import rocks.urzahil.pockettactics.testing.InMemoryPreferencesDataStore
import rocks.urzahil.pockettactics.testing.testPreferencesStore

class PreferencesStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `by default the rating filter has no limits`() = runTest {
        val prefs = testPreferencesStore(backgroundScope, tmp.root).preferencesFlow.first()
        assertEquals(RatingFilter.NO_MIN, prefs.minRating)
        assertEquals(RatingFilter.NO_MAX, prefs.maxRating)
        assertEquals(EloRatingCalculator.INITIAL_RATING, prefs.userRating)
    }

    @Test
    fun `rated outcomes update rating, peak and streaks`() = runTest {
        val store = testPreferencesStore(backgroundScope, tmp.root)
        store.recordRatedOutcome(newRating = 1520, cleanSolve = true, historyId = 1)
        store.recordRatedOutcome(newRating = 1540, cleanSolve = true, historyId = 2)
        store.recordRatedOutcome(newRating = 1525, cleanSolve = false, historyId = 3)

        val prefs = store.preferencesFlow.first()
        assertEquals(1525, prefs.userRating)
        assertEquals(1540, prefs.peakRating)
        assertEquals(0, prefs.currentStreak)
        assertEquals(2, prefs.bestStreak)
    }

    @Test
    fun `a partial download only sets the timestamp when none is stored`() = runTest {
        val store = testPreferencesStore(backgroundScope, tmp.root)
        store.setLastDownloadedAtIfUnset(100L)
        assertEquals(100L, store.preferencesFlow.first().lastDownloadedAtEpochMs)

        store.setLastDownloadedAtIfUnset(200L)
        assertEquals(100L, store.preferencesFlow.first().lastDownloadedAtEpochMs)

        store.setLastDownloadedAt(300L)
        assertEquals(300L, store.preferencesFlow.first().lastDownloadedAtEpochMs)
    }

    @Test
    fun `limits saved by the old fixed 400-3000 slider are migrated`() = runTest {
        suspend fun read(min: Int, max: Int): Pair<Int, Int> {
            val dataStore = InMemoryPreferencesDataStore()
            dataStore.edit {
                it[intPreferencesKey("min_rating")] = min
                it[intPreferencesKey("max_rating")] = max
            }
            val prefs = PreferencesStore(dataStore).preferencesFlow.first()
            return prefs.minRating to prefs.maxRating
        }
        // The old slider's ends meant "all"; anything inside them was a real limit.
        assertEquals(RatingFilter.NO_MIN to RatingFilter.NO_MAX, read(400, 3000))
        assertEquals(1200 to RatingFilter.NO_MAX, read(1200, 3000))
        assertEquals(RatingFilter.NO_MIN to 1700, read(400, 1700))
    }

    @Test
    fun `saving filters replaces the legacy keys`() = runTest {
        val dataStore = InMemoryPreferencesDataStore()
        dataStore.edit { it[intPreferencesKey("min_rating")] = 1200 }
        val store = PreferencesStore(dataStore)

        store.setFilters(RatingFilter.NO_MIN, 1800, emptySet())

        val raw = dataStore.data.first()
        assertEquals(null, raw[intPreferencesKey("min_rating")])
        assertEquals(RatingFilter.NO_MIN to 1800, store.preferencesFlow.first().let { it.minRating to it.maxRating })
    }

    @Test
    fun `empty theme selection clears the stored themes`() = runTest {
        val store = testPreferencesStore(backgroundScope, tmp.root)
        store.setFilters(1000, 2000, setOf("fork", "pin"))
        assertEquals(setOf("fork", "pin"), store.preferencesFlow.first().selectedThemes)

        store.setFilters(1000, 2000, emptySet())
        val prefs = store.preferencesFlow.first()
        assertEquals(emptySet<String>(), prefs.selectedThemes)
        assertEquals(1000, prefs.minRating)
    }

    @Test
    fun `remote catalog check drives refresh suggestion and falls back to 30-day rule when unchecked`() = runTest {
        val store = testPreferencesStore(backgroundScope, tmp.root)
        val day0 = 1_700_000_000_000L
        val day1 = day0 + UserPreferences.ONE_DAY_MS
        val day35 = day0 + 35L * UserPreferences.ONE_DAY_MS
        val shaV1 = "a".repeat(64)
        val shaV2 = "b".repeat(64)

        store.setLastDownloadedAt(day0)
        // Before any GitHub check: falls back to the 30-day timer.
        var prefs = store.preferencesFlow.first()
        assertFalse(prefs.hasRemoteCatalogUpdate())
        assertFalse(prefs.shouldSuggestRefresh(day1))
        assertTrue(prefs.shouldSuggestRefresh(day35))

        // After installing prebuilt v1: remote matches installed, so no nag even after 35 days.
        store.recordInstalledPrebuiltCatalog(shaV1, builtAtEpochMs = day0, checkedAtEpochMs = day0)
        prefs = store.preferencesFlow.first()
        assertEquals(shaV1, store.getInstalledCatalogSha256())
        assertFalse(prefs.hasRemoteCatalogUpdate())
        assertFalse(prefs.shouldSuggestRefresh(day35))
        // No newer build for 45+ days means publishing stalled: the 30-day reminder applies again.
        assertTrue(prefs.shouldSuggestRefresh(day0 + 50L * UserPreferences.ONE_DAY_MS))
        assertFalse(prefs.needsAutomaticUpdateCheck(day0 + UserPreferences.ONE_DAY_MS - 1L))
        assertTrue(prefs.needsAutomaticUpdateCheck(day1))

        // Newer catalog appears on GitHub: suggest refresh immediately even on day 1.
        store.recordRemoteCatalogCheck(shaV2, remoteBuiltAtEpochMs = day1, checkedAtEpochMs = day1)
        prefs = store.preferencesFlow.first()
        assertTrue(prefs.hasRemoteCatalogUpdate())
        assertTrue(prefs.shouldSuggestRefresh(day1))

        // Direct CSV import clears prebuilt SHA; compares build timestamp against lastDownloadedAt.
        store.clearInstalledPrebuiltCatalog()
        store.setLastDownloadedAt(day1 + 1000L)
        prefs = store.preferencesFlow.first()
        assertEquals("", prefs.installedCatalogSha256)
        assertFalse("remote build is older than the CSV import", prefs.hasRemoteCatalogUpdate())
        assertFalse(prefs.shouldSuggestRefresh(day1 + 1000L))
    }
}
