package eu.kanade.domain.extension.interactor

import dev.zacsweers.metro.Inject
import eu.kanade.domain.extension.model.Extensions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.anime.AnimeExtensionManager
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import mihon.domain.extension.model.ContentWarning

@Inject
class GetExtensionsByType(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
    // SY -->
    private val animeExtensionManager: AnimeExtensionManager,
    // SY <--
) {

    fun subscribe(): Flow<Extensions> {
        val enabledContentWarnings = preferences.enabledContentWarnings.get()

        return combine(
            preferences.enabledLanguages.changes(),
            extensionManager.loadedExtensionsFlow,
            extensionManager.notLoadedExtensionsFlow,
            extensionManager.availableExtensionsFlow,
            // SY -->
            animeExtensionManager.extensions,
            // SY <--
        ) { enabledLanguages, _loaded, _notLoaded, _available, /* SY --> */ _animeExtensions /* SY <-- */ ->
            val byName = compareBy<Extension, String>(String.CASE_INSENSITIVE_ORDER) { it.name }

            // SY -->
            val animeLoaded = _animeExtensions
                .filterIsInstance<AnimeExtension.Loaded>()
                .map { ext -> ext.toExtensionLoaded(_available) }
            val animeNotLoaded = _animeExtensions
                .filterIsInstance<AnimeExtension.NotLoaded>()
                .map { ext -> ext.toExtensionNotLoaded(_available) }
            val allLoaded = _loaded + animeLoaded
            val allNotLoaded = _notLoaded + animeNotLoaded
            // SY <--

            val (loadedUpdates, loaded) = /* SY --> */ allLoaded /* SY <-- */.partition { it.hasUpdate }
            val (notLoadedUpdates, notLoaded) = /* SY --> */ allNotLoaded /* SY <-- */.partition { it.hasUpdate }

            val updates = (loadedUpdates + notLoadedUpdates).sortedWith(byName)

            val installedSignatures = (/* SY --> */ allLoaded + allNotLoaded /* SY <-- */).groupBy({ it.pkgName }, { it.signatures })
            val available = _available
                .filter { extension ->
                    installedSignatures[extension.pkgName].orEmpty().none { extension.store.signingKey in it } &&
                        extension.contentWarning in enabledContentWarnings
                }
                .flatMap { ext ->
                    ext.sources.filter { it.lang in enabledLanguages }
                        .map {
                            ext.copy(
                                name = it.name,
                                lang = it.lang,
                                pkgName = "${ext.pkgName}-${it.id}",
                                sources = listOf(it),
                            )
                        }
                }
                .sortedWith(
                    compareBy<Extension.Available, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                        .thenBy { it.store.signingKey },
                )

            Extensions(
                updates = updates,
                loaded = loaded.sortedWith(
                    compareBy<Extension.Loaded> {
                        !it.isObsolete /* SY --> */ && !it.isRedundant /* SY <-- */
                    }.then(byName),
                ),
                available = available,
                notLoaded = notLoaded.sortedWith(byName),
            )
        }
    }

    // SY -->
    private fun AnimeExtension.Loaded.toExtensionLoaded(available: List<Extension.Available>): Extension.Loaded {
        val listing = available
            .filter { it.pkgName == pkgName && it.store.signingKey in signatures }
            .maxWithOrNull(compareBy<Extension.Available> { it.versionCode }.thenBy { it.libVersion })
        val hasUpdate = listing != null && (listing.versionCode > versionCode || listing.libVersion > libVersion)
        return Extension.Loaded(
            name = name,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            lang = lang,
            contentWarning = if (isNsfw) ContentWarning.NSFW else ContentWarning.SAFE,
            isShared = isShared,
            signatures = signatures,
            pkgFactory = pkgFactory,
            sources = emptyList(),
            hasUpdate = hasUpdate,
            isObsolete = available.isNotEmpty() && listing == null,
            store = listing?.store,
        )
    }

    private fun AnimeExtension.NotLoaded.toExtensionNotLoaded(available: List<Extension.Available>): Extension.NotLoaded {
        val listing = available
            .filter { it.pkgName == pkgName && it.store.signingKey in signatures }
            .maxWithOrNull(compareBy<Extension.Available> { it.versionCode }.thenBy { it.libVersion })
        val hasUpdate = listing != null && (
            listing.versionCode > versionCode ||
                (libVersion != null && listing.libVersion > libVersion)
            )
        val mappedReason = when (val r = reason) {
            AnimeExtension.NotLoaded.Reason.Malformed -> Extension.NotLoaded.Reason.Malformed
            AnimeExtension.NotLoaded.Reason.UnsupportedLibVersion -> Extension.NotLoaded.Reason.UnsupportedLibVersion
            AnimeExtension.NotLoaded.Reason.Unsigned -> Extension.NotLoaded.Reason.Unsigned
            is AnimeExtension.NotLoaded.Reason.Untrusted -> Extension.NotLoaded.Reason.Untrusted(r.signature)
            is AnimeExtension.NotLoaded.Reason.Failed -> Extension.NotLoaded.Reason.Failed(r.message, "")
        }
        return Extension.NotLoaded(
            name = name,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            isShared = isShared,
            contentWarning = if (isNsfw) ContentWarning.NSFW else ContentWarning.SAFE,
            signatures = signatures,
            libVersion = libVersion,
            lang = lang,
            hasUpdate = hasUpdate,
            store = listing?.store,
            reason = mappedReason,
        )
    }
    // SY <--
}
