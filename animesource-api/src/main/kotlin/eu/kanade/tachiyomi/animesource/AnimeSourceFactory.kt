package eu.kanade.tachiyomi.animesource

/**
 * SY-specific file
 */
interface AnimeSourceFactory {
    fun createSources(): List<AnimeSource>
}
