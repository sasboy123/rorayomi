package eu.kanade.tachiyomi.ui.anime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import mihon.app.di.appGraph
import mihon.core.navigation.AnimeSourceBrowseRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Refresh

/**
 * SY-specific file
 * Lists installed Aniyomi/Animiru/Kuukiyomi anime extensions and lets the user trust or browse them.
 */
@Composable
fun AnimeExtensionsScreen() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val manager = context.appGraph.animeExtensionManager
    val extensions by manager.extensions.collectAsStateWithLifecycle()
    val isLoading by manager.isLoading.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (extensions.isEmpty() && !isLoading) {
            manager.refresh()
        }
    }

    Scaffold(
        topBar = {
            AppBar(
                title = "Anime extensions",
                navigateUp = navigator::pop,
                actions = {
                    IconButton(onClick = manager::refresh) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                },
            )
        },
    ) { contentPadding ->
        when {
            isLoading && extensions.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
            extensions.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No anime extensions found. Install an Aniyomi/Animiru/Kuukiyomi extension APK (lib 14-16) and tap refresh.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                ) {
                    items(extensions, key = { it.pkgName }) { ext ->
                        when (ext) {
                            is AnimeExtension.Loaded -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = "${ext.name} (${ext.versionName})",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    ext.sources.forEach { source ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { navigator.push(AnimeSourceBrowseRoute(source.id)) }
                                                .padding(vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = source.name,
                                                style = MaterialTheme.typography.bodyLarge,
                                            )
                                            Text(
                                                text = source.lang.uppercase(),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            is AnimeExtension.NotLoaded -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = ext.name,
                                            style = MaterialTheme.typography.titleMedium,
                                        )
                                        Text(
                                            text = reasonLabel(ext.reason, ext.libVersion),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                    if (ext.reason is AnimeExtension.NotLoaded.Reason.Untrusted) {
                                        TextButton(
                                            onClick = {
                                                manager.trust(ext.pkgName, ext.versionCode, ext.reason.signature)
                                            },
                                        ) {
                                            Text("Trust")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun reasonLabel(reason: AnimeExtension.NotLoaded.Reason, libVersion: Double?): String {
    return when (reason) {
        AnimeExtension.NotLoaded.Reason.Malformed -> "Malformed extension manifest"
        AnimeExtension.NotLoaded.Reason.UnsupportedLibVersion -> "Unsupported extensions-lib: ${libVersion ?: "unknown"}"
        AnimeExtension.NotLoaded.Reason.Unsigned -> "Extension is not signed"
        is AnimeExtension.NotLoaded.Reason.Untrusted -> "Untrusted signature"
        is AnimeExtension.NotLoaded.Reason.Failed -> "Failed to load: ${reason.message}"
    }
}
