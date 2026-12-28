package mihon.data.extension.service

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.awaitSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.okio.decodeFromBufferedSource
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import mihon.data.extension.model.NetworkAnimeExtensionStore
import mihon.data.extension.model.NetworkExtensionStore
import mihon.data.extension.model.NetworkLegacyExtension
import mihon.data.extension.model.NetworkLegacyExtensionRepo
import mihon.data.extension.model.toAvailableExtensions
import mihon.domain.extension.model.ExtensionStore
import okio.BufferedSource
import okio.buffer
import okio.gzip
import tachiyomi.core.common.util.system.logcat
import kotlin.coroutines.cancellation.CancellationException

@Inject
@SingleIn(AppScope::class)
class ExtensionStoreService(
    private val network: NetworkHelper,
    private val json: Json,
    private val protoBuf: ProtoBuf,
) {
    suspend fun fetch(indexUrl: String): Result<ExtensionStore> = withContext(Dispatchers.IO) { fetchStore(indexUrl) }

    private suspend fun fetchStore(indexUrl: String): Result<ExtensionStore> {
        var updatedIndexUrl: String = indexUrl
        return try {
            val response = network.client.newCall(GET(updatedIndexUrl)).awaitSuccess()
            val store = response.body.source().decompressIfGzipped().use { source ->
                val networkStore = when (source.peek().readByte()) {
                    // "[..."
                    0x5B.toByte() -> run {
                        if (!indexUrl.endsWith("/index.min.json")) {
                            throw IllegalArgumentException("Provided legacy store url is not valid")
                        }
                        updatedIndexUrl = indexUrl.replace("/index.min.json", "/repo.json")
                        network.client.newCall(GET(updatedIndexUrl)).awaitSuccess().body.source().use {
                            json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(it)
                        }
                    }
                    // "{..."
                    0x7B.toByte() -> try {
                        json.decodeFromBufferedSource<NetworkLegacyExtensionRepo>(source.peek())
                    } catch (_: IllegalArgumentException) {
                        // SY -->
                        decodeExtensionStoreJson(source)
                        // SY <--
                    }
                    // SY -->
                    else -> decodeExtensionStoreProto(source.readByteArray())
                    // SY <--
                }

                if (networkStore is NetworkLegacyExtensionRepo && networkStore.indexV2 != null) {
                    return fetchStore(networkStore.indexV2)
                }

                networkStore.toExtensionStore(updatedIndexUrl)
            }
            Result.success(store)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) {
                "Failed to add extension store '$updatedIndexUrl'"
            }
            Result.failure(e)
        }
    }

    suspend fun getExtensions(store: ExtensionStore): Result<List<Extension.Available>> = withContext(Dispatchers.IO) {
        try {
            val extensions = if (store.extensionListUrl != null) {
                val response = network.client.newCall(GET(store.extensionListUrl!!)).awaitSuccess()
                response.body.source().decompressIfGzipped().use { source ->
                    when (source.peek().readByte()) {
                        // "{..."
                        // SY -->
                        0x7B.toByte() -> decodeExtensionListJson(source)
                        else -> decodeExtensionListProto(source.readByteArray())
                        // SY <--
                    }
                        .toAvailableExtensions(store)
                }
            } else if (!store.isLegacy) {
                val response = network.client.newCall(GET(store.indexUrl)).awaitSuccess()
                response.body.source().decompressIfGzipped().use { source ->
                    when (source.peek().readByte()) {
                        // "{..."
                        // SY -->
                        0x7B.toByte() -> decodeExtensionStoreJson(source)
                        else -> decodeExtensionStoreProto(source.readByteArray())
                        // SY <--
                    }
                        .extensionList!!
                        .toAvailableExtensions(store)
                }
            } else {
                val storeBaseUrl = store.indexUrl.removeSuffix("/repo.json")
                val response = network.client.newCall(GET("$storeBaseUrl/index.min.json")).awaitSuccess()
                response.body.source().use { source ->
                    json.decodeFromBufferedSource<List<NetworkLegacyExtension>>(source)
                        .map { it.toAvailableExtension(store, storeBaseUrl) }
                }
            }
            Result.success(extensions)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // SY -->
    private fun decodeExtensionStoreProto(bytes: ByteArray): NetworkExtensionStore {
        return try {
            protoBuf.decodeFromByteArray<NetworkExtensionStore>(bytes)
        } catch (_: SerializationException) {
            protoBuf.decodeFromByteArray<NetworkAnimeExtensionStore>(bytes).toNetworkExtensionStore()
        }
    }

    private fun decodeExtensionListProto(bytes: ByteArray): NetworkExtensionStore.ExtensionList {
        return try {
            protoBuf.decodeFromByteArray<NetworkExtensionStore.ExtensionList>(bytes)
        } catch (_: SerializationException) {
            protoBuf.decodeFromByteArray<NetworkAnimeExtensionStore.ExtensionList>(bytes).toNetworkExtensionList()
        }
    }

    private fun decodeExtensionStoreJson(source: BufferedSource): NetworkExtensionStore {
        return try {
            json.decodeFromBufferedSource<NetworkExtensionStore>(source.peek())
        } catch (_: SerializationException) {
            json.decodeFromBufferedSource<NetworkAnimeExtensionStore>(source).toNetworkExtensionStore()
        }
    }

    private fun decodeExtensionListJson(source: BufferedSource): NetworkExtensionStore.ExtensionList {
        return try {
            json.decodeFromBufferedSource<NetworkExtensionStore.ExtensionList>(source.peek())
        } catch (_: SerializationException) {
            json.decodeFromBufferedSource<NetworkAnimeExtensionStore.ExtensionList>(source).toNetworkExtensionList()
        }
    }

    // SY <--
    private fun BufferedSource.decompressIfGzipped(): BufferedSource {
        val isGzip = peek().use { peeked ->
            try {
                peeked.readShort().toInt() == 0x1f8b
            } catch (_: Exception) {
                false
            }
        }

        return if (isGzip) gzip().buffer() else this
    }
}
