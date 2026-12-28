package eu.kanade.tachiyomi.animesource.model

/**
 * SY-specific file
 * Mirrors Aniyomi's AnimeUpdateStrategy contract for anime extension compatibility.
 */
enum class AnimeUpdateStrategy {
    ALWAYS_UPDATE,
    ONLY_FETCH_ONCE,
}
