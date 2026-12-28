package mihon.data.extension.model

import android.annotation.SuppressLint
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/**
 * SY-specific file
 * Matches Aniyomi extension store protobuf indexes (e.g. yuzono/anime-repo), where field 8 is
 * `isTorrent` and `sources` is field 9 instead of Mihon's field 8.
 */
@SuppressLint("UnsafeOptInUsageError")
@Serializable
data class NetworkAnimeExtensionStore(
    @ProtoNumber(1) val name: String,
    @ProtoNumber(2) val badgeLabel: String,
    @ProtoNumber(3) val signingKey: String,
    @ProtoNumber(4) val contact: NetworkExtensionStore.Contact,
    @ProtoNumber(5) val iconUrl: String? = null,
    @ProtoNumber(101) val extensionList: ExtensionList? = null,
    @ProtoNumber(102) val extensionListUrl: String? = null,
) {
    @Serializable
    data class ExtensionList(@ProtoNumber(1) val extensions: List<Extension> = emptyList()) {
        fun toNetworkExtensionList(): NetworkExtensionStore.ExtensionList {
            return NetworkExtensionStore.ExtensionList(
                extensions = extensions.map(Extension::toNetworkExtension),
            )
        }
    }

    @Serializable
    data class Extension(
        @ProtoNumber(1) val name: String,
        @ProtoNumber(2) val packageName: String,
        @ProtoNumber(3) val resources: NetworkExtensionStore.Resources,
        @ProtoNumber(4) val extensionLib: String,
        @ProtoNumber(5) val versionCode: Long,
        @ProtoNumber(6) val versionName: String,
        @ProtoNumber(7) val contentWarning: NetworkExtensionStore.ContentWarning,
        @ProtoNumber(8) val isTorrent: Boolean = false,
        @ProtoNumber(9) val sources: List<NetworkExtensionStore.Source> = emptyList(),
    ) {
        fun toNetworkExtension(): NetworkExtensionStore.Extension {
            return NetworkExtensionStore.Extension(
                name = name,
                packageName = packageName,
                resources = resources,
                extensionLib = extensionLib,
                versionCode = versionCode,
                versionName = versionName,
                contentWarning = contentWarning,
                sources = sources,
            )
        }
    }

    fun toNetworkExtensionStore(): NetworkExtensionStore {
        return NetworkExtensionStore(
            name = name,
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            contact = contact,
            iconUrl = iconUrl,
            extensionList = extensionList?.toNetworkExtensionList(),
            extensionListUrl = extensionListUrl,
        )
    }
}
