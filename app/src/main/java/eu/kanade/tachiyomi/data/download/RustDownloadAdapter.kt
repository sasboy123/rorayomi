package eu.kanade.tachiyomi.data.download

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.SharedFlow
import mihon.core.downloadrs.RustDownloadClient
import mihon.core.downloadrs.uniffi.FfiDownloadEvent
import mihon.core.downloadrs.uniffi.FfiDownloadJobRecord
import mihon.core.downloadrs.uniffi.FfiHlsOutputMode
import mihon.core.downloadrs.uniffi.FfiHttpHeader
import mihon.core.downloadrs.uniffi.FfiPageRequest
import tachiyomi.domain.download.service.DownloadPreferences

/**
 * SY-specific file
 * Feature-flagged bridge exposing the shared Rust download engine to manga and anime callers.
 */
@Inject
@SingleIn(AppScope::class)
class RustDownloadAdapter(
    private val client: RustDownloadClient,
    private val downloadPreferences: DownloadPreferences,
) {
    val events: SharedFlow<FfiDownloadEvent> = client.events

    fun isEnabled(): Boolean {
        return downloadPreferences.useRustDownloadEngine.get() && client.isAvailable()
    }

    suspend fun start() {
        if (!isEnabled()) return
        client.ensureStarted(
            maxConcurrentJobs = downloadPreferences.parallelSourceLimit.get(),
            maxConcurrentPerHost = 2,
            maxSegmentsPerJob = downloadPreferences.parallelPageLimit.get(),
        )
    }

    suspend fun enqueueMangaChapter(
        chapterId: Long,
        label: String,
        outputDir: String,
        pages: List<FfiPageRequest>,
        priority: Int = 0,
    ): FfiDownloadJobRecord {
        return client.enqueueMangaPages(
            id = "manga:$chapterId",
            label = label,
            outputDir = outputDir,
            pages = pages,
            priority = priority,
        )
    }

    suspend fun enqueueAnimeDirect(
        episodeId: String,
        label: String,
        url: String,
        headers: Map<String, String>,
        outputPath: String,
        priority: Int = 0,
    ): FfiDownloadJobRecord {
        return client.enqueueDirectFile(
            id = "anime:$episodeId",
            label = label,
            url = url,
            headers = headers.toFfiHeaders(),
            outputPath = outputPath,
            priority = priority,
        )
    }

    suspend fun enqueueAnimeHls(
        episodeId: String,
        label: String,
        playlistUrl: String,
        headers: Map<String, String>,
        outputDir: String,
        outputStem: String,
        preferredHeight: Int? = null,
        outputMode: FfiHlsOutputMode = FfiHlsOutputMode.CONCATENATED_WITH_REMUX,
        priority: Int = 0,
    ): FfiDownloadJobRecord {
        return client.enqueueHlsStream(
            id = "anime:$episodeId",
            label = label,
            playlistUrl = playlistUrl,
            headers = headers.toFfiHeaders(),
            outputDir = outputDir,
            outputStem = outputStem,
            preferredHeight = preferredHeight?.takeIf { it > 0 }?.toUInt(),
            outputMode = outputMode,
            priority = priority,
        )
    }

    suspend fun pause(jobId: String) = client.pause(jobId)

    suspend fun resume(jobId: String) = client.resume(jobId)

    suspend fun cancel(jobId: String) = client.cancel(jobId)

    suspend fun remove(jobId: String) = client.remove(jobId)

    suspend fun listJobs(): List<FfiDownloadJobRecord> = client.listJobs()

    suspend fun shutdown() = client.shutdown()

    private fun Map<String, String>.toFfiHeaders(): List<FfiHttpHeader> {
        return entries.map { (name, value) ->
            FfiHttpHeader(name = name, value = value)
        }
    }
}
