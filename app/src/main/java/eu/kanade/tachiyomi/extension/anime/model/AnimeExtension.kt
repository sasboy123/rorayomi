package eu.kanade.tachiyomi.extension.anime.model

import eu.kanade.tachiyomi.animesource.AnimeSource

/**
 * SY-specific file
 */
sealed class AnimeExtension {

    abstract val name: String
    abstract val pkgName: String
    abstract val versionName: String
    abstract val versionCode: Long
    abstract val lang: String?
    abstract val isNsfw: Boolean
    abstract val signatures: List<String>

    data class Loaded(
        override val name: String,
        override val pkgName: String,
        override val versionName: String,
        override val versionCode: Long,
        val libVersion: Double,
        override val lang: String,
        override val isNsfw: Boolean,
        val sources: List<AnimeSource>,
        val pkgFactory: String?,
        val isShared: Boolean,
        override val signatures: List<String>,
    ) : AnimeExtension()

    data class NotLoaded(
        override val name: String,
        override val pkgName: String,
        override val versionName: String,
        override val versionCode: Long,
        override val isNsfw: Boolean,
        val isShared: Boolean,
        override val signatures: List<String>,
        val libVersion: Double? = null,
        val reason: Reason,
    ) : AnimeExtension() {
        override val lang: String? = null

        sealed interface Reason {
            data object Malformed : Reason
            data object UnsupportedLibVersion : Reason
            data object Unsigned : Reason
            data class Untrusted(val signature: String) : Reason
            data class Failed(val message: String) : Reason
        }
    }
}
