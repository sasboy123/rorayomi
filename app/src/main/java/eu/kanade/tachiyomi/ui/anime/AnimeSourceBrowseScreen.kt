package eu.kanade.tachiyomi.ui.anime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.AnimeDetailRoute
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Search

private enum class AnimeBrowseMode {
    Popular,
    Latest,
    Search,
}

/**
 * SY-specific file
 * Minimal popular / latest / search browser for a loaded [AnimeCatalogueSource].
 */
@Composable
fun AnimeSourceBrowseScreen(sourceId: Long) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val source = remember(sourceId) {
        context.appGraph.animeExtensionManager.getSource(sourceId) as? AnimeCatalogueSource
    }

    var mode by remember { mutableStateOf(AnimeBrowseMode.Popular) }
    var searchQuery by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var items by remember { mutableStateOf<List<SAnime>>(emptyList()) }
    var hasNextPage by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    fun load(targetPage: Int, append: Boolean) {
        if (source == null) return
        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                val result = withContext(Dispatchers.IO) {
                    when (mode) {
                        AnimeBrowseMode.Popular -> source.getPopularAnime(targetPage)
                        AnimeBrowseMode.Latest -> source.getLatestUpdates(targetPage)
                        AnimeBrowseMode.Search -> source.getSearchAnime(targetPage, searchQuery, source.getFilterList())
                    }
                }
                items = if (append) items + result.animes else result.animes
                page = targetPage
                hasNextPage = result.hasNextPage
            } catch (e: Throwable) {
                errorMessage = e.message ?: e::class.simpleName
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(source, mode) {
        if (source != null && mode != AnimeBrowseMode.Search) {
            load(targetPage = 1, append = false)
        }
    }

    Scaffold(
        topBar = {
            AppBar(
                title = source?.name ?: "Anime source",
                navigateUp = navigator::pop,
            )
        },
    ) { contentPadding ->
        if (source == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                contentAlignment = Alignment.Center,
            ) {
                Text("Anime source is no longer loaded.")
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = mode == AnimeBrowseMode.Popular,
                    onClick = { mode = AnimeBrowseMode.Popular },
                    label = { Text("Popular") },
                )
                if (source.supportsLatest) {
                    FilterChip(
                        selected = mode == AnimeBrowseMode.Latest,
                        onClick = { mode = AnimeBrowseMode.Latest },
                        label = { Text("Latest") },
                    )
                }
                FilterChip(
                    selected = mode == AnimeBrowseMode.Search,
                    onClick = { mode = AnimeBrowseMode.Search },
                    label = { Text("Search") },
                )
            }

            if (mode == AnimeBrowseMode.Search) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        placeholder = { Text("Search anime") },
                    )
                    IconButton(onClick = { load(targetPage = 1, append = false) }) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Search,
                            contentDescription = "Search",
                        )
                    }
                }
            }

            errorMessage?.let { msg ->
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            if (isLoading && items.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(items, key = { it.url }) { anime ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    navigator.push(
                                        AnimeDetailRoute(
                                            sourceId = source.id,
                                            animeUrl = anime.url,
                                            animeTitle = anime.title,
                                            thumbnailUrl = anime.thumbnail_url,
                                        ),
                                    )
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(
                                model = anime.thumbnail_url,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 56.dp, height = 80.dp),
                            )
                            Text(
                                text = anime.title,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (hasNextPage) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isLoading) {
                                    CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                } else {
                                    TextButton(onClick = { load(targetPage = page + 1, append = true) }) {
                                        Text("Load more")
                                    }
                                }
                            }
                        }
                    } else {
                        item { Spacer(modifier = Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }
}
