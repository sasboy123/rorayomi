package eu.kanade.tachiyomi.animesource.model

import android.net.Uri
import okhttp3.Headers

/**
 * SY-specific file
 * Supports both extensions-lib 14/15 constructors and 16-era properties (resolution, timestamps, mpvArgs).
 */
open class Video(
    var url: String,
    val quality: String,
    var videoUrl: String?,
    val headers: Headers? = null,
    val subtitleTracks: List<Track> = emptyList(),
    val audioTracks: List<Track> = emptyList(),
    var initialized: Boolean = false,
    var timestamps: List<TimeStamp> = emptyList(),
    var internalData: String = "",
    var preferred: Boolean = false,
    var resolution: Int? = null,
    val mpvArgs: List<Pair<String, String>> = emptyList(),
    val ffmpegStreamArgs: List<Pair<String, String>> = emptyList(),
    val ffmpegVideoArgs: List<Pair<String, String>> = emptyList(),
) {
    val videoTitle: String
        get() = quality

    @Transient
    @Volatile
    var status: State = State.QUEUE

    var uri: Uri? = null

    constructor(
        url: String,
        quality: String,
        videoUrl: String?,
        uri: Uri? = null,
        headers: Headers? = null,
    ) : this(
        url = url,
        quality = quality,
        videoUrl = videoUrl,
        headers = headers,
        subtitleTracks = emptyList(),
    ) {
        this.uri = uri
    }

    enum class State {
        QUEUE,
        LOAD_VIDEO,
        READY,
        ERROR,
    }
}
