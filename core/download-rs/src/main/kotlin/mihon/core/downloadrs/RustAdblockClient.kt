package mihon.core.downloadrs

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import logcat.asLog
import logcat.logcat
import mihon.core.downloadrs.uniffi.AdblockEngineHandle
import java.io.File

/**
 * SY-specific file
 * Manages the lifecycle and UniFFI boundary for the Brave `adblock-rust` filter engine.
 */
object RustAdblockClient {
    private const val ENGINE_FILE_NAME = "adblock_engine.bin"
    private const val META_FILE_NAME = "adblock_engine.meta"

    private val lock = Mutex()

    @Volatile
    private var handle: AdblockEngineHandle? = null

    @Volatile
    private var nativeLoaded: Boolean? = null

    fun isAvailable(): Boolean {
        nativeLoaded?.let { return it }
        val loaded = try {
            System.loadLibrary("rorayomi_download_engine")
            true
        } catch (err: UnsatisfiedLinkError) {
            logcat(LogPriority.WARN) { "Rust adblock native library unavailable\n${err.asLog()}" }
            false
        }
        nativeLoaded = loaded
        return loaded
    }

    fun loadedRuleCount(): Int = handle?.ruleCount()?.toInt() ?: 0

    fun isLoaded(): Boolean = handle != null

    fun shouldBlock(url: String, sourceUrl: String, requestType: String): Boolean? {
        val current = handle ?: return null
        return runCatching {
            current.shouldBlock(url = url, sourceUrl = sourceUrl, requestType = requestType)
        }.getOrNull()
    }

    fun cosmeticCss(url: String): String {
        val current = handle ?: return ""
        return runCatching { current.cosmeticCss(url) }.getOrDefault("")
    }

    fun cacheFile(context: Context): File = File(context.noBackupFilesDir, ENGINE_FILE_NAME)

    private fun metaFile(context: Context): File = File(context.noBackupFilesDir, META_FILE_NAME)

    fun lastUpdatedMillis(context: Context): Long {
        val file = metaFile(context)
        if (!file.isFile) return 0L
        return runCatching {
            file.readText().lineSequence().firstOrNull()?.toLongOrNull() ?: 0L
        }.getOrDefault(0L)
    }

    suspend fun loadFromCache(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (!isAvailable()) return@withContext false
        if (handle != null) return@withContext true
        lock.withLock {
            if (handle != null) return@withLock true
            val bin = cacheFile(context)
            if (!bin.isFile || bin.length() == 0L) return@withLock false
            val ruleCount = runCatching {
                metaFile(context).readText().lineSequence().drop(1).firstOrNull()?.toUIntOrNull() ?: 0u
            }.getOrDefault(0u)
            runCatching {
                val bytes = bin.readBytes()
                handle = AdblockEngineHandle.fromSerialized(bytes, ruleCount)
                logcat(LogPriority.INFO) { "Loaded cached adblock-rust engine ($ruleCount rules, ${bytes.size} bytes)" }
                true
            }.getOrElse { err ->
                logcat(LogPriority.WARN) { "Failed to load cached adblock engine, clearing\n${err.asLog()}" }
                bin.delete()
                false
            }
        }
    }

    suspend fun replaceFromLists(context: Context, lists: List<String>): Int = withContext(Dispatchers.IO) {
        if (!isAvailable() || lists.isEmpty()) return@withContext 0
        lock.withLock {
            val existing = handle
            val count = if (existing == null) {
                val created = AdblockEngineHandle.fromLists(lists)
                handle = created
                created.ruleCount()
            } else {
                existing.reloadLists(lists)
            }
            val current = handle ?: return@withLock 0
            runCatching {
                val bytes = current.serialize()
                val tmp = File(context.noBackupFilesDir, "$ENGINE_FILE_NAME.tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(cacheFile(context))
                metaFile(context).writeText("${System.currentTimeMillis()}\n$count")
                logcat(LogPriority.INFO) { "Compiled adblock-rust engine ($count rules, ${bytes.size} bytes)" }
            }.onFailure { err ->
                logcat(LogPriority.WARN) { "Failed to persist adblock engine\n${err.asLog()}" }
            }
            count.toInt()
        }
    }
}
