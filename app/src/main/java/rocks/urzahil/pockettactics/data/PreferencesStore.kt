package rocks.urzahil.pockettactics.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pocket_tactics_prefs")

data class UserPreferences(
    val lastDownloadedAtEpochMs: Long = 0L,
    val boardStyle: BoardStyle = BoardStyle.WALNUT,
    /** Lower rating limit, or [RatingFilter.NO_MIN]. */
    val minRating: Int = RatingFilter.NO_MIN,
    /** Upper rating limit, or [RatingFilter.NO_MAX]. */
    val maxRating: Int = RatingFilter.NO_MAX,
    val selectedThemes: Set<String> = emptySet(),
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val userRating: Int = EloRatingCalculator.INITIAL_RATING,
    val peakRating: Int = EloRatingCalculator.INITIAL_RATING,
    /** Serve puzzles within [RatingFilter.MATCH_WINDOW] of [userRating], following it as it changes. */
    val matchMyRating: Boolean = false,
    /** Keep the puzzle's themes hidden until it is finished, so they do not give the motif away. */
    val hideThemesUntilSolved: Boolean = false,
    val moveSounds: Boolean = true,
    val haptics: Boolean = true,
    /** SHA-256 of the installed prebuilt catalog archive, or empty when imported via direct CSV. */
    val installedCatalogSha256: String = "",
    /** Build timestamp from `catalog_v7.json` for the installed prebuilt catalog, if known. */
    val installedCatalogBuiltAtEpochMs: Long = 0L,
    /** Latest SHA-256 reported by GitHub Releases (`catalog_v7.json`), or empty if unchecked. */
    val remoteCatalogSha256: String = "",
    /** Build timestamp of the latest GitHub Releases catalog, if known. */
    val remoteCatalogBuiltAtEpochMs: Long = 0L,
    /** When the app last successfully checked GitHub Releases for a newer catalog. */
    val lastUpdateCheckAtEpochMs: Long = 0L
) {
    /** The lower rating limit puzzles are served with: [minRating], or the user's level. */
    val effectiveMinRating: Int
        get() = if (matchMyRating) RatingFilter.matchMin(userRating) else minRating

    val effectiveMaxRating: Int
        get() = if (matchMyRating) RatingFilter.matchMax(userRating) else maxRating

    fun isRefreshDue(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        if (lastDownloadedAtEpochMs <= 0L) return false
        return (nowEpochMs - lastDownloadedAtEpochMs) >= REFRESH_INTERVAL_MS
    }

    /**
     * Whether a newer prebuilt catalog has been seen on GitHub Releases compared to what is
     * currently installed.
     */
    fun hasRemoteCatalogUpdate(): Boolean {
        if (remoteCatalogSha256.isEmpty()) return false
        if (installedCatalogSha256.isNotEmpty()) {
            return !remoteCatalogSha256.equals(installedCatalogSha256, ignoreCase = true)
        }
        // Catalog came from direct CSV or an older app version: treat the GitHub build as newer
        // only when it was built after our local download.
        return lastDownloadedAtEpochMs > 0L && remoteCatalogBuiltAtEpochMs > lastDownloadedAtEpochMs
    }

    /**
     * Whether the app should suggest refreshing the puzzle database:
     * - Once GitHub has been checked, rely on whether a newer catalog is actually published.
     * - Before any successful check (e.g. strictly offline), fall back to the 30-day reminder.
     * - If the latest published catalog is itself old (or its build time unknown), the monthly
     *   build has stalled, so the 30-day reminder applies again rather than never reminding.
     */
    fun shouldSuggestRefresh(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        if (remoteCatalogSha256.isEmpty()) return isRefreshDue(nowEpochMs)
        if (hasRemoteCatalogUpdate()) return true
        val remoteIsStale = remoteCatalogBuiltAtEpochMs <= 0L ||
            nowEpochMs - remoteCatalogBuiltAtEpochMs >= REMOTE_CATALOG_STALE_AFTER_MS
        return remoteIsStale && isRefreshDue(nowEpochMs)
    }

    /** Whether enough time has passed to run a silent background check against GitHub Releases. */
    fun needsAutomaticUpdateCheck(nowEpochMs: Long = System.currentTimeMillis()): Boolean {
        if (lastUpdateCheckAtEpochMs <= 0L) return true
        return (nowEpochMs - lastUpdateCheckAtEpochMs) >= UPDATE_CHECK_INTERVAL_MS
    }

    fun daysSinceLastDownload(nowEpochMs: Long = System.currentTimeMillis()): Int {
        if (lastDownloadedAtEpochMs <= 0L) return -1
        return ((nowEpochMs - lastDownloadedAtEpochMs) / ONE_DAY_MS).toInt().coerceAtLeast(0)
    }

    companion object {
        const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        const val REFRESH_INTERVAL_MS = 30L * ONE_DAY_MS
        const val UPDATE_CHECK_INTERVAL_MS = ONE_DAY_MS
        /** A published catalog this old means the monthly rebuild has stopped publishing. */
        const val REMOTE_CATALOG_STALE_AFTER_MS = 45L * ONE_DAY_MS
    }
}

class PreferencesStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.dataStore)

    private object Keys {
        val LAST_DOWNLOADED_AT = longPreferencesKey("last_downloaded_at_ms")
        val BOARD_STYLE = stringPreferencesKey("board_style")
        val MIN_RATING = intPreferencesKey("rating_filter_min")
        val MAX_RATING = intPreferencesKey("rating_filter_max")

        // Earlier versions stored limits from a fixed 400-3000 slider, whose ends meant "all".
        val LEGACY_MIN_RATING = intPreferencesKey("min_rating")
        val LEGACY_MAX_RATING = intPreferencesKey("max_rating")
        val SELECTED_THEMES = stringSetPreferencesKey("selected_themes")
        val CURRENT_STREAK = intPreferencesKey("current_streak")
        val BEST_STREAK = intPreferencesKey("best_streak")
        val USER_RATING = intPreferencesKey("user_rating")
        val PEAK_RATING = intPreferencesKey("peak_rating")
        val MATCH_MY_RATING = booleanPreferencesKey("rating_filter_match_mine")
        val HIDE_THEMES = booleanPreferencesKey("hide_themes_until_solved")
        val MOVE_SOUNDS = booleanPreferencesKey("move_sounds")
        val HAPTICS = booleanPreferencesKey("haptics")

        /** The rating_history row the rating, peak and streak above already include. */
        val APPLIED_RATING_ID = longPreferencesKey("applied_rating_history_id")

        val INSTALLED_CATALOG_SHA256 = stringPreferencesKey("installed_catalog_sha256")
        val INSTALLED_CATALOG_BUILT_AT = longPreferencesKey("installed_catalog_built_at_ms")
        val REMOTE_CATALOG_SHA256 = stringPreferencesKey("remote_catalog_sha256")
        val REMOTE_CATALOG_BUILT_AT = longPreferencesKey("remote_catalog_built_at_ms")
        val LAST_UPDATE_CHECK_AT = longPreferencesKey("last_update_check_at_ms")
    }

    val preferencesFlow: Flow<UserPreferences> = dataStore.data.map { prefs ->
        val rating = prefs[Keys.USER_RATING] ?: EloRatingCalculator.INITIAL_RATING
        val peak = prefs[Keys.PEAK_RATING] ?: rating
        UserPreferences(
            lastDownloadedAtEpochMs = prefs[Keys.LAST_DOWNLOADED_AT] ?: 0L,
            boardStyle = BoardStyle.fromKey(prefs[Keys.BOARD_STYLE]),
            minRating = prefs[Keys.MIN_RATING]
                ?: prefs[Keys.LEGACY_MIN_RATING]?.takeIf { it > LEGACY_SLIDER_MIN }
                ?: RatingFilter.NO_MIN,
            maxRating = prefs[Keys.MAX_RATING]
                ?: prefs[Keys.LEGACY_MAX_RATING]?.takeIf { it < LEGACY_SLIDER_MAX }
                ?: RatingFilter.NO_MAX,
            selectedThemes = prefs[Keys.SELECTED_THEMES] ?: emptySet(),
            currentStreak = prefs[Keys.CURRENT_STREAK] ?: 0,
            bestStreak = prefs[Keys.BEST_STREAK] ?: 0,
            userRating = rating,
            peakRating = maxOf(rating, peak),
            matchMyRating = prefs[Keys.MATCH_MY_RATING] ?: false,
            hideThemesUntilSolved = prefs[Keys.HIDE_THEMES] ?: false,
            moveSounds = prefs[Keys.MOVE_SOUNDS] ?: true,
            haptics = prefs[Keys.HAPTICS] ?: true,
            installedCatalogSha256 = prefs[Keys.INSTALLED_CATALOG_SHA256] ?: "",
            installedCatalogBuiltAtEpochMs = prefs[Keys.INSTALLED_CATALOG_BUILT_AT] ?: 0L,
            remoteCatalogSha256 = prefs[Keys.REMOTE_CATALOG_SHA256] ?: "",
            remoteCatalogBuiltAtEpochMs = prefs[Keys.REMOTE_CATALOG_BUILT_AT] ?: 0L,
            lastUpdateCheckAtEpochMs = prefs[Keys.LAST_UPDATE_CHECK_AT] ?: 0L
        )
    }

    suspend fun getCurrentRating(): Int {
        return preferencesFlow.first().userRating
    }

    suspend fun getInstalledCatalogSha256(): String {
        return dataStore.data.first()[Keys.INSTALLED_CATALOG_SHA256] ?: ""
    }

    suspend fun setLastDownloadedAt(epochMs: Long) {
        dataStore.edit { it[Keys.LAST_DOWNLOADED_AT] = epochMs }
    }

    /** Records a first, partial download without postponing the reminder of a stopped refresh. */
    suspend fun setLastDownloadedAtIfUnset(epochMs: Long) {
        dataStore.edit { prefs ->
            if ((prefs[Keys.LAST_DOWNLOADED_AT] ?: 0L) <= 0L) prefs[Keys.LAST_DOWNLOADED_AT] = epochMs
        }
    }

    /** Records the prebuilt catalog manifest that was just installed (and marks remote in sync). */
    suspend fun recordInstalledPrebuiltCatalog(
        sha256: String,
        builtAtEpochMs: Long,
        checkedAtEpochMs: Long = System.currentTimeMillis()
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.INSTALLED_CATALOG_SHA256] = sha256
            prefs[Keys.INSTALLED_CATALOG_BUILT_AT] = builtAtEpochMs
            prefs[Keys.REMOTE_CATALOG_SHA256] = sha256
            prefs[Keys.REMOTE_CATALOG_BUILT_AT] = builtAtEpochMs
            prefs[Keys.LAST_UPDATE_CHECK_AT] = checkedAtEpochMs
        }
    }

    /** Clears prebuilt catalog metadata after a direct Lichess CSV import. */
    suspend fun clearInstalledPrebuiltCatalog() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.INSTALLED_CATALOG_SHA256)
            prefs.remove(Keys.INSTALLED_CATALOG_BUILT_AT)
        }
    }

    /** Saves the latest manifest metadata seen on GitHub Releases. */
    suspend fun recordRemoteCatalogCheck(
        remoteSha256: String,
        remoteBuiltAtEpochMs: Long,
        checkedAtEpochMs: Long = System.currentTimeMillis()
    ) {
        dataStore.edit { prefs ->
            prefs[Keys.REMOTE_CATALOG_SHA256] = remoteSha256
            prefs[Keys.REMOTE_CATALOG_BUILT_AT] = remoteBuiltAtEpochMs
            prefs[Keys.LAST_UPDATE_CHECK_AT] = checkedAtEpochMs
        }
    }

    suspend fun setBoardStyle(style: BoardStyle) {
        dataStore.edit { it[Keys.BOARD_STYLE] = style.storageKey }
    }

    /** [matchMyRating] overrides the limits while set; they are kept for when it is turned off. */
    suspend fun setFilters(minRating: Int, maxRating: Int, themes: Set<String>, matchMyRating: Boolean = false) {
        dataStore.edit { prefs ->
            prefs[Keys.MIN_RATING] = minRating
            prefs[Keys.MAX_RATING] = maxRating
            prefs[Keys.MATCH_MY_RATING] = matchMyRating
            prefs.remove(Keys.LEGACY_MIN_RATING)
            prefs.remove(Keys.LEGACY_MAX_RATING)
            if (themes.isEmpty()) {
                prefs.remove(Keys.SELECTED_THEMES)
            } else {
                prefs[Keys.SELECTED_THEMES] = themes
            }
        }
    }

    suspend fun setHideThemesUntilSolved(enabled: Boolean) {
        dataStore.edit { it[Keys.HIDE_THEMES] = enabled }
    }

    suspend fun setMoveSounds(enabled: Boolean) {
        dataStore.edit { it[Keys.MOVE_SOUNDS] = enabled }
    }

    suspend fun setHaptics(enabled: Boolean) {
        dataStore.edit { it[Keys.HAPTICS] = enabled }
    }

    /** The rating_history row the rating, peak and streaks above already include. */
    suspend fun appliedRatingHistoryId(): Long? = dataStore.data.first()[Keys.APPLIED_RATING_ID]

    suspend fun setAppliedRatingHistoryId(historyId: Long) {
        dataStore.edit { it[Keys.APPLIED_RATING_ID] = historyId }
    }

    /**
     * Applies rated attempt [historyId] to the rating, peak and streaks, in one write, so they
     * never disagree with each other or with which attempt they include.
     */
    suspend fun recordRatedOutcome(newRating: Int, cleanSolve: Boolean, historyId: Long) {
        dataStore.edit { prefs ->
            prefs[Keys.APPLIED_RATING_ID] = historyId
            prefs[Keys.USER_RATING] = newRating
            val prevPeak = prefs[Keys.PEAK_RATING] ?: EloRatingCalculator.INITIAL_RATING
            if (newRating > prevPeak) {
                prefs[Keys.PEAK_RATING] = newRating
            }
            val nextStreak = if (cleanSolve) (prefs[Keys.CURRENT_STREAK] ?: 0) + 1 else 0
            prefs[Keys.CURRENT_STREAK] = nextStreak
            val best = prefs[Keys.BEST_STREAK] ?: 0
            if (nextStreak > best) {
                prefs[Keys.BEST_STREAK] = nextStreak
            }
        }
    }

    private companion object {
        const val LEGACY_SLIDER_MIN = 400
        const val LEGACY_SLIDER_MAX = 3000
    }
}
