package mihon.core.downloadrs

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import logcat.asLog
import logcat.logcat
import mihon.core.downloadrs.uniffi.DownloadEngineHandle
import mihon.core.downloadrs.uniffi.DownloadEventListener
import mihon.core.downloadrs.uniffi.FfiDownloadEvent
import mihon.core.downloadrs.uniffi.FfiDownloadJobRecord
import mihon.core.downloadrs.uniffi.FfiEngineConfig
import mihon.core.downloadrs.uniffi.FfiHlsOutputMode
import mihon.core.downloadrs.uniffi.FfiHttpHeader
import mihon.core.downloadrs.uniffi.FfiJobPayload
import mihon.core.downloadrs.uniffi.FfiJobRequest
import mihon.core.downloadrs.uniffi.FfiPageRequest
import java.io.File

/**
 * SY-specific file
 * Manages the lifecycle and UniFFI boundary for the Rust download engine.
 */
@Inject
@SingleIn(AppScope::class)
class RustDownloadClient(
    private val context: Context,
) {
    private val initLock = Mutex()

    @Volatile
    private var handle: DownloadEngineHandle? = null

    private val _events = MutableSharedFlow<FfiDownloadEvent>(
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<FfiDownloadEvent> = _events.asSharedFlow()

    private val listener = object : DownloadEventListener {
        override fun onEvent(event: FfiDownloadEvent) {
            _events.tryEmit(event)
        }
    }

    suspend fun ensureStarted(
        maxConcurrentJobs: Int = 3,
        maxConcurrentPerHost: Int = 2,
        maxSegmentsPerJob: Int = 4,
    ): DownloadEngineHandle = withContext(Dispatchers.IO) {
        handle?.let { return@withContext it }
        initLock.withLock {
            handle?.let { return@withLock it }
            val stateFile = File(context.noBackupFilesDir, "rust_download_queue.json")
            val config = FfiEngineConfig(
                stateFile = stateFile.absolutePath,
                maxConcurrentJobs = maxConcurrentJobs.coerceAtLeast(1).toUInt(),
                maxConcurrentPerHost = maxConcurrentPerHost.coerceAtLeast(1).toUInt(),
                maxSegmentsPerJob = maxSegmentsPerJob.coerceAtLeast(1).toUInt(),
                maxRetries = 3u,
                retryBaseDelayMs = 500uL,
                connectTimeoutMs = 15_000uL,
                readTimeoutMs = 30_000uL,
            )
            val created = DownloadEngineHandle.open(config)
            created.setEventListener(listener)
            created.start()
            handle = created
            logcat(LogPriority.INFO) { "Started Rust download engine at ${stateFile.absolutePath}" }
            created
        }
    }

    fun isAvailable(): Boolean {
        return try {
            System.loadLibrary("rorayomi_download_engine")
            true
        } catch (err: UnsatisfiedLinkError) {
            logcat(LogPriority.WARN) { "Rust download engine native library unavailable\n${err.asLog()}" }
            false
        }
    }

    suspend fun enqueueMangaPages(
        id: String,
        label: String,
        outputDir: String,
        pages: List<FfiPageRequest>,
        priority: Int = 0,
    ): FfiDownloadJobRecord = withContext(Dispatchers.IO) {
        val engine = ensureStarted()
        engine.enqueue(
            FfiJobRequest(
                id = id,
                label = label,
                priority = priority,
                payload = FfiJobPayload.MangaPages(
                    pages = pages,
                    outputDir = outputDir,
                ),
            ),
        )
    }

    suspend fun enqueueDirectFile(
        id: String,
        label: String,
        url: String,
        headers: List<FfiHttpHeader>,
        outputPath: String,
        priority: Int = 0,
    ): FfiDownloadJobRecord = withContext(Dispatchers.IO) {
        val engine = ensureStarted()
        engine.enqueue(
            FfiJobRequest(
                id = id,
                label = label,
                priority = priority,
                payload = FfiJobPayload.DirectFile(
                    url = url,
                    headers = headers,
                    outputPath = outputPath,
                ),
            ),
        )
    }

    suspend fun enqueueHlsStream(
        id: String,
        label: String,
        playlistUrl: String,
        headers: List<FfiHttpHeader>,
        outputDir: String,
        outputStem: String,
        preferredHeight: UInt? = null,
        outputMode: FfiHlsOutputMode = FfiHlsOutputMode.CONCATENATED_WITH_REMUX,
        priority: Int = 0,
    ): FfiDownloadJobRecord = withContext(Dispatchers.IO) {
        val engine = ensureStarted()
        engine.enqueue(
            FfiJobRequest(
                id = id,
                label = label,
                priority = priority,
                payload = FfiJobPayload.HlsStream(
                    playlistUrl = playlistUrl,
                    headers = headers,
                    outputDir = outputDir,
                    outputStem = outputStem,
                    preferredHeight = preferredHeight,
                    outputMode = outputMode,
                ),
            ),
        )
    }

    suspend fun pause(jobId: String) = withContext(Dispatchers.IO) {
        ensureStarted().pause(jobId)
    }

    suspend fun resume(jobId: String) = withContext(Dispatchers.IO) {
        ensureStarted().resume(jobId)
    }

    suspend fun cancel(jobId: String) = withContext(Dispatchers.IO) {
        ensureStarted().cancel(jobId)
    }

    suspend fun remove(jobId: String) = withContext(Dispatchers.IO) {
        ensureStarted().remove(jobId)
    }

    suspend fun listJobs(): List<FfiDownloadJobRecord> = withContext(Dispatchers.IO) {
        ensureStarted().listJobs()
    }

    suspend fun getJob(jobId: String): FfiDownloadJobRecord? = withContext(Dispatchers.IO) {
        ensureStarted().getJob(jobId)
    }

    suspend fun shutdown() = withContext(Dispatchers.IO) {
        initLock.withLock {
            handle?.shutdown()
            handle = null
        }
    }
}
