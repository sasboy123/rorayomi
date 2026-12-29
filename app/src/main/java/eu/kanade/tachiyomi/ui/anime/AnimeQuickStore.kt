package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.floor

/**
 * SY-specific file
 * Lightweight local store for anime Continue Watching and hero "+ List" state
 * without requiring SQLDelight schema migrations.
 */
@Serializable
data class ContinueWatchingEntry(
    val sourceId: Long,
    val animeUrl: String,
    val animeTitle: String,
    val thumbnailUrl: String? = null,
    val episodeBadge: String,
    val updatedAt: Long,
)

object AnimeQuickStore {
    private const val PREFS_NAME = "anime_quick_store"
    private const val KEY_CONTINUE = "continue_watching_v1"
    private const val KEY_SAVED = "saved_list_v1"
    private const val MAX_CONTINUE_ITEMS = 30

    private val json = Json { ignoreUnknownKeys = true }

    private var loaded = false
    private val _continueWatching = MutableStateFlow<List<ContinueWatchingEntry>>(emptyList())
    val continueWatching: StateFlow<List<ContinueWatchingEntry>> = _continueWatching.asStateFlow()

    private val _savedKeys = MutableStateFlow<Set<String>>(emptySet())
    val savedKeys: StateFlow<Set<String>> = _savedKeys.asStateFlow()

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val rawContinue = prefs.getString(KEY_CONTINUE, null)
            _continueWatching.value = rawContinue?.let {
                runCatching { json.decodeFromString<List<ContinueWatchingEntry>>(it) }.getOrNull()
            }.orEmpty()
            _savedKeys.value = prefs.getStringSet(KEY_SAVED, null)?.toSet().orEmpty()
            loaded = true
        }
    }

    fun savedKey(sourceId: Long, animeUrl: String): String = "$sourceId|$animeUrl"

    fun toggleSaved(context: Context, sourceId: Long, animeUrl: String) {
        ensureLoaded(context)
        val key = savedKey(sourceId, animeUrl)
        val updated = _savedKeys.value.toMutableSet().apply {
            if (!add(key)) remove(key)
        }.toSet()
        _savedKeys.value = updated
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit {
                putStringSet(KEY_SAVED, updated)
            }
    }

    fun recordWatched(
        context: Context,
        sourceId: Long,
        animeUrl: String,
        animeTitle: String,
        thumbnailUrl: String?,
        episodeNumber: Float,
        episodeName: String,
    ) {
        ensureLoaded(context)
        val badge = formatEpisodeBadge(episodeNumber, episodeName)
        val entry = ContinueWatchingEntry(
            sourceId = sourceId,
            animeUrl = animeUrl,
            animeTitle = animeTitle,
            thumbnailUrl = thumbnailUrl,
            episodeBadge = badge,
            updatedAt = System.currentTimeMillis(),
        )
        val updated = buildList {
            add(entry)
            _continueWatching.value
                .filterNot { it.sourceId == sourceId && it.animeUrl == animeUrl }
                .take(MAX_CONTINUE_ITEMS - 1)
                .let(::addAll)
        }
        _continueWatching.value = updated
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit {
                putString(KEY_CONTINUE, json.encodeToString(updated))
            }
    }

    private fun formatEpisodeBadge(episodeNumber: Float, episodeName: String): String {
        if (episodeNumber >= 0f) {
            val numberText = if (episodeNumber == floor(episodeNumber)) {
                episodeNumber.toInt().toString()
            } else {
                episodeNumber.toString()
            }
            return "E$numberText"
        }
        return episodeName.take(8).ifBlank { "EP" }
    }
}
