package eu.kanade.tachiyomi.ui.anime

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import eu.kanade.presentation.theme.RorayomiSpacing
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.WebViewRoute
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import java.io.File
import kotlin.math.floor

/**
 * SY-specific file
 * Hero anime detail screen with blurred artwork backdrop, episode cards, and
 * a Material 3 ModalBottomSheet server/stream picker. Playback uses libmpv
 * [AnimePlayerActivity]; downloads use RustDownloadAdapter.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AnimeDetailScreen(
    sourceId: Long,
    animeUrl: String,
    animeTitle: String,
    thumbnailUrl: String?,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val source = remember(sourceId) { context.appGraph.animeExtensionManager.getSource(sourceId) }
    val rustDownloadAdapter = remember { context.appGraph.rustDownloadAdapter }

    LaunchedEffect(context) {
        AnimeQuickStore.ensureLoaded(context)
    }

    val savedKeys by AnimeQuickStore.savedKeys.collectAsStateWithLifecycle()
    val isSaved = savedKeys.contains(AnimeQuickStore.savedKey(sourceId, animeUrl))

    var anime by remember {
        mutableStateOf(
            SAnime.create().apply {
                url = animeUrl
                title = animeTitle
                thumbnail_url = thumbnailUrl
            },
        )
    }
    var episodes by remember { mutableStateOf<List<SEpisode>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var synopsisExpanded by remember { mutableStateOf(false) }

    var selectedEpisode by remember { mutableStateOf<SEpisode?>(null) }
    var hosters by remember { mutableStateOf<List<Hoster>>(emptyList()) }
    var selectedHosterName by remember { mutableStateOf<String?>(null) }
    var videos by remember { mutableStateOf<List<Video>>(emptyList()) }
    var videoError by remember { mutableStateOf<String?>(null) }
    var isLoadingVideos by remember { mutableStateOf(false) }

    fun loadDetails() {
        if (source == null) return
        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                val (details, epList) = withContext(Dispatchers.IO) {
                    val updated = source.getAnimeDetails(anime)
                    val eps = source.getEpisodeList(updated)
                    updated to eps
                }
                anime = details
                episodes = epList
            } catch (e: Throwable) {
                errorMessage = e.message ?: e::class.simpleName
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(source, animeUrl) {
        if (source != null) {
            loadDetails()
        }
    }

    fun hosterDisplayName(hoster: Hoster): String =
        hoster.hosterName.ifBlank { hoster.hosterUrl.ifBlank { "Server" } }

    fun loadVideosForHoster(hoster: Hoster) {
        if (source == null) return
        selectedHosterName = hosterDisplayName(hoster)
        videoError = null
        val preloaded = hoster.videoList
        if (preloaded != null) {
            videos = preloaded
            return
        }
        videos = emptyList()
        isLoadingVideos = true
        scope.launch {
            try {
                videos = withContext(Dispatchers.IO) { source.getVideoList(hoster) }
            } catch (e: Throwable) {
                videoError = "Failed to load streams: ${e.message ?: e::class.simpleName}"
            } finally {
                isLoadingVideos = false
            }
        }
    }

    fun loadVideos(episode: SEpisode) {
        if (source == null) return
        selectedEpisode = episode
        hosters = emptyList()
        selectedHosterName = null
        videos = emptyList()
        videoError = null
        isLoadingVideos = true
        scope.launch {
            try {
                val resolvedHosters = withContext(Dispatchers.IO) {
                    try {
                        source.getHosterList(episode)
                    } catch (_: UnsupportedOperationException) {
                        source.getVideoList(episode).toHosterList()
                    } catch (_: IllegalStateException) {
                        source.getVideoList(episode).toHosterList()
                    }
                }
                hosters = resolvedHosters
                when {
                    resolvedHosters.size == 1 -> {
                        val only = resolvedHosters.first()
                        selectedHosterName = hosterDisplayName(only)
                        videos = only.videoList
                            ?: withContext(Dispatchers.IO) { source.getVideoList(only) }
                    }
                    resolvedHosters.all { it.videoList != null } -> {
                        videos = resolvedHosters.flatMap { it.videoList.orEmpty() }
                    }
                }
            } catch (e: Throwable) {
                videoError = "Failed to load streams: ${e.message ?: e::class.simpleName}"
            } finally {
                isLoadingVideos = false
            }
        }
    }

    suspend fun resolveStream(video: Video): Video {
        if (source is AnimeHttpSource && !video.initialized) {
            return withContext(Dispatchers.IO) {
                runCatching { source.resolveVideo(video) }.getOrNull() ?: video
            }
        }
        return video
    }

    fun enqueueDownload(episode: SEpisode, video: Video) {
        val safeStem = "${anime.title}_${episode.name}"
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .take(80)
        val outDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "anime_downloads/$safeStem")
        scope.launch {
            try {
                val resolved = resolveStream(video)
                val streamUrl = resolved.videoUrl.ifBlank { resolved.url }
                if (streamUrl.isBlank()) {
                    snackbarHostState.showSnackbar("Stream URL is empty")
                    return@launch
                }
                val headers = resolved.headers
                    ?.let { h -> (0 until h.size).associate { h.name(it) to h.value(it) } }
                    .orEmpty()
                if (!rustDownloadAdapter.isEnabled()) {
                    snackbarHostState.showSnackbar("Enable Rust download engine in settings to download anime")
                    return@launch
                }
                rustDownloadAdapter.start()
                if (streamUrl.contains(".m3u8", ignoreCase = true)) {
                    rustDownloadAdapter.enqueueAnimeHls(
                        episodeId = "$sourceId:${episode.url}",
                        label = "${anime.title} - ${episode.name}",
                        playlistUrl = streamUrl,
                        headers = headers,
                        outputDir = outDir.absolutePath,
                        outputStem = safeStem,
                    )
                } else {
                    rustDownloadAdapter.enqueueAnimeDirect(
                        episodeId = "$sourceId:${episode.url}",
                        label = "${anime.title} - ${episode.name}",
                        url = streamUrl,
                        headers = headers,
                        outputPath = File(outDir, "$safeStem.mp4").absolutePath,
                    )
                }
                snackbarHostState.showSnackbar("Queued download: ${episode.name}")
            } catch (e: Throwable) {
                snackbarHostState.showSnackbar("Download error: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    fun playVideo(episode: SEpisode, video: Video) {
        val label = video.videoTitle.ifBlank { "Stream" }
        scope.launch {
            val resolved = resolveStream(video)
            val streamUrl = resolved.videoUrl.ifBlank { resolved.url }
            if (streamUrl.isBlank()) {
                snackbarHostState.showSnackbar("Stream URL is empty")
                return@launch
            }
            val headers = resolved.headers
                ?.let { h -> (0 until h.size).associate { h.name(it) to h.value(it) } }
                .orEmpty()
            val intent = AnimePlayerActivity.newIntent(
                context = context,
                url = streamUrl,
                title = anime.title,
                subtitle = "${episode.name} · $label",
                headers = headers,
                subtitleTracks = resolved.subtitleTracks,
                audioTracks = resolved.audioTracks,
                mpvArgs = resolved.mpvArgs,
                episodeNumber = episode.episode_number,
            )
            AnimeQuickStore.recordWatched(
                context = context,
                sourceId = sourceId,
                animeUrl = anime.url,
                animeTitle = anime.title,
                thumbnailUrl = anime.thumbnail_url,
                episodeNumber = episode.episode_number,
                episodeName = episode.name,
            )
            context.startActivity(intent)
            selectedEpisode = null
        }
    }

    val backgroundColor = MaterialTheme.colorScheme.background
    val genres = remember(anime.genre) { anime.getGenres().orEmpty().take(5) }
    val statusText = remember(anime.status) { detailStatusLabel(anime.status) }

    Scaffold(
        containerColor = backgroundColor,
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { _ ->
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
            ) {
                item(key = "hero_header") {
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        // Blurred full-bleed backdrop image
                        AsyncImage(
                            model = anime.thumbnail_url,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(270.dp)
                                .scale(1.08f)
                                .blur(18.dp),
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(270.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color.Black.copy(alpha = 0.55f),
                                        0.45f to backgroundColor.copy(alpha = 0.45f),
                                        1.0f to backgroundColor,
                                    ),
                                ),
                        )

                        // Overlapping poster + title + genre chips
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(
                                    start = RorayomiSpacing.lg,
                                    end = RorayomiSpacing.lg,
                                    top = 64.dp,
                                    bottom = RorayomiSpacing.sm,
                                ),
                            horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.lg),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                shadowElevation = 10.dp,
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier
                                    .width(108.dp)
                                    .aspectRatio(2f / 3f),
                            ) {
                                AsyncImage(
                                    model = anime.thumbnail_url,
                                    contentDescription = anime.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = anime.title,
                                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onBackground,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )

                                val metaLine = listOfNotNull(
                                    statusText,
                                    anime.author?.takeIf { it.isNotBlank() },
                                ).joinToString(" • ")

                                if (metaLine.isNotBlank()) {
                                    Text(
                                        text = metaLine,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                if (genres.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        genres.forEach { genre ->
                                            Surface(
                                                shape = CircleShape,
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                border = BorderStroke(
                                                    1.dp,
                                                    MaterialTheme.colorScheme.outlineVariant,
                                                ),
                                            ) {
                                                Text(
                                                    text = genre,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Primary Watch button + quick count
                if (episodes.isNotEmpty()) {
                    item(key = "actions") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RorayomiSpacing.lg, vertical = RorayomiSpacing.xs),
                            horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    val firstEpisode = episodes.minByOrNull {
                                        if (it.episode_number >= 0f) it.episode_number else Float.MAX_VALUE
                                    } ?: episodes.last()
                                    loadVideos(firstEpisode)
                                },
                                shape = MaterialTheme.shapes.medium,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Watch",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }

                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                onClick = { AnimeQuickStore.toggleSaved(context, sourceId, anime.url) },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = if (isSaved) {
                                            MaterialSymbols.Rounded.Check
                                        } else {
                                            MaterialSymbols.Rounded.Add
                                        },
                                        contentDescription = if (isSaved) "Saved" else "Save",
                                        tint = if (isSaved) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = if (isSaved) "Listed" else "List",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (isSaved) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Expandable synopsis
                anime.description?.takeIf { it.isNotBlank() }?.let { desc ->
                    item(key = "synopsis") {
                        Text(
                            text = desc.trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (synopsisExpanded) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RorayomiSpacing.lg, vertical = RorayomiSpacing.xs)
                                .clip(MaterialTheme.shapes.small)
                                .clickable { synopsisExpanded = !synopsisExpanded }
                                .animateContentSize(),
                        )
                    }
                }

                errorMessage?.let { msg ->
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
                                TextButton(onClick = ::loadDetails) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }

                item(key = "episodes_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = RorayomiSpacing.lg,
                                end = RorayomiSpacing.lg,
                                top = RorayomiSpacing.sm,
                                bottom = RorayomiSpacing.xs,
                            ),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Episodes",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (episodes.isNotEmpty()) {
                            Text(
                                text = "${episodes.size}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (isLoading && episodes.isEmpty()) {
                    item(key = "loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                }

                items(episodes, key = { it.url }) { episode ->
                    EpisodeCard(
                        episode = episode,
                        onClick = { loadVideos(episode) },
                    )
                }

                item(key = "bottom_inset") {
                    Spacer(modifier = Modifier.navigationBarsPadding())
                }
            }

            // Floating back button over blurred hero
            Surface(
                shape = CircleShape,
                color = Color(0xAA0F1117),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(horizontal = RorayomiSpacing.lg, vertical = RorayomiSpacing.sm)
                    .size(38.dp)
                    .align(Alignment.TopStart),
                onClick = navigator::pop,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                        contentDescription = "Back",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (source is AnimeHttpSource) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xAA0F1117),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = RorayomiSpacing.lg, vertical = RorayomiSpacing.sm)
                        .size(38.dp)
                        .align(Alignment.TopEnd),
                    onClick = {
                        navigator.push(
                            WebViewRoute(
                                url = source.getAnimeUrl(anime),
                                initialTitle = anime.title,
                                sourceId = source.id,
                            ),
                        )
                    },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Public,
                            contentDescription = "Open in WebView",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }

    selectedEpisode?.let { episode ->
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { selectedEpisode = null },
            sheetState = sheetState,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = RorayomiSpacing.lg)
                    .padding(bottom = RorayomiSpacing.lg)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(RorayomiSpacing.md),
            ) {
                Text(
                    text = episode.name,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                // Server chips when multiple hosters exist
                if (hosters.size > 1) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(RorayomiSpacing.sm),
                    ) {
                        itemsIndexed(
                            items = hosters,
                            key = { index, hoster -> "$index|${hoster.hosterName}|${hoster.hosterUrl}" },
                        ) { _, hoster ->
                            val hosterLabel = hosterDisplayName(hoster)
                            val isSelected = selectedHosterName == hosterLabel
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                                onClick = { loadVideosForHoster(hoster) },
                            ) {
                                Text(
                                    text = hosterLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                when {
                    isLoadingVideos -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    videoError != null -> {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = videoError.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(RorayomiSpacing.md),
                            )
                        }
                    }

                    videos.isNotEmpty() -> {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            videos.forEachIndexed { index, video ->
                                StreamQualityCard(
                                    video = video,
                                    highlighted = index == 0,
                                    onPlay = { playVideo(episode, video) },
                                    onDownload = { enqueueDownload(episode, video) },
                                )
                            }
                        }
                    }

                    selectedHosterName != null -> {
                        Text(
                            text = "No playable streams returned for $selectedHosterName.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = RorayomiSpacing.md),
                        )
                    }

                    hosters.isNotEmpty() -> {
                        Text(
                            text = "Select a server above to load available streams.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = RorayomiSpacing.sm),
                        )
                    }

                    else -> {
                        Text(
                            text = "No playable streams returned.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = RorayomiSpacing.md),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodeCard(
    episode: SEpisode,
    onClick: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RorayomiSpacing.lg),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = episode.name,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (episode.episode_number >= 0f) {
                val numberText = if (episode.episode_number == floor(episode.episode_number)) {
                    episode.episode_number.toInt().toString()
                } else {
                    episode.episode_number.toString()
                }
                Text(
                    text = "Ep $numberText",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StreamQualityCard(
    video: Video,
    highlighted: Boolean,
    onPlay: () -> Unit,
    onDownload: () -> Unit,
) {
    val label = video.videoTitle.ifBlank { "Stream" }
    val hasSubs = video.subtitleTracks.isNotEmpty()
    val subtitleNote = remember(video.videoUrl, video.url, hasSubs) {
        val parts = buildList {
            val stream = video.videoUrl.ifBlank { video.url }
            if (stream.contains(".m3u8", ignoreCase = true)) add("HLS")
            if (hasSubs) add("${video.subtitleTracks.size} sub track${if (video.subtitleTracks.size > 1) "s" else ""}")
        }
        parts.joinToString(" · ")
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (highlighted) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier.fillMaxWidth(),
        onClick = onPlay,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitleNote.isNotBlank()) {
                    Text(
                        text = subtitleNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (hasSubs) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = if (highlighted) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    },
                ) {
                    Text(
                        text = "SUB",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = if (highlighted) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }

            IconButton(onClick = onDownload) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Download,
                    contentDescription = "Download",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun detailStatusLabel(status: Int): String? = when (status) {
    SAnime.ONGOING -> "Ongoing"
    SAnime.COMPLETED -> "Completed"
    SAnime.LICENSED -> "Licensed"
    SAnime.PUBLISHING_FINISHED -> "Finished"
    SAnime.CANCELLED -> "Cancelled"
    SAnime.ON_HIATUS -> "On Hiatus"
    else -> null
}
