package com.msahil432.multitool.data

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Snapshot of all wallpaper-rotation settings (spec 27 §4.5).
 */
data class WallpaperSettings(
    /** Whether rotation is active. */
    val enabled: Boolean = false,
    /** Rotation mode. */
    val mode: WallpaperMode = WallpaperMode.EQUAL_SPLIT,
    /** Which system wallpaper(s) to set. */
    val target: WallpaperTarget = WallpaperTarget.BOTH,
    /** Whether the order is shuffled per cycle (ignored in CUSTOM). */
    val shuffle: Boolean = false,
    /** ID of the photo last applied, or -1 if none. */
    val lastAppliedId: Long = -1,
    /** Epoch millis of the last applied change. */
    val lastAppliedAt: Long = 0,
    /** Sequence index of the last unlock-applied photo, or -1 if none. */
    val unlockCount: Long = -1,
    /** Portrait width of the display in px (smaller side); 0 until measured. */
    val screenWidthPx: Int = 0,
    /** Portrait height of the display in px (larger side); 0 until measured. */
    val screenHeightPx: Int = 0
)

/**
 * Repository for wallpaper-rotation settings.
 *
 * Uses its own DataStore file, separate from [SettingsRepository], so that it can be
 * excluded from backups (spec 27, decision D3).
 */
class WallpaperSettingsRepository(private val dataStore: DataStore<Preferences>) {

    /** Preference keys for wallpaper settings. */
    companion object {
        val ENABLED = booleanPreferencesKey("enabled")
        val MODE = stringPreferencesKey("mode")
        val TARGET = stringPreferencesKey("target")
        val SHUFFLE = booleanPreferencesKey("shuffle")
        val LAST_APPLIED_ID = longPreferencesKey("last_applied_id")
        val LAST_APPLIED_AT = longPreferencesKey("last_applied_at")
        val UNLOCK_COUNT = longPreferencesKey("unlock_count")
        val SCREEN_WIDTH_PX = intPreferencesKey("screen_width_px")
        val SCREEN_HEIGHT_PX = intPreferencesKey("screen_height_px")
    }

    /** Flow of the full settings snapshot. Falls back to defaults for invalid enum values. */
    val settings: Flow<WallpaperSettings> = dataStore.data.map { p ->
        WallpaperSettings(
            enabled = p[ENABLED] ?: false,
            mode = parseEnum(p[MODE], WallpaperMode.EQUAL_SPLIT),
            target = parseEnum(p[TARGET], WallpaperTarget.BOTH),
            shuffle = p[SHUFFLE] ?: false,
            lastAppliedId = p[LAST_APPLIED_ID] ?: -1,
            lastAppliedAt = p[LAST_APPLIED_AT] ?: 0,
            unlockCount = p[UNLOCK_COUNT] ?: -1,
            screenWidthPx = p[SCREEN_WIDTH_PX] ?: 0,
            screenHeightPx = p[SCREEN_HEIGHT_PX] ?: 0
        )
    }

    /** Enables or disables wallpaper rotation. */
    suspend fun setEnabled(enabled: Boolean) = dataStore.edit { it[ENABLED] = enabled }

    /** Sets the rotation mode. */
    suspend fun setMode(mode: WallpaperMode) = dataStore.edit { it[MODE] = mode.name }

    /** Sets which system wallpaper(s) receive the photo. */
    suspend fun setTarget(target: WallpaperTarget) = dataStore.edit { it[TARGET] = target.name }

    /** Turns shuffle on or off. */
    suspend fun setShuffle(shuffle: Boolean) = dataStore.edit { it[SHUFFLE] = shuffle }

    /** Records the photo last applied and when. */
    suspend fun setLastApplied(id: Long, atMillis: Long) = dataStore.edit {
        it[LAST_APPLIED_ID] = id
        it[LAST_APPLIED_AT] = atMillis
    }

    /** Records the unlock sequence index of the last unlock-applied photo. */
    suspend fun setUnlockCount(count: Long) = dataStore.edit { it[UNLOCK_COUNT] = count }

    /** Stores the measured display size (smaller side as width, larger side as height). */
    suspend fun setScreenSize(widthPx: Int, heightPx: Int) = dataStore.edit {
        it[SCREEN_WIDTH_PX] = widthPx
        it[SCREEN_HEIGHT_PX] = heightPx
    }

    /** Parses an enum by name, logging and returning [default] for unknown or missing values. */
    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, default: T): T {
        if (raw == null) return default
        return try {
            enumValueOf<T>(raw)
        } catch (e: IllegalArgumentException) {
            Log.w("WallpaperSettingsRepo", "Unknown value '$raw' for ${T::class.simpleName}, using $default", e)
            default
        }
    }
}
