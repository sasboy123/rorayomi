package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eu.kanade.tachiyomi.animesource.model.Track
import `is`.xyz.mpv.MPVLib
import logcat.LogPriority
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.util.Locale

private enum class AspectMode(val label: String) {
    Fit("Fit"),
    Fill("Fill"),
    Ratio16x9("16:9"),
}

private data class MpvTrack(
    val id: Int,
    val type: String,
    val title: String,
    val selected: Boolean,
)

/**
 * SY-specific file
 * Minimal embedded libmpv video player for anime streams returned by [eu.kanade.tachiyomi.animesource.AnimeSource].
 */
class AnimePlayerActivity : ComponentActivity(), MPVLib.EventObserver, SurfaceHolder.Callback {

    private var streamUrl: String = ""
    private var titleText: String = ""
    private var subtitleText: String = ""
    private var headers: Map<String, String> = emptyMap()
    private var externalSubtitles: List<Track> = emptyList()
    private var externalAudio: List<Track> = emptyList()
    private var extraMpvArgs: List<Pair<String, String>> = emptyList()

    private var mpvInitialized = false
    private var mediaLoaded = false
    private var fileLoadedOnce = false

    private var isPaused by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var positionSec by mutableDoubleStateOf(0.0)
    private var durationSec by mutableDoubleStateOf(0.0)
    private var speed by mutableDoubleStateOf(1.0)
    private var hwDecEnabled by mutableStateOf(true)
    private var aspectMode by mutableStateOf(AspectMode.Fit)
    private var errorText by mutableStateOf<String?>(null)
    private var audioTracks by mutableStateOf<List<MpvTrack>>(emptyList())
    private var subtitleTracks by mutableStateOf<List<MpvTrack>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        streamUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        titleText = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        subtitleText = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        headers = readPairsExtra(EXTRA_HEADER_KEYS, EXTRA_HEADER_VALUES).toMap()
        externalSubtitles = readTracksExtra(EXTRA_SUB_URLS, EXTRA_SUB_LANGS)
        externalAudio = readTracksExtra(EXTRA_AUDIO_URLS, EXTRA_AUDIO_LANGS)
        extraMpvArgs = readPairsExtra(EXTRA_MPV_ARG_KEYS, EXTRA_MPV_ARG_VALUES)

        if (streamUrl.isBlank()) {
            errorText = "No stream URL provided."
        } else {
            initMpv()
        }

        setContent {
            MaterialTheme {
                PlayerScreen(
                    title = titleText,
                    subtitle = subtitleText,
                    isPaused = isPaused,
                    isBuffering = isBuffering,
                    positionSec = positionSec,
                    durationSec = durationSec,
                    speed = speed,
                    hwDecEnabled = hwDecEnabled,
                    aspectMode = aspectMode,
                    errorText = errorText,
                    audioTracks = audioTracks,
                    subtitleTracks = subtitleTracks,
                    surfaceCallback = this,
                    onBack = ::finishWithResult,
                    onTogglePause = ::togglePause,
                    onSeekBy = ::seekBy,
                    onSeekTo = ::seekTo,
                    onCycleSpeed = ::cycleSpeed,
                    onCycleAspect = ::cycleAspect,
                    onToggleHwDec = ::toggleHwDec,
                    onSelectAudio = { id -> setTrack("aid", id) },
                    onSelectSubtitle = { id -> setTrack("sid", id) },
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (mpvInitialized) {
            MPVLib.setPropertyBoolean("pause", true)
        }
    }

    override fun onDestroy() {
        if (mpvInitialized) {
            MPVLib.removeObserver(this)
            MPVLib.detachSurface()
            MPVLib.destroy()
            mpvInitialized = false
        }
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (!mpvInitialized) return
        MPVLib.attachSurface(holder.surface)
        if (!mediaLoaded && streamUrl.isNotBlank()) {
            mediaLoaded = true
            MPVLib.command(arrayOf("loadfile", streamUrl, "replace"))
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (mpvInitialized) {
            MPVLib.setPropertyString("android-surface-size", "${width}x$height")
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (mpvInitialized) {
            MPVLib.detachSurface()
        }
    }

    override fun eventProperty(property: String) = Unit

    override fun eventProperty(property: String, value: Long) {
        if (property == "track-list/count") {
            refreshTracks()
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        runOnUiThread {
            when (property) {
                "pause" -> isPaused = value
                "paused-for-cache" -> isBuffering = value
            }
        }
    }

    override fun eventProperty(property: String, value: String) {
        if (property == "sid" || property == "aid") {
            refreshTracks()
        }
    }

    override fun eventProperty(property: String, value: Double) {
        runOnUiThread {
            when (property) {
                "time-pos" -> positionSec = value.coerceAtLeast(0.0)
                "duration" -> durationSec = value.coerceAtLeast(0.0)
                "speed" -> speed = value
            }
        }
    }

    override fun event(eventId: Int) {
        when (eventId) {
            MPVLib.mpvEventId.MPV_EVENT_START_FILE -> runOnUiThread {
                isBuffering = true
                errorText = null
            }
            MPVLib.mpvEventId.MPV_EVENT_FILE_LOADED -> {
                if (!fileLoadedOnce) {
                    fileLoadedOnce = true
                    var hasSelectedSub = (MPVLib.getPropertyString("sid") ?: "no") != "no"
                    externalSubtitles.forEach { track ->
                        val flag = if (!hasSelectedSub) {
                            hasSelectedSub = true
                            "select"
                        } else {
                            "auto"
                        }
                        MPVLib.command(arrayOf("sub-add", track.url, flag, track.lang))
                    }
                    externalAudio.forEach { track ->
                        MPVLib.command(arrayOf("audio-add", track.url, "auto", track.lang))
                    }
                }
                refreshTracks()
                runOnUiThread { isBuffering = false }
            }
            MPVLib.mpvEventId.MPV_EVENT_PLAYBACK_RESTART -> runOnUiThread {
                isBuffering = false
            }
        }
    }

    override fun efEvent(err: String?) {
        runOnUiThread {
            isBuffering = false
            if (!err.isNullOrBlank()) {
                errorText = err
            }
        }
    }

    private fun copyMpvAssets(): File {
        val mpvDir = File(applicationContext.filesDir, "mpv").apply { mkdirs() }
        listOf("subfont.ttf", "cacert.pem").forEach { name ->
            val target = File(mpvDir, name)
            if (target.isFile && target.length() > 0L) return@forEach
            runCatching {
                assets.open(name).use { input ->
                    target.outputStream().use { output -> input.copyTo(output) }
                }
            }.onFailure { e ->
                logcat(LogPriority.WARN, e) { "Failed to copy mpv asset $name" }
            }
        }
        return mpvDir
    }

    private fun initMpv() {
        try {
            val mpvDir = copyMpvAssets()
            MPVLib.create(applicationContext, "warn")
            MPVLib.setOptionString("config", "yes")
            MPVLib.setOptionString("config-dir", mpvDir.absolutePath)
            MPVLib.setOptionString("sub-fonts-dir", mpvDir.absolutePath)
            MPVLib.setOptionString("profile", "fast")
            MPVLib.setOptionString("vo", "gpu")
            MPVLib.setOptionString("gpu-context", "android")
            MPVLib.setOptionString("opengl-es", "yes")
            MPVLib.setOptionString("ao", "audiotrack")
            MPVLib.setOptionString("hwdec", "mediacodec-copy")
            MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
            MPVLib.setOptionString("keep-open", "yes")
            MPVLib.setOptionString("sub-auto", "fuzzy")
            MPVLib.setOptionString("sub-visibility", "yes")
            MPVLib.setOptionString("slang", "en,eng,english")
            MPVLib.setOptionString("ytdl", "no")
            val caCert = File(mpvDir, "cacert.pem")
            if (caCert.isFile && caCert.length() > 0L) {
                MPVLib.setOptionString("tls-verify", "yes")
                MPVLib.setOptionString("tls-ca-file", caCert.absolutePath)
            }
            MPVLib.setOptionString("demuxer-max-bytes", "${64 * 1024 * 1024}")
            MPVLib.setOptionString("demuxer-max-back-bytes", "${64 * 1024 * 1024}")

            headers.forEach { (key, value) ->
                when (key.lowercase(Locale.ROOT)) {
                    "user-agent" -> MPVLib.setOptionString("user-agent", value)
                    "referer", "referrer" -> MPVLib.setOptionString("referrer", value)
                }
            }
            extraMpvArgs.forEach { (key, value) ->
                MPVLib.setOptionString(key, value)
            }

            MPVLib.init()
            headers.forEach { (key, value) ->
                val lower = key.lowercase(Locale.ROOT)
                if (lower != "user-agent" && lower != "referer" && lower != "referrer") {
                    MPVLib.command(arrayOf("change-list", "http-header-fields", "append", "$key: $value"))
                }
            }

            MPVLib.observeProperty("time-pos", MPVLib.mpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("duration", MPVLib.mpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("pause", MPVLib.mpvFormat.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("paused-for-cache", MPVLib.mpvFormat.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("speed", MPVLib.mpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("track-list/count", MPVLib.mpvFormat.MPV_FORMAT_INT64)
            MPVLib.observeProperty("sid", MPVLib.mpvFormat.MPV_FORMAT_STRING)
            MPVLib.observeProperty("aid", MPVLib.mpvFormat.MPV_FORMAT_STRING)
            MPVLib.addObserver(this)
            mpvInitialized = true
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to initialize libmpv" }
            errorText = "Failed to initialize libmpv: ${e.message ?: e::class.simpleName}"
        }
    }

    private fun refreshTracks() {
        if (!mpvInitialized) return
        val count = MPVLib.getPropertyInt("track-list/count") ?: 0
        val audio = mutableListOf<MpvTrack>()
        val subs = mutableListOf<MpvTrack>()
        for (i in 0 until count) {
            val type = MPVLib.getPropertyString("track-list/$i/type") ?: continue
            val id = MPVLib.getPropertyInt("track-list/$i/id") ?: continue
            val lang = MPVLib.getPropertyString("track-list/$i/lang")
            val title = MPVLib.getPropertyString("track-list/$i/title")
            val selected = MPVLib.getPropertyBoolean("track-list/$i/selected") ?: false
            val label = listOfNotNull(title?.takeIf(String::isNotBlank), lang?.takeIf(String::isNotBlank))
                .joinToString(" - ")
                .ifBlank { "Track $id" }
            val entry = MpvTrack(id = id, type = type, title = label, selected = selected)
            when (type) {
                "audio" -> audio += entry
                "sub" -> subs += entry
            }
        }
        runOnUiThread {
            audioTracks = audio
            subtitleTracks = subs
        }
    }

    private fun togglePause() {
        if (!mpvInitialized) return
        MPVLib.command(arrayOf("cycle", "pause"))
    }

    private fun seekBy(deltaSeconds: Double) {
        if (!mpvInitialized) return
        MPVLib.command(arrayOf("seek", deltaSeconds.toString(), "relative"))
    }

    private fun seekTo(seconds: Double) {
        if (!mpvInitialized) return
        MPVLib.command(arrayOf("seek", seconds.coerceAtLeast(0.0).toString(), "absolute"))
    }

    private fun cycleSpeed() {
        if (!mpvInitialized) return
        val steps = listOf(0.75, 1.0, 1.25, 1.5, 2.0)
        val next = steps.firstOrNull { it > speed + 0.01 } ?: steps.first()
        MPVLib.setPropertyDouble("speed", next)
    }

    private fun cycleAspect() {
        if (!mpvInitialized) return
        val next = when (aspectMode) {
            AspectMode.Fit -> AspectMode.Fill
            AspectMode.Fill -> AspectMode.Ratio16x9
            AspectMode.Ratio16x9 -> AspectMode.Fit
        }
        aspectMode = next
        when (next) {
            AspectMode.Fit -> {
                MPVLib.setPropertyString("video-aspect-override", "-1")
                MPVLib.setPropertyDouble("panscan", 0.0)
            }
            AspectMode.Fill -> {
                MPVLib.setPropertyString("video-aspect-override", "-1")
                MPVLib.setPropertyDouble("panscan", 1.0)
            }
            AspectMode.Ratio16x9 -> {
                MPVLib.setPropertyDouble("panscan", 0.0)
                MPVLib.setPropertyString("video-aspect-override", "16:9")
            }
        }
    }

    private fun toggleHwDec() {
        if (!mpvInitialized) return
        hwDecEnabled = !hwDecEnabled
        MPVLib.setPropertyString("hwdec", if (hwDecEnabled) "mediacodec-copy" else "no")
    }

    private fun setTrack(property: String, trackId: Int?) {
        if (!mpvInitialized) return
        MPVLib.setPropertyString(property, trackId?.toString() ?: "no")
        if (property == "sid") {
            MPVLib.setPropertyBoolean("sub-visibility", trackId != null)
        }
        refreshTracks()
    }

    private fun finishWithResult() {
        setResult(
            RESULT_OK,
            Intent().apply {
                putExtra(EXTRA_RESULT_POSITION_MS, (positionSec * 1000.0).toLong())
                putExtra(EXTRA_RESULT_DURATION_MS, (durationSec * 1000.0).toLong())
            },
        )
        finish()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun readPairsExtra(keysExtra: String, valuesExtra: String): List<Pair<String, String>> {
        val keys = intent.getStringArrayListExtra(keysExtra).orEmpty()
        val values = intent.getStringArrayListExtra(valuesExtra).orEmpty()
        return keys.zip(values)
    }

    private fun readTracksExtra(urlsExtra: String, langsExtra: String): List<Track> {
        return readPairsExtra(urlsExtra, langsExtra).map { (url, lang) -> Track(url = url, lang = lang) }
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SUBTITLE = "subtitle"
        private const val EXTRA_HEADER_KEYS = "header_keys"
        private const val EXTRA_HEADER_VALUES = "header_values"
        private const val EXTRA_SUB_URLS = "sub_urls"
        private const val EXTRA_SUB_LANGS = "sub_langs"
        private const val EXTRA_AUDIO_URLS = "audio_urls"
        private const val EXTRA_AUDIO_LANGS = "audio_langs"
        private const val EXTRA_MPV_ARG_KEYS = "mpv_arg_keys"
        private const val EXTRA_MPV_ARG_VALUES = "mpv_arg_values"

        const val EXTRA_RESULT_POSITION_MS = "result_position_ms"
        const val EXTRA_RESULT_DURATION_MS = "result_duration_ms"

        fun newIntent(
            context: Context,
            url: String,
            title: String,
            subtitle: String,
            headers: Map<String, String> = emptyMap(),
            subtitleTracks: List<Track> = emptyList(),
            audioTracks: List<Track> = emptyList(),
            mpvArgs: List<Pair<String, String>> = emptyList(),
        ): Intent {
            return Intent(context, AnimePlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putStringArrayListExtra(EXTRA_HEADER_KEYS, ArrayList(headers.keys))
                putStringArrayListExtra(EXTRA_HEADER_VALUES, ArrayList(headers.values))
                putStringArrayListExtra(EXTRA_SUB_URLS, ArrayList(subtitleTracks.map { it.url }))
                putStringArrayListExtra(EXTRA_SUB_LANGS, ArrayList(subtitleTracks.map { it.lang }))
                putStringArrayListExtra(EXTRA_AUDIO_URLS, ArrayList(audioTracks.map { it.url }))
                putStringArrayListExtra(EXTRA_AUDIO_LANGS, ArrayList(audioTracks.map { it.lang }))
                putStringArrayListExtra(EXTRA_MPV_ARG_KEYS, ArrayList(mpvArgs.map { it.first }))
                putStringArrayListExtra(EXTRA_MPV_ARG_VALUES, ArrayList(mpvArgs.map { it.second }))
            }
        }
    }
}

@Composable
private fun PlayerScreen(
    title: String,
    subtitle: String,
    isPaused: Boolean,
    isBuffering: Boolean,
    positionSec: Double,
    durationSec: Double,
    speed: Double,
    hwDecEnabled: Boolean,
    aspectMode: AspectMode,
    errorText: String?,
    audioTracks: List<MpvTrack>,
    subtitleTracks: List<MpvTrack>,
    surfaceCallback: SurfaceHolder.Callback,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onSeekBy: (Double) -> Unit,
    onSeekTo: (Double) -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleHwDec: () -> Unit,
    onSelectAudio: (Int?) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var trackDialogType by remember { mutableStateOf<String?>(null) }
    val interactionSource = remember { MutableInteractionSource() }

    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(interactionSource = interactionSource, indication = null) {
                    controlsVisible = !controlsVisible
                },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(surfaceCallback)
                    }
                },
            )

            if (isBuffering && errorText == null) {
                CircularProgressIndicator(
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            errorText?.let { err ->
                Text(
                    text = err,
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.75f))
                        .padding(16.dp),
                )
            }

            AnimatedVisibility(
                visible = controlsVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle.isNotBlank()) {
                                Text(
                                    text = subtitle,
                                    color = Color.White.copy(alpha = 0.8f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        TextButton(onClick = onToggleHwDec) {
                            Text(text = if (hwDecEnabled) "HW+" else "SW", color = Color.White)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = { onSeekBy(-10.0) }) {
                            Text("-10s", color = Color.White)
                        }
                        Spacer(modifier = Modifier.width(24.dp))
                        IconButton(
                            onClick = onTogglePause,
                            modifier = Modifier.size(56.dp),
                        ) {
                            Icon(
                                imageVector = if (isPaused) {
                                    MaterialSymbols.RoundedFilled.PlayArrow
                                } else {
                                    MaterialSymbols.RoundedFilled.Pause
                                },
                                contentDescription = if (isPaused) "Play" else "Pause",
                                tint = Color.White,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(24.dp))
                        TextButton(onClick = { onSeekBy(10.0) }) {
                            Text("+10s", color = Color.White)
                        }
                    }

                    Column(modifier = Modifier.fillMaxWidth()) {
                        val sliderMax = durationSec.toFloat().coerceAtLeast(1f)
                        Slider(
                            value = positionSec.toFloat().coerceIn(0f, sliderMax),
                            valueRange = 0f..sliderMax,
                            onValueChange = { onSeekTo(it.toDouble()) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${formatTime(positionSec)} / ${formatTime(durationSec)}",
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = onCycleSpeed) {
                                    Text(
                                        text = String.format(Locale.US, "%.2gx", speed),
                                        color = Color.White,
                                    )
                                }
                                TextButton(onClick = onCycleAspect) {
                                    Text(text = aspectMode.label, color = Color.White)
                                }
                                TextButton(onClick = { trackDialogType = "audio" }) {
                                    Text(text = "Audio", color = Color.White)
                                }
                                TextButton(onClick = { trackDialogType = "sub" }) {
                                    Text(text = "Subs", color = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    trackDialogType?.let { type ->
        val tracks = if (type == "audio") audioTracks else subtitleTracks
        TrackSelectionDialog(
            title = if (type == "audio") "Audio track" else "Subtitle track",
            tracks = tracks,
            allowDisable = type == "sub",
            onSelect = { id ->
                if (type == "audio") onSelectAudio(id) else onSelectSubtitle(id)
                trackDialogType = null
            },
            onDismiss = { trackDialogType = null },
        )
    }
}

@Composable
private fun TrackSelectionDialog(
    title: String,
    tracks: List<MpvTrack>,
    allowDisable: Boolean,
    onSelect: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (allowDisable) {
                    val noneSelected = tracks.none { it.selected }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(null) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = noneSelected, onClick = { onSelect(null) })
                        Text("Off")
                    }
                }
                if (tracks.isEmpty()) {
                    Text("No tracks available.")
                } else {
                    tracks.forEach { track ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(track.id) }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = track.selected, onClick = { onSelect(track.id) })
                            Text(track.title)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

private fun formatTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0L)
    val hrs = total / 3600
    val mins = (total % 3600) / 60
    val secs = total % 60
    return if (hrs > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
