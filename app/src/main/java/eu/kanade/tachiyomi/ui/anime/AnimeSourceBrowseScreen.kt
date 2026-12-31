package eu.kanade.tachiyomi.ui.anime

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import eu.kanade.presentation.theme.RorayomiSpacing
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.AnimeDetailRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.WebViewRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.automirroredrounded.ArrowForward
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.roundedfilled.PlayArrow

private enum class AnimeBrowseMode {
    Popular,
    Latest,
    Search,
}

/**
 * SY-specific file
 * Streaming-style anime source home with featured hero banner, Continue Watching,
 * Trending/Latest peeking carousels, and an expandable 3-column grid + search view.
 */
@Composable
fun AnimeSourceBrowseScreen(sourceId: Long) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val source = remember(sourceId) {
        context.appGraph.animeExtensionManager.getSource(sourceId) as? AnimeCatalogueSource
    }

    LaunchedEffect(context) {
        AnimeQuickStore.ensureLoaded(context)
    }

    val allContinueWatching by AnimeQuickStore.continueWatching.collectAsStateWithLifecycle()
    val savedKeys by AnimeQuickStore.savedKeys.collectAsStateWithLifecycle()
    val continueWatching = remember(allContinueWatching, sourceId) {
        allContinueWatching.filter { it.sourceId == sourceId }
    }

    var showGrid by remember { mutableStateOf(false) }
    var gridMode by remember { mutableStateOf(AnimeBrowseMode.Popular) }
    var searchQuery by remember { mutableStateOf("") }

    var popularItems by remember { mutableStateOf<List<SAnime>>(emptyList()) }
    var latestItems by remember { mutableStateOf<List<SAnime>>(emptyList()) }
    var heroDetails by remember { mutableStateOf<SAnime?>(null) }
    var isHomeLoading by remember { mutableStateOf(false) }
    var homeError by remember { mutableStateOf<String?>(null) }

    var gridItems by remember { mutableStateOf<List<SAnime>>(emptyList()) }
    var gridPage by remember { mutableIntStateOf(1) }
    var gridHasNextPage by remember { mutableStateOf(false) }
    var isGridLoading by remember { mutableStateOf(false) }
    var gridError by remember { mutableStateOf<String?>(null) }
    var gridLoadJob by remember { mutableStateOf<Job?>(null) }

    fun openDetail(anime: SAnime) {
        if (source == null) return
        navigator.push(
            AnimeDetailRoute(
                sourceId = source.id,
                animeUrl = anime.url,
                animeTitle = anime.title,
                thumbnailUrl = anime.thumbnail_url,
            ),
        )
    }

    fun openDetailFromContinue(entry: ContinueWatchingEntry) {
        navigator.push(
            AnimeDetailRoute(
                sourceId = entry.sourceId,
                animeUrl = entry.animeUrl,
                animeTitle = entry.animeTitle,
                thumbnailUrl = entry.thumbnailUrl,
            ),
        )
    }

    fun loadHome() {
        if (source == null) return
        scope.launch {
            isHomeLoading = true
            homeError = null
            try {
                val pop = withContext(Dispatchers.IO) { source.getPopularAnime(1) }
                popularItems = pop.animes.distinctBy { it.url }
                if (source.supportsLatest) {
                    val lat = runCatching {
                        withContext(Dispatchers.IO) { source.getLatestUpdates(1) }
                    }.getOrNull()
                    latestItems = lat?.animes?.distinctBy { it.url }.orEmpty()
                }
                val top = popularItems.firstOrNull()
                if (top != null) {
                    heroDetails = runCatching {
                        withContext(Dispatchers.IO) { source.getAnimeDetails(top) }
                    }.getOrDefault(top)
                }
            } catch (e: Throwable) {
                homeError = e.message ?: e::class.simpleName
            } finally {
                isHomeLoading = false
            }
        }
    }

    fun loadGrid(targetPage: Int, append: Boolean, modeOverride: AnimeBrowseMode = gridMode) {
        if (source == null) return
        if (append && isGridLoading) return
        if (!append) {
            gridLoadJob?.cancel()
        }
        gridLoadJob = scope.launch {
            val myJob = currentCoroutineContext()[Job]
            isGridLoading = true
            gridError = null
            try {
                val result = withContext(Dispatchers.IO) {
                    when (modeOverride) {
                        AnimeBrowseMode.Popular -> source.getPopularAnime(targetPage)
                        AnimeBrowseMode.Latest -> source.getLatestUpdates(targetPage)
                        AnimeBrowseMode.Search -> source.getSearchAnime(targetPage, searchQuery, source.getFilterList())
                    }
                }
                if (append) {
                    val merged = (gridItems + result.animes).distinctBy { it.url }
                    val addedNew = merged.size > gridItems.size
                    gridItems = merged
                    gridPage = targetPage
                    // Stop auto-paging if a stateful source (e.g. Livewire cursor) returns duplicates only.
                    gridHasNextPage = result.hasNextPage && addedNew
                } else {
                    gridItems = result.animes.distinctBy { it.url }
                    gridPage = targetPage
                    gridHasNextPage = result.hasNextPage
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                gridError = e.message ?: e::class.simpleName
            } finally {
                if (gridLoadJob === myJob) {
                    isGridLoading = false
                }
            }
        }
    }

    fun openGridMode(mode: AnimeBrowseMode) {
        gridMode = mode
        showGrid = true
        when (mode) {
            AnimeBrowseMode.Popular -> {
                gridItems = popularItems
                gridPage = 1
                // Always re-fetch page 1 so stateful sources (e.g. AniZone Livewire) reset their cursor.
                gridHasNextPage = false
                gridError = null
                loadGrid(targetPage = 1, append = false, modeOverride = mode)
            }
            AnimeBrowseMode.Latest -> {
                gridItems = latestItems
                gridPage = 1
                gridHasNextPage = false
                gridError = null
                loadGrid(targetPage = 1, append = false, modeOverride = mode)
            }
            AnimeBrowseMode.Search -> {
                gridLoadJob?.cancel()
                gridLoadJob = null
                isGridLoading = false
                gridItems = emptyList()
                gridPage = 1
                gridHasNextPage = false
                gridError = null
            }
        }
    }

    LaunchedEffect(source) {
        if (source != null) {
            loadHome()
        }
    }

    BackHandler(enabled = showGrid) {
        showGrid = false
    }

    if (source == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.md),
            ) {
                Text(
                    text = "Anime source is no longer loaded.",
                    color = MaterialTheme.colorScheme.onBackground,
                )
                TextButton(onClick = navigator::pop) {
                    Text("Go back")
                }
            }
        }
        return
    }

    val openWebView: (() -> Unit)? = if (source is AnimeHttpSource) {
        {
            navigator.push(
                WebViewRoute(
                    url = source.baseUrl,
                    initialTitle = source.name,
                    sourceId = source.id,
                ),
            )
        }
    } else {
        null
    }

    if (showGrid) {
        AnimeSourceGridView(
            sourceName = source.name,
            supportsLatest = source.supportsLatest,
            mode = gridMode,
            searchQuery = searchQuery,
            items = gridItems,
            isLoading = isGridLoading,
            hasNextPage = gridHasNextPage,
            errorMessage = gridError,
            onBack = { showGrid = false },
            onSelectMode = { selected ->
                gridMode = selected
                if (selected != AnimeBrowseMode.Search) {
                    loadGrid(targetPage = 1, append = false, modeOverride = selected)
                } else {
                    gridLoadJob?.cancel()
                    gridLoadJob = null
                    isGridLoading = false
                    gridItems = emptyList()
                    gridHasNextPage = false
                    gridError = null
                }
            },
            onSearchQueryChange = { searchQuery = it },
            onSubmitSearch = {
                gridMode = AnimeBrowseMode.Search
                loadGrid(targetPage = 1, append = false, modeOverride = AnimeBrowseMode.Search)
            },
            onLoadNextPage = {
                if (!isGridLoading && gridHasNextPage) {
                    loadGrid(targetPage = gridPage + 1, append = true)
                }
            },
            onClickAnime = ::openDetail,
            onOpenWebView = openWebView,
        )
        return
    }

    val heroAnime = heroDetails ?: popularItems.firstOrNull()
    val isHeroSaved = heroAnime != null && savedKeys.contains(AnimeQuickStore.savedKey(source.id, heroAnime.url))
    val backgroundColor = MaterialTheme.colorScheme.background

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor),
    ) {
        if (isHomeLoading && popularItems.isEmpty()) {
            AnimeSourceHomeSkeleton()
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.lg),
            ) {
                if (heroAnime != null) {
                    item(key = "hero") {
                        AnimeHeroBanner(
                            anime = heroAnime,
                            backgroundColor = backgroundColor,
                            isSaved = isHeroSaved,
                            onToggleSave = {
                                AnimeQuickStore.toggleSaved(context, source.id, heroAnime.url)
                            },
                            onPlay = { openDetail(heroAnime) },
                            onInfo = { openDetail(heroAnime) },
                        )
                    }
                } else {
                    item(key = "hero_spacer") {
                        Spacer(
                            modifier = Modifier
                                .statusBarsPadding()
                                .height(64.dp),
                        )
                    }
                }

                homeError?.let { msg ->
                    item(key = "error") {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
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
                                Text(
                                    text = msg,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = ::loadHome) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }

                if (continueWatching.isNotEmpty()) {
                    item(key = "continue_header") {
                        SectionHeader(title = "Continue Watching")
                    }
                    item(key = "continue_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = RorayomiSpacing.lg),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(
                                items = continueWatching,
                                key = { "${it.sourceId}|${it.animeUrl}" },
                            ) { entry ->
                                ContinueWatchingCard(
                                    entry = entry,
                                    onClick = { openDetailFromContinue(entry) },
                                )
                            }
                        }
                    }
                }

                if (popularItems.isNotEmpty()) {
                    item(key = "trending_header") {
                        SectionHeader(
                            title = "Trending Now",
                            onClickMore = { openGridMode(AnimeBrowseMode.Popular) },
                        )
                    }
                    item(key = "trending_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = RorayomiSpacing.lg),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(popularItems, key = { it.url }) { anime ->
                                AnimePosterCard(
                                    title = anime.title,
                                    thumbnailUrl = anime.thumbnail_url,
                                    modifier = Modifier.width(112.dp),
                                    onClick = { openDetail(anime) },
                                )
                            }
                        }
                    }
                }

                if (latestItems.isNotEmpty()) {
                    item(key = "latest_header") {
                        SectionHeader(
                            title = "Latest Updates",
                            onClickMore = { openGridMode(AnimeBrowseMode.Latest) },
                        )
                    }
                    item(key = "latest_row") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = RorayomiSpacing.lg),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(latestItems, key = { it.url }) { anime ->
                                AnimePosterCard(
                                    title = anime.title,
                                    thumbnailUrl = anime.thumbnail_url,
                                    modifier = Modifier.width(112.dp),
                                    onClick = { openDetail(anime) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating top bar over the hero artwork
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = RorayomiSpacing.lg, vertical = RorayomiSpacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverlayIconButton(
                onClick = navigator::pop,
                icon = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                contentDescription = "Back",
            )
            Surface(
                shape = CircleShape,
                color = Color(0xAA0F1117),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            ) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                openWebView?.let { open ->
                    OverlayIconButton(
                        onClick = open,
                        icon = MaterialSymbols.Rounded.Public,
                        contentDescription = "Open in WebView",
                    )
                }
                OverlayIconButton(
                    onClick = { openGridMode(AnimeBrowseMode.Search) },
                    icon = MaterialSymbols.Rounded.Search,
                    contentDescription = "Search",
                )
            }
        }

        // Bottom-right floating Filter / Browse FAB matching the reference layout
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(end = RorayomiSpacing.lg, bottom = RorayomiSpacing.lg)
                .size(52.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            onClick = { openGridMode(AnimeBrowseMode.Popular) },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.FilterList,
                    contentDescription = "Browse all and filter",
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun AnimeHeroBanner(
    anime: SAnime,
    backgroundColor: Color,
    isSaved: Boolean,
    onToggleSave: () -> Unit,
    onPlay: () -> Unit,
    onInfo: () -> Unit,
) {
    val metadataLine = remember(anime.genre, anime.status) {
        buildList {
            anime.getGenres()?.take(3)?.let(::addAll)
            statusLabel(anime.status)?.let(::add)
        }.joinToString(" • ")
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(430.dp),
    ) {
        AsyncImage(
            model = anime.thumbnail_url,
            contentDescription = anime.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // Top scrim for status bar and floating controls
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.65f),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        // Bottom fade into obsidian background
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.42f to backgroundColor.copy(alpha = 0.25f),
                        0.72f to backgroundColor.copy(alpha = 0.85f),
                        1.0f to backgroundColor,
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = RorayomiSpacing.xl, vertical = RorayomiSpacing.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
        ) {
            Text(
                text = anime.title,
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp,
                ),
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )

            if (metadataLine.isNotBlank()) {
                Text(
                    text = metadataLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(28.dp),
            ) {
                HeroSecondaryAction(
                    icon = if (isSaved) MaterialSymbols.Rounded.Check else MaterialSymbols.Rounded.Add,
                    label = if (isSaved) "Listed" else "List",
                    tint = if (isSaved) MaterialTheme.colorScheme.primary else Color.White,
                    onClick = onToggleSave,
                )

                Button(
                    onClick = onPlay,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = Color(0xFF151821),
                    ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Play",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }

                HeroSecondaryAction(
                    icon = MaterialSymbols.Rounded.Info,
                    label = "Info",
                    tint = Color.White,
                    onClick = onInfo,
                )
            }
        }
    }
}

@Composable
private fun HeroSecondaryAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint.copy(alpha = 0.9f),
        )
    }
}

@Composable
private fun OverlayIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
) {
    Surface(
        shape = CircleShape,
        color = Color(0xAA0F1117),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier.size(38.dp),
        onClick = onClick,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    onClickMore: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onClickMore != null) {
                    Modifier.clickable(onClick = onClickMore)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = RorayomiSpacing.lg),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        if (onClickMore != null) {
            Icon(
                imageVector = MaterialSymbols.AutoMirroredRounded.ArrowForward,
                contentDescription = "See all $title",
                tint = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    entry: ContinueWatchingEntry,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .width(112.dp)
            .clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        ) {
            AsyncImage(
                model = entry.thumbnailUrl,
                contentDescription = entry.animeTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.58f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                    contentDescription = "Resume",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp),
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.78f),
            ) {
                Text(
                    text = entry.episodeBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Text(
            text = entry.animeTitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AnimePosterCard(
    title: String,
    thumbnailUrl: String?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AsyncImage(
            model = thumbnailUrl,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AnimeSourceHomeSkeleton() {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.lg),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(400.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer),
        )
        repeat(2) {
            Box(
                modifier = Modifier
                    .padding(horizontal = RorayomiSpacing.lg)
                    .size(width = 140.dp, height = 18.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
            Row(
                modifier = Modifier.padding(horizontal = RorayomiSpacing.lg),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                repeat(3) {
                    Box(
                        modifier = Modifier
                            .width(112.dp)
                            .aspectRatio(2f / 3f)
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceContainer),
                    )
                }
            }
        }
    }
}

@Composable
private fun AnimeSourceGridView(
    sourceName: String,
    supportsLatest: Boolean,
    mode: AnimeBrowseMode,
    searchQuery: String,
    items: List<SAnime>,
    isLoading: Boolean,
    hasNextPage: Boolean,
    errorMessage: String?,
    onBack: () -> Unit,
    onSelectMode: (AnimeBrowseMode) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onLoadNextPage: () -> Unit,
    onClickAnime: (SAnime) -> Unit,
    onOpenWebView: (() -> Unit)? = null,
) {
    val gridState = rememberLazyGridState()
    LaunchedEffect(mode) {
        gridState.scrollToItem(0)
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val total = gridState.layoutInfo.totalItemsCount
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 0 && lastVisible >= total - 4
        }
    }

    // Do not key on isLoading, otherwise finishing with 0 new items or an error loops forever.
    LaunchedEffect(shouldLoadMore, hasNextPage, items.size, errorMessage) {
        if (shouldLoadMore && hasNextPage && !isLoading && errorMessage == null) {
            onLoadNextPage()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        // Search top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RorayomiSpacing.sm, vertical = RorayomiSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Search $sourceName...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = onSearchQueryChange,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = "Clear search",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .size(18.dp)
                                .clickable { onSearchQueryChange("") },
                        )
                    }
                }
            }
            IconButton(onClick = onSubmitSearch) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Search,
                    contentDescription = "Search",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            onOpenWebView?.let { open ->
                IconButton(onClick = open) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Public,
                        contentDescription = "Open in WebView",
                        tint = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }

        // Mode chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RorayomiSpacing.lg, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
        ) {
            listOfNotNull(
                AnimeBrowseMode.Popular,
                AnimeBrowseMode.Latest.takeIf { supportsLatest },
                AnimeBrowseMode.Search,
            ).forEach { chipMode ->
                val selected = mode == chipMode
                FilterChip(
                    selected = selected,
                    onClick = { onSelectMode(chipMode) },
                    label = { Text(chipMode.name) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                )
            }
        }

        errorMessage?.let { msg ->
            Text(
                text = msg,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = RorayomiSpacing.lg, vertical = 6.dp),
            )
        }

        if (isLoading && items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
        } else if (items.isEmpty() && mode == AnimeBrowseMode.Search && !isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(RorayomiSpacing.xl),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (searchQuery.isBlank()) "Type a title to search $sourceName." else "No results found.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyVerticalGrid(
                state = gridState,
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = RorayomiSpacing.lg,
                    end = RorayomiSpacing.lg,
                    top = RorayomiSpacing.sm,
                    bottom = RorayomiSpacing.xl + 48.dp,
                ),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(items, key = { it.url }) { anime ->
                    AnimePosterCard(
                        title = anime.title,
                        thumbnailUrl = anime.thumbnail_url,
                        onClick = { onClickAnime(anime) },
                    )
                }
                if (isLoading && items.isNotEmpty()) {
                    item(span = { GridItemSpan(3) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RorayomiSpacing.md),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        }
                    }
                } else if (errorMessage != null && items.isNotEmpty() && hasNextPage) {
                    item(span = { GridItemSpan(3) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RorayomiSpacing.sm),
                            contentAlignment = Alignment.Center,
                        ) {
                            TextButton(onClick = onLoadNextPage) {
                                Text("Retry loading more")
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun statusLabel(status: Int): String? = when (status) {
    SAnime.ONGOING -> "Ongoing"
    SAnime.COMPLETED -> "Completed"
    SAnime.LICENSED -> "Licensed"
    SAnime.PUBLISHING_FINISHED -> "Finished"
    SAnime.CANCELLED -> "Cancelled"
    SAnime.ON_HIATUS -> "On Hiatus"
    else -> null
}
