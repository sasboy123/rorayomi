package eu.kanade.tachiyomi.ui.anime

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import java.io.File

/**
 * SY-specific file
 * Minimal anime detail and episode picker screen. Playback uses the embedded libmpv
 * [AnimePlayerActivity]; downloads use RustDownloadAdapter.
 */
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

    var selectedEpisode by remember { mutableStateOf<SEpisode?>(null) }
    var hosters by remember { mutableStateOf<List<Hoster>>(emptyList()) }
    var selectedHosterName by remember { mutableStateOf<String?>(null) }
    var videos by remember { mutableStateOf<List<Video>>(emptyList()) }
    var videoError by remember { mutableStateOf<String?>(null) }
    var isLoadingVideos by remember { mutableStateOf(false) }

    LaunchedEffect(source, animeUrl) {
        if (source == null) return@LaunchedEffect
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

    fun loadVideosForHoster(hoster: Hoster) {
        if (source == null) return
        selectedHosterName = hoster.hosterName.ifBlank { hoster.hosterUrl.ifBlank { "Server" } }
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
                        selectedHosterName = only.hosterName.ifBlank { only.hosterUrl.ifBlank { "Server" } }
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

    Scaffold(
        topBar = {
            AppBar(
                title = anime.title,
                navigateUp = navigator::pop,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { contentPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding),
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    AsyncImage(
                        model = anime.thumbnail_url,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(width = 100.dp, height = 144.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = anime.title,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        anime.description?.takeIf { it.isNotBlank() }?.let { desc ->
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                HorizontalDivider()
            }

            errorMessage?.let { msg ->
                item {
                    Text(
                        text = msg,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            if (isLoading && episodes.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }

            items(episodes, key = { it.url }) { episode ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { loadVideos(episode) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = episode.name,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (episode.episode_number >= 0f) {
                        Text(
                            text = "Ep ${episode.episode_number}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    selectedEpisode?.let { episode ->
        AlertDialog(
            onDismissRequest = { selectedEpisode = null },
            title = { Text(episode.name) },
            text = {
                when {
                    isLoadingVideos -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    videoError != null -> Text(
                        text = videoError.orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                    )
                    videos.isNotEmpty() -> {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            videos.forEach { video ->
                                val label = video.videoTitle.ifBlank { "Stream" }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    IconButton(
                                        onClick = { enqueueDownload(episode, video) },
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Download,
                                            contentDescription = "Download",
                                        )
                                    }
                                    IconButton(
                                        onClick = {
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
                                        },
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                            contentDescription = "Play",
                                        )
                                    }
                                }
                            }
                        }
                    }
                    selectedHosterName != null -> Text("No playable streams returned for $selectedHosterName.")
                    hosters.isNotEmpty() -> {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            hosters.forEach { hoster ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { loadVideosForHoster(hoster) }
                                        .padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = hoster.hosterName.ifBlank { hoster.hosterUrl.ifBlank { "Server" } },
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    else -> Text("No playable streams returned.")
                }
            },
            dismissButton = if (selectedHosterName != null && hosters.size > 1 && !isLoadingVideos) {
                {
                    TextButton(
                        onClick = {
                            selectedHosterName = null
                            videos = emptyList()
                            videoError = null
                        },
                    ) {
                        Text("Servers")
                    }
                }
            } else {
                null
            },
            confirmButton = {
                TextButton(onClick = { selectedEpisode = null }) {
                    Text("Close")
                }
            },
        )
    }
}
