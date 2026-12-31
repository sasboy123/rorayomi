package eu.kanade.tachiyomi.ui.anime

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.LocalResultEventBus
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.theme.RorayomiSpacing
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.ui.home.TabEvent
import mihon.app.di.appGraph
import mihon.core.navigation.AnimeExtensionsRoute
import mihon.core.navigation.AnimeSourceBrowseRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.WebViewRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

/**
 * SY-specific file
 * Top-level Anime tab showcasing installed anime sources and extensions.
 */
@Composable
fun AnimeTab() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val resultEventBus = LocalResultEventBus.current
    val manager = context.appGraph.animeExtensionManager
    val extensions by manager.extensions.collectAsStateWithLifecycle()
    val isLoading by manager.isLoading.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        if (extensions.isEmpty() && !isLoading) {
            manager.refresh()
        }
    }

    val loadedSources = remember(extensions) {
        extensions
            .filterIsInstance<AnimeExtension.Loaded>()
            .flatMap { ext -> ext.sources }
    }

    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(SYMR.strings.label_anime),
                actions = {
                    IconButton(onClick = manager::refresh) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                    IconButton(onClick = { resultEventBus.sendResult(TabEvent.Browse(toExtensions = true)) }) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Explore,
                            contentDescription = "Browse extensions",
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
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
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(horizontal = RorayomiSpacing.xl),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.size(64.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(RorayomiSpacing.lg))
                    Text(
                        text = "No anime extensions yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(RorayomiSpacing.sm))
                    Text(
                        text = "Install an Aniyomi, Animiru, or Kuukiyomi extension to browse and stream anime here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(RorayomiSpacing.lg))
                    Button(
                        onClick = { resultEventBus.sendResult(TabEvent.Browse(toExtensions = true)) },
                    ) {
                        Text("Browse extensions")
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = contentPadding.calculateTopPadding() + RorayomiSpacing.sm,
                        bottom = contentPadding.calculateBottomPadding() + RorayomiSpacing.lg,
                    ),
                    verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.md),
                ) {
                    if (loadedSources.isNotEmpty()) {
                        item(key = "sources_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = RorayomiSpacing.lg),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Sources",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = { navigator.push(AnimeExtensionsRoute) }) {
                                    Text("Manage")
                                }
                            }
                        }

                        item(key = "sources_row") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = RorayomiSpacing.lg),
                                horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
                            ) {
                                items(loadedSources, key = { it.id }) { source ->
                                    Surface(
                                        shape = MaterialTheme.shapes.large,
                                        color = MaterialTheme.colorScheme.surfaceContainer,
                                        border = BorderStroke(
                                            width = 1.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        ),
                                        modifier = Modifier.clickable {
                                            navigator.push(AnimeSourceBrowseRoute(source.id))
                                        },
                                    ) {
                                        Text(
                                            text = "${source.name} · ${source.lang.uppercase()}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(
                                                horizontal = RorayomiSpacing.md,
                                                vertical = RorayomiSpacing.sm,
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "extensions_header") {
                        Text(
                            text = "Installed extensions",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(
                                start = RorayomiSpacing.lg,
                                end = RorayomiSpacing.lg,
                                top = RorayomiSpacing.xs,
                            ),
                        )
                    }

                    items(extensions, key = { it.pkgName }) { ext ->
                        when (ext) {
                            is AnimeExtension.Loaded -> {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = RorayomiSpacing.lg),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(RorayomiSpacing.md),
                                        verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                text = ext.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Surface(
                                                shape = MaterialTheme.shapes.small,
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                            ) {
                                                Text(
                                                    text = "v${ext.versionName}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        ext.sources.forEach { source ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        navigator.push(AnimeSourceBrowseRoute(source.id))
                                                    }
                                                    .padding(vertical = 6.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Icon(
                                                        imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Text(
                                                        text = source.name,
                                                        style = MaterialTheme.typography.bodyLarge,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                    )
                                                }
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    if (source is AnimeHttpSource) {
                                                        IconButton(
                                                            onClick = {
                                                                navigator.push(
                                                                    WebViewRoute(
                                                                        url = source.baseUrl,
                                                                        initialTitle = source.name,
                                                                        sourceId = source.id,
                                                                    ),
                                                                )
                                                            },
                                                            modifier = Modifier.size(32.dp),
                                                        ) {
                                                            Icon(
                                                                imageVector = MaterialSymbols.Rounded.Public,
                                                                contentDescription = "Open in WebView",
                                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                modifier = Modifier.size(18.dp),
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        text = source.lang.uppercase(),
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            is AnimeExtension.NotLoaded -> {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.surfaceContainer,
                                    border = BorderStroke(
                                        width = 1.dp,
                                        color = MaterialTheme.colorScheme.error.copy(alpha = 0.4f),
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = RorayomiSpacing.lg),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(RorayomiSpacing.md),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = ext.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                            Text(
                                                text = animeExtensionReasonLabel(ext.reason, ext.libVersion),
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
}

private fun animeExtensionReasonLabel(
    reason: AnimeExtension.NotLoaded.Reason,
    libVersion: Double?,
): String {
    return when (reason) {
        AnimeExtension.NotLoaded.Reason.Malformed -> "Malformed extension manifest"
        AnimeExtension.NotLoaded.Reason.UnsupportedLibVersion -> "Unsupported extensions-lib: ${libVersion ?: "unknown"}"
        AnimeExtension.NotLoaded.Reason.Unsigned -> "Extension is not signed"
        is AnimeExtension.NotLoaded.Reason.Untrusted -> "Untrusted signature"
        is AnimeExtension.NotLoaded.Reason.Failed -> "Failed to load: ${reason.message}"
    }
}
