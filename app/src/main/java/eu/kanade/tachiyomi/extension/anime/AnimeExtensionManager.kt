package eu.kanade.tachiyomi.extension.anime

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.extension.anime.util.AnimeExtensionLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mihon.core.metro.AppCoroutineScope

/**
 * SY-specific file
 * Manages discovered Aniyomi/Animiru/Kuukiyomi anime extensions and their live [AnimeSource] instances.
 */
@Inject
@SingleIn(AppScope::class)
class AnimeExtensionManager(
    private val context: Context,
    private val trustExtension: TrustExtension,
    @AppCoroutineScope private val scope: CoroutineScope,
) {
    private val loadMutex = Mutex()

    private val _extensions = MutableStateFlow<List<AnimeExtension>>(emptyList())
    val extensions: StateFlow<List<AnimeExtension>> = _extensions.asStateFlow()

    private val _sources = MutableStateFlow<List<AnimeSource>>(emptyList())
    val sources: StateFlow<List<AnimeSource>> = _sources.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        scope.launch {
            loadMutex.withLock {
                _isLoading.value = true
                try {
                    val loaded = AnimeExtensionLoader.loadExtensions(context)
                    updateState(loaded)
                } finally {
                    _isLoading.value = false
                }
            }
        }
    }

    suspend fun onPackageInstalled(pkgName: String) {
        val loaded = AnimeExtensionLoader.loadExtensionFromPkgName(context, pkgName) ?: return
        loadMutex.withLock {
            val updated = _extensions.value
                .filterNot { it.pkgName == pkgName } + loaded
            updateState(updated)
        }
    }

    suspend fun onPackageRemoved(pkgName: String) {
        loadMutex.withLock {
            val current = _extensions.value
            if (current.none { it.pkgName == pkgName }) return
            updateState(current.filterNot { it.pkgName == pkgName })
        }
    }

    private fun updateState(loaded: List<AnimeExtension>) {
        _extensions.value = loaded
        _sources.value = loaded
            .filterIsInstance<AnimeExtension.Loaded>()
            .flatMap { it.sources }
    }

    fun getSource(sourceId: Long): AnimeSource? = _sources.value.firstOrNull { it.id == sourceId }

    fun trust(pkgName: String, versionCode: Long, signatureHash: String) {
        trustExtension.trust(pkgName, versionCode, signatureHash)
        refresh()
    }
}
