package eu.kanade.tachiyomi.extension.anime.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.data.dalvik.DelegateLastClassLoaderCompat
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.core.common.util.system.logcat
import java.io.File

/**
 * SY-specific file
 * Discovers and loads Aniyomi/Animiru/Kuukiyomi APK extensions into [AnimeSource] instances.
 * Keeps private anime extensions under `files/anime_exts/` separate from manga extensions.
 */
internal object AnimeExtensionLoader {

    private const val EXTENSION_FEATURE = "tachiyomi.animeextension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.animeextension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.animeextension.factory"
    private const val METADATA_NSFW = "tachiyomi.animeextension.nsfw"

    private const val LIB_VERSION_MIN = 14.0
    private const val LIB_VERSION_MAX = 16.99

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private const val PRIVATE_EXTENSION_EXT = "ext"

    private fun getPrivateExtensionDir(context: Context): File = File(context.filesDir, "anime_exts")

    suspend fun loadExtensions(context: Context): List<AnimeExtension> {
        val trustExtension = context.appGraph.trustExtension
        val stores = context.appGraph.extensionStoreRepository.getAllAsFlow().first()
        val pkgManager = context.packageManager

        val installedPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pkgManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
        } else {
            pkgManager.getInstalledPackages(PACKAGE_FLAGS)
        }

        val sharedPkgs = installedPkgs
            .asSequence()
            .filter(::isPackageAnAnimeExtension)
            .map { AnimeExtensionInfo(packageInfo = it, isShared = true) }

        val privatePkgs = getPrivateExtensionDir(context)
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.extension == PRIVATE_EXTENSION_EXT }
            ?.mapNotNull { file ->
                if (file.canWrite()) {
                    file.setReadOnly()
                }
                val path = file.absolutePath
                pkgManager.getPackageArchiveInfo(path, PACKAGE_FLAGS)
                    ?.also { pkg -> pkg.applicationInfo?.fixBasePaths(path) }
            }
            ?.filter(::isPackageAnAnimeExtension)
            ?.map { AnimeExtensionInfo(packageInfo = it, isShared = false) }
            ?.toList()
            .orEmpty()

        val privateByName = privatePkgs.groupBy { it.packageInfo.packageName }
        val extPkgs = (sharedPkgs + privatePkgs)
            .distinctBy { it.packageInfo.packageName }
            .mapNotNull { pkg ->
                val privateMatch = privateByName[pkg.packageInfo.packageName]?.singleOrNull()
                selectPackage(pkg, privateMatch)
            }
            .toList()

        if (extPkgs.isEmpty()) return emptyList()

        return withContext(Dispatchers.IO) {
            extPkgs
                .map { info ->
                    async { loadExtensionCatching(context, info, trustExtension, stores) }
                }
                .awaitAll()
        }
    }

    suspend fun loadExtensionFromPkgName(context: Context, pkgName: String): AnimeExtension? {
        val privateFile = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXT")
        val privatePkg = if (privateFile.isFile) {
            if (privateFile.canWrite()) {
                privateFile.setReadOnly()
            }
            context.packageManager.getPackageArchiveInfo(privateFile.absolutePath, PACKAGE_FLAGS)
                ?.takeIf(::isPackageAnAnimeExtension)
                ?.let { pkg ->
                    pkg.applicationInfo?.fixBasePaths(privateFile.absolutePath)
                    AnimeExtensionInfo(packageInfo = pkg, isShared = false)
                }
        } else {
            null
        }

        val sharedPkg = try {
            context.packageManager.getPackageInfo(pkgName, PACKAGE_FLAGS)
                .takeIf(::isPackageAnAnimeExtension)
                ?.let { pkg -> AnimeExtensionInfo(packageInfo = pkg, isShared = true) }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        val info = selectPackage(sharedPkg, privatePkg) ?: return null
        return loadExtensionCatching(
            context = context,
            info = info,
            trustExtension = context.appGraph.trustExtension,
            stores = context.appGraph.extensionStoreRepository.getAll(),
        )
    }

    private suspend fun loadExtensionCatching(
        context: Context,
        info: AnimeExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
    ): AnimeExtension {
        return try {
            loadExtension(context, info, trustExtension, stores)
        } catch (e: Throwable) {
            val pkgInfo = info.packageInfo
            logcat(LogPriority.ERROR, e) { "Anime extension load error: ${pkgInfo.packageName}" }
            AnimeExtension.NotLoaded(
                name = pkgInfo.packageName,
                pkgName = pkgInfo.packageName,
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
                isNsfw = false,
                isShared = info.isShared,
                signatures = ExtensionLoader.getSignatures(pkgInfo).orEmpty(),
                reason = AnimeExtension.NotLoaded.Reason.Failed(e.message ?: e::class.simpleName.orEmpty()),
            )
        }
    }

    private suspend fun loadExtension(
        context: Context,
        info: AnimeExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
    ): AnimeExtension {
        val pkgManager = context.packageManager
        val pkgInfo = info.packageInfo
        val appInfo = pkgInfo.applicationInfo
        val metaData = appInfo?.metaData
        val pkgName = pkgInfo.packageName
        val extName = appInfo?.let {
            pkgManager.getApplicationLabel(it).toString().substringAfter("Aniyomi: ")
        } ?: pkgName
        val versionName = pkgInfo.versionName.orEmpty()
        val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
        val signatures = ExtensionLoader.getSignatures(pkgInfo).orEmpty()
        val isNsfw = metaData?.getInt(METADATA_NSFW) == 1

        fun notLoaded(
            reason: AnimeExtension.NotLoaded.Reason,
            libVersion: Double? = null,
        ) = AnimeExtension.NotLoaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            isNsfw = isNsfw,
            isShared = info.isShared,
            signatures = signatures,
            libVersion = libVersion,
            reason = reason,
        )

        if (appInfo == null || metaData == null || versionName.isEmpty()) {
            return notLoaded(AnimeExtension.NotLoaded.Reason.Malformed)
        }

        val libVersion = versionName.substringBeforeLast('.').toDoubleOrNull()
        if (libVersion == null || libVersion < LIB_VERSION_MIN || libVersion > LIB_VERSION_MAX) {
            return notLoaded(AnimeExtension.NotLoaded.Reason.UnsupportedLibVersion, libVersion)
        }

        if (signatures.isEmpty()) {
            return notLoaded(AnimeExtension.NotLoaded.Reason.Unsigned, libVersion)
        }
        if (!trustExtension.isTrusted(pkgInfo, signatures, stores)) {
            return notLoaded(AnimeExtension.NotLoaded.Reason.Untrusted(signatures.last()), libVersion)
        }

        val classLoader = try {
            DelegateLastClassLoaderCompat(appInfo.sourceDir, null, context.classLoader)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Anime extension classloader error: $extName ($pkgName)" }
            return notLoaded(
                AnimeExtension.NotLoaded.Reason.Failed(e.message ?: e::class.simpleName.orEmpty()),
                libVersion,
            )
        }

        val sourceClasses = metaData.getString(METADATA_SOURCE_CLASS)
        if (sourceClasses.isNullOrBlank()) {
            return notLoaded(AnimeExtension.NotLoaded.Reason.Malformed, libVersion)
        }

        val sources = sourceClasses
            .split(";")
            .map { raw ->
                val cls = raw.trim()
                if (cls.startsWith(".")) pkgName + cls else cls
            }
            .flatMap { className ->
                when (val instance = Class.forName(className, false, classLoader).getDeclaredConstructor().newInstance()) {
                    is AnimeSource -> listOf(instance)
                    is AnimeSourceFactory -> instance.createSources()
                    else -> throw IllegalStateException("Unknown anime source class type: ${instance.javaClass}")
                }
            }

        val langs = sources.map { it.lang }.toSet()
        val lang = when (langs.size) {
            0 -> ""
            1 -> langs.first()
            else -> "all"
        }

        return AnimeExtension.Loaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            lang = lang,
            isNsfw = isNsfw,
            sources = sources,
            pkgFactory = metaData.getString(METADATA_SOURCE_FACTORY),
            isShared = info.isShared,
            signatures = signatures,
        )
    }

    private fun selectPackage(shared: AnimeExtensionInfo?, private: AnimeExtensionInfo?): AnimeExtensionInfo? {
        if (private == null) return shared
        if (shared == null) return private
        return if (PackageInfoCompat.getLongVersionCode(shared.packageInfo) >=
            PackageInfoCompat.getLongVersionCode(private.packageInfo)
        ) {
            shared
        } else {
            private
        }
    }

    private fun isPackageAnAnimeExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }
    }

    private fun ApplicationInfo.fixBasePaths(apkPath: String) {
        if (sourceDir == null) sourceDir = apkPath
        if (publicSourceDir == null) publicSourceDir = apkPath
    }

    private data class AnimeExtensionInfo(
        val packageInfo: PackageInfo,
        val isShared: Boolean,
    )
}
