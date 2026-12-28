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
    private val _extensions = MutableStateFlow<List<AnimeExtension>>(emptyList())
    val extensions: StateFlow<List<AnimeExtension>> = _extensions.asStateFlow()

    private val _sources = MutableStateFlow<List<AnimeSource>>(emptyList())
    val sources: StateFlow<List<AnimeSource>> = _sources.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    fun refresh() {
        scope.launch {
            _isLoading.value = true
            try {
                val loaded = AnimeExtensionLoader.loadExtensions(context)
                _extensions.value = loaded
                _sources.value = loaded
                    .filterIsInstance<AnimeExtension.Loaded>()
                    .flatMap { it.sources }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun getSource(sourceId: Long): AnimeSource? = _sources.value.firstOrNull { it.id == sourceId }

    fun trust(pkgName: String, versionCode: Long, signatureHash: String) {
        trustExtension.trust(pkgName, versionCode, signatureHash)
        refresh()
    }
}
