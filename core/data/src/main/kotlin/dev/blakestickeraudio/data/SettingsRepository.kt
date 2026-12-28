package dev.blakestickeraudio.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.blakestickeraudio.model.PreviewBackground
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** Preferences applied to new projects and exports. */
data class AppSettings(
    val publisher: String = "BlakeStickerAudio",
    val quality: Int = 80,
    val fps: Int = 15,
    val outline: Boolean = false,
    val outlineWidth: Float = 10f,
    val previewBackground: PreviewBackground = PreviewBackground.CHECKER,
    /** Put a video's sound on its own track when importing it. */
    val separateAudio: Boolean = true,
    val includeSound: Boolean = true,
    val normalizeSound: Boolean = true,
    val videoSize: Int = 720,
    val galleryColumns: Int = 4,
    /** When the user last kept a safety copy, or 0 if never. */
    val lastBackup: Long = 0,
)

private val Context.store: DataStore<Preferences> by preferencesDataStore(
    name = "settings", corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

class SettingsRepository(private val context: Context) {
    val settings: Flow<AppSettings> = context.store.data.map(::read)

    suspend fun current(): AppSettings = settings.first()

    suspend fun update(change: (AppSettings) -> AppSettings) {
        context.store.edit { preferences ->
            val new = change(read(preferences))
            preferences[PUBLISHER] = new.publisher
            preferences[QUALITY] = new.quality
            preferences[FPS] = new.fps
            preferences[OUTLINE] = new.outline
            preferences[OUTLINE_WIDTH] = new.outlineWidth
            preferences[BACKGROUND] = new.previewBackground.name
            preferences[SEPARATE] = new.separateAudio
            preferences[SOUND] = new.includeSound
            preferences[NORMALIZE] = new.normalizeSound
            preferences[VIDEO_SIZE] = new.videoSize
            preferences[COLUMNS] = new.galleryColumns
            preferences[BACKUP] = new.lastBackup
        }
    }

    private fun read(p: Preferences): AppSettings {
        val default = AppSettings()
        return AppSettings(
            publisher = p[PUBLISHER]?.ifBlank { null } ?: default.publisher,
            quality = p[QUALITY] ?: default.quality,
            fps = p[FPS] ?: default.fps,
            outline = p[OUTLINE] ?: default.outline,
            outlineWidth = p[OUTLINE_WIDTH] ?: default.outlineWidth,
            previewBackground = PreviewBackground.entries.firstOrNull { it.name == p[BACKGROUND] } ?: default.previewBackground,
            separateAudio = p[SEPARATE] ?: default.separateAudio,
            includeSound = p[SOUND] ?: default.includeSound,
            normalizeSound = p[NORMALIZE] ?: default.normalizeSound,
            videoSize = p[VIDEO_SIZE] ?: default.videoSize,
            galleryColumns = p[COLUMNS] ?: default.galleryColumns,
            lastBackup = p[BACKUP] ?: default.lastBackup,
        )
    }

    private companion object {
        val PUBLISHER = stringPreferencesKey("publisher")
        val QUALITY = intPreferencesKey("quality")
        val FPS = intPreferencesKey("fps")
        val OUTLINE = booleanPreferencesKey("outline")
        val OUTLINE_WIDTH = floatPreferencesKey("outline_width")
        val BACKGROUND = stringPreferencesKey("preview_background")
        val SEPARATE = booleanPreferencesKey("separate_audio")
        val SOUND = booleanPreferencesKey("include_sound")
        val NORMALIZE = booleanPreferencesKey("normalize_sound")
        val VIDEO_SIZE = intPreferencesKey("video_size")
        val COLUMNS = intPreferencesKey("gallery_columns")
        val BACKUP = longPreferencesKey("last_backup")
    }
}
