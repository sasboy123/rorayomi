package eu.kanade.tachiyomi.animesource.online

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime

/**
 * SY-specific file
 */
interface ResolvableAnimeSource : AnimeSource {
    suspend fun getUriType(uri: String): UriType
    suspend fun getAnime(uri: String): SAnime?
}

sealed interface UriType {
    data object Anime : UriType
    data object Episode : UriType
    data object Unknown : UriType
}
