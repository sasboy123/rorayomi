package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import eu.kanade.presentation.theme.RorayomiShapes
import eu.kanade.presentation.theme.RorayomiSpacing
import eu.kanade.presentation.theme.RorayomiTypography
import eu.kanade.presentation.theme.colorscheme.RorayomiColorScheme
import eu.kanade.tachiyomi.animesource.model.Track
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.delay
import logcat.LogPriority
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.roundedfilled.Pause
import mihon.icons.materialsymbols.roundedfilled.PlayArrow
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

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
 * Embedded libmpv video player for anime streams returned by [eu.kanade.tachiyomi.animesource.AnimeSource]
 * with translucent gradient HUD scrims, double-tap seek, brightness/volume gestures, and bottom-sheet track pickers.
 */
class AnimePlayerActivity : ComponentActivity(), MPVLib.EventObserver, SurfaceHolder.Callback {

    private var streamUrl: String = ""
    private var titleText: String = ""
    private var subtitleText: String = ""
    private var episodeNumber: Float = -1f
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
    private var skipIntervals by mutableStateOf<List<AniSkipInterval>>(emptyList())

    private lateinit var audioManager: AudioManager
    private var maxVolume = 15
    private var currentBrightness by mutableFloatStateOf(0.5f)
    private var currentVolumeFraction by mutableFloatStateOf(0.5f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        currentVolumeFraction = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVolume
        currentBrightness = readInitialBrightness()

        streamUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        titleText = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        subtitleText = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        episodeNumber = intent.getFloatExtra(EXTRA_EPISODE_NUMBER, -1f)
            .takeIf { it > 0f } ?: AniSkipClient.parseEpisodeNumber(subtitleText)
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
            MaterialTheme(
                colorScheme = RorayomiColorScheme.darkScheme,
                shapes = RorayomiShapes,
                typography = RorayomiTypography,
            ) {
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
                    skipIntervals = skipIntervals,
                    brightness = currentBrightness,
                    volume = currentVolumeFraction,
                    surfaceCallback = this,
                    onBack = ::finishWithResult,
                    onTogglePause = ::togglePause,
                    onSeekBy = ::seekBy,
                    onSeekTo = ::seekTo,
                    onCycleSpeed = ::cycleSpeed,
                    onCycleAspect = ::cycleAspect,
                    onToggleHwDec = ::toggleHwDec,
                    onAdjustBrightness = ::adjustBrightness,
                    onAdjustVolume = ::adjustVolume,
                    onSelectAudio = { id -> setTrack("aid", id) },
                    onSelectSubtitle = { id -> setTrack("sid", id) },
                )
                LaunchedEffect(titleText, episodeNumber, (durationSec / 10.0).toInt()) {
                    if (skipIntervals.isEmpty() && titleText.isNotBlank() && episodeNumber > 0f) {
                        val fetched = AniSkipClient.fetchSkipTimes(
                            context = this@AnimePlayerActivity,
                            animeTitle = titleText,
                            episodeNumber = episodeNumber,
                            episodeLengthSec = durationSec,
                        )
                        if (fetched.isNotEmpty()) {
                            skipIntervals = fetched
                        }
                    }
                }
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

    private fun readInitialBrightness(): Float {
        val current = window.attributes.screenBrightness
        if (current in 0f..1f) return current
        return runCatching {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        }.getOrDefault(0.5f).coerceIn(0.02f, 1f)
    }

    private fun adjustBrightness(delta: Float) {
        val next = (currentBrightness + delta).coerceIn(0.02f, 1f)
        currentBrightness = next
        window.attributes = window.attributes.apply {
            screenBrightness = next
        }
    }

    private fun adjustVolume(delta: Float) {
        val next = (currentVolumeFraction + delta).coerceIn(0f, 1f)
        currentVolumeFraction = next
        val target = (next * maxVolume).roundToInt().coerceIn(0, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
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
        private const val EXTRA_EPISODE_NUMBER = "episode_number"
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
            episodeNumber: Float = -1f,
        ): Intent {
            return Intent(context, AnimePlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_SUBTITLE, subtitle)
                putExtra(EXTRA_EPISODE_NUMBER, episodeNumber)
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

@OptIn(ExperimentalMaterial3Api::class)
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
    skipIntervals: List<AniSkipInterval>,
    brightness: Float,
    volume: Float,
    surfaceCallback: SurfaceHolder.Callback,
    onBack: () -> Unit,
    onTogglePause: () -> Unit,
    onSeekBy: (Double) -> Unit,
    onSeekTo: (Double) -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleAspect: () -> Unit,
    onToggleHwDec: () -> Unit,
    onAdjustBrightness: (Float) -> Unit,
    onAdjustVolume: (Float) -> Unit,
    onSelectAudio: (Int?) -> Unit,
    onSelectSubtitle: (Int?) -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var isLocked by remember { mutableStateOf(false) }
    var trackSheetType by remember { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var interactionTick by remember { mutableIntStateOf(0) }

    var seekIndicatorDelta by remember { mutableIntStateOf(0) }
    var seekIndicatorSide by remember { mutableStateOf<String?>(null) }
    var seekIndicatorTick by remember { mutableIntStateOf(0) }

    var activeGestureLabel by remember { mutableStateOf<String?>(null) }
    var activeGestureFraction by remember { mutableFloatStateOf(0f) }

    val coral = MaterialTheme.colorScheme.primary
    val hasActiveSub = subtitleTracks.any { it.selected }
    val activeSkip = remember(positionSec, skipIntervals) {
        skipIntervals.firstOrNull { positionSec in it.startTimeSec..it.endTimeSec }
    }

    // Auto-hide controls after 4 seconds while actively playing
    LaunchedEffect(controlsVisible, isPaused, trackSheetType, interactionTick, isLocked) {
        if (controlsVisible && !isPaused && trackSheetType == null) {
            delay(4000)
            controlsVisible = false
        }
    }

    // Auto-dismiss double-tap seek indicator
    LaunchedEffect(seekIndicatorTick) {
        if (seekIndicatorSide != null) {
            delay(750)
            seekIndicatorSide = null
            seekIndicatorDelta = 0
        }
    }

    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onSizeChanged { viewportSize = it }
                .pointerInput(isLocked, viewportSize) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            interactionTick++
                        },
                        onDoubleTap = { offset ->
                            if (isLocked) return@detectTapGestures
                            val width = viewportSize.width.coerceAtLeast(1)
                            when {
                                offset.x < width * 0.35f -> {
                                    onSeekBy(-10.0)
                                    seekIndicatorDelta = if (seekIndicatorSide == "left") seekIndicatorDelta - 10 else -10
                                    seekIndicatorSide = "left"
                                    seekIndicatorTick++
                                }
                                offset.x > width * 0.65f -> {
                                    onSeekBy(10.0)
                                    seekIndicatorDelta = if (seekIndicatorSide == "right") seekIndicatorDelta + 10 else 10
                                    seekIndicatorSide = "right"
                                    seekIndicatorTick++
                                }
                                else -> {
                                    onTogglePause()
                                    interactionTick++
                                }
                            }
                        },
                    )
                }
                .pointerInput(isLocked, viewportSize) {
                    var dragIsBrightness = true
                    detectVerticalDragGestures(
                        onDragStart = { startOffset ->
                            if (isLocked) return@detectVerticalDragGestures
                            val width = viewportSize.width.coerceAtLeast(1)
                            dragIsBrightness = startOffset.x < width * 0.5f
                            activeGestureLabel = if (dragIsBrightness) "Brightness" else "Volume"
                            activeGestureFraction = if (dragIsBrightness) brightness else volume
                        },
                        onDragEnd = { activeGestureLabel = null },
                        onDragCancel = { activeGestureLabel = null },
                        onVerticalDrag = { _, dragAmount ->
                            if (isLocked) return@detectVerticalDragGestures
                            val height = viewportSize.height.coerceAtLeast(1).toFloat()
                            val delta = -dragAmount / (height * 0.65f)
                            if (dragIsBrightness) {
                                onAdjustBrightness(delta)
                                activeGestureFraction = (activeGestureFraction + delta).coerceIn(0.02f, 1f)
                            } else {
                                onAdjustVolume(delta)
                                activeGestureFraction = (activeGestureFraction + delta).coerceIn(0f, 1f)
                            }
                        },
                    )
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

            // Double-tap seek feedback pills (left / right)
            AnimatedVisibility(
                visible = seekIndicatorSide == "left",
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 52.dp),
            ) {
                SeekFeedbackPill(text = "${seekIndicatorDelta}s")
            }

            AnimatedVisibility(
                visible = seekIndicatorSide == "right",
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 52.dp),
            ) {
                SeekFeedbackPill(text = "+${seekIndicatorDelta}s")
            }

            // Brightness / Volume vertical drag pill indicator
            AnimatedVisibility(
                visible = activeGestureLabel != null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.Center),
            ) {
                GestureIndicatorPill(
                    label = activeGestureLabel.orEmpty(),
                    fraction = activeGestureFraction,
                )
            }

            if (isBuffering && errorText == null) {
                CircularProgressIndicator(
                    color = coral,
                    strokeWidth = 3.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(44.dp),
                )
            }

            errorText?.let { err ->
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = Color(0xD90F1117),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 32.dp),
                ) {
                    Text(
                        text = err,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            // AniSkip floating Skip Intro / Outro / Recap button
            AnimatedVisibility(
                visible = activeSkip != null && !isLocked,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .padding(end = 22.dp, bottom = if (controlsVisible) 118.dp else 28.dp),
            ) {
                activeSkip?.let { skip ->
                    Surface(
                        shape = CircleShape,
                        color = coral,
                        shadowElevation = 6.dp,
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                        onClick = {
                            onSeekTo(skip.endTimeSec)
                            interactionTick++
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.RoundedFilled.PlayArrow,
                                contentDescription = null,
                                tint = Color(0xFF1F0007),
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = skip.label,
                                color = Color(0xFF1F0007),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            )
                        }
                    }
                }
            }

            // Minimal unlock pill when screen gestures are locked
            AnimatedVisibility(
                visible = controlsVisible && isLocked,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(20.dp),
            ) {
                PlayerPillButton(
                    text = "Unlock",
                    highlighted = true,
                    onClick = {
                        isLocked = false
                        interactionTick++
                    },
                )
            }

            // Edge-to-edge translucent top & bottom gradient scrims + HUD controls
            AnimatedVisibility(
                visible = controlsVisible && !isLocked,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Top gradient scrim
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(124.dp)
                            .align(Alignment.TopCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.78f),
                                        Color.Transparent,
                                    ),
                                ),
                            ),
                    )

                    // Bottom gradient scrim
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(152.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.84f),
                                    ),
                                ),
                            ),
                    )

                    // Top bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.TopCenter)
                            .displayCutoutPadding()
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0x990F1117),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                            modifier = Modifier.size(40.dp),
                            onClick = onBack,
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
                                    color = Color.White.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        PlayerPillButton(
                            text = if (hwDecEnabled) "HW+" else "SW",
                            highlighted = hwDecEnabled,
                            onClick = {
                                onToggleHwDec()
                                interactionTick++
                            },
                        )

                        PlayerPillButton(
                            text = "Lock",
                            highlighted = false,
                            onClick = {
                                isLocked = true
                                controlsVisible = false
                            },
                        )
                    }

                    // Center transport controls
                    Row(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PlayerPillButton(
                            text = "-10s",
                            highlighted = false,
                            onClick = {
                                onSeekBy(-10.0)
                                interactionTick++
                            },
                        )

                        Surface(
                            shape = CircleShape,
                            color = coral,
                            shadowElevation = 6.dp,
                            modifier = Modifier.size(64.dp),
                            onClick = {
                                onTogglePause()
                                interactionTick++
                            },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = if (isPaused) {
                                        MaterialSymbols.RoundedFilled.PlayArrow
                                    } else {
                                        MaterialSymbols.RoundedFilled.Pause
                                    },
                                    contentDescription = if (isPaused) "Play" else "Pause",
                                    tint = Color(0xFF1F0007),
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }

                        PlayerPillButton(
                            text = "+10s",
                            highlighted = false,
                            onClick = {
                                onSeekBy(10.0)
                                interactionTick++
                            },
                        )
                    }

                    // Bottom seek bar and control pills
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .displayCutoutPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        val sliderMax = durationSec.toFloat().coerceAtLeast(1f)
                        Slider(
                            value = positionSec.toFloat().coerceIn(0f, sliderMax),
                            valueRange = 0f..sliderMax,
                            onValueChange = {
                                onSeekTo(it.toDouble())
                                interactionTick++
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = coral,
                                activeTrackColor = coral,
                                inactiveTrackColor = Color.White.copy(alpha = 0.28f),
                            ),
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

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PlayerPillButton(
                                    text = String.format(Locale.US, "%.2gx", speed),
                                    highlighted = speed < 0.99 || speed > 1.01,
                                    onClick = {
                                        onCycleSpeed()
                                        interactionTick++
                                    },
                                )
                                PlayerPillButton(
                                    text = aspectMode.label,
                                    highlighted = aspectMode != AspectMode.Fit,
                                    onClick = {
                                        onCycleAspect()
                                        interactionTick++
                                    },
                                )
                                PlayerPillButton(
                                    text = "Audio",
                                    highlighted = audioTracks.size > 1,
                                    onClick = {
                                        trackSheetType = "audio"
                                        interactionTick++
                                    },
                                )
                                PlayerPillButton(
                                    text = "Subs",
                                    highlighted = hasActiveSub,
                                    onClick = {
                                        trackSheetType = "sub"
                                        interactionTick++
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    trackSheetType?.let { type ->
        val tracks = if (type == "audio") audioTracks else subtitleTracks
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { trackSheetType = null },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            TrackSelectionSheetContent(
                title = if (type == "audio") "Audio track" else "Subtitle track",
                tracks = tracks,
                allowDisable = type == "sub",
                onSelect = { id ->
                    if (type == "audio") onSelectAudio(id) else onSelectSubtitle(id)
                    trackSheetType = null
                },
            )
        }
    }
}

@Composable
private fun PlayerPillButton(
    text: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val container = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.24f)
    } else {
        Color(0x990F1117)
    }
    val borderColor = if (highlighted) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
    } else {
        Color.White.copy(alpha = 0.2f)
    }
    val contentColor = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        Color.White
    }

    Surface(
        shape = CircleShape,
        color = container,
        border = BorderStroke(1.dp, borderColor),
        onClick = onClick,
    ) {
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun SeekFeedbackPill(text: String) {
    Surface(
        shape = CircleShape,
        color = Color(0xB80F1117),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun GestureIndicatorPill(
    label: String,
    fraction: Float,
) {
    val percent = (fraction * 100).roundToInt().coerceIn(0, 100)
    Surface(
        shape = MaterialTheme.shapes.large,
        color = Color(0xCC0F1117),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
    ) {
        Column(
            modifier = Modifier
                .width(148.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "$label  $percent%",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.22f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun TrackSelectionSheetContent(
    title: String,
    tracks: List<MpvTrack>,
    allowDisable: Boolean,
    onSelect: (Int?) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = RorayomiSpacing.lg)
            .padding(bottom = RorayomiSpacing.xl),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 4.dp),
        )

        if (allowDisable) {
            TrackOptionRow(
                label = "Off",
                selected = tracks.none { it.selected },
                onClick = { onSelect(null) },
            )
        }

        if (tracks.isEmpty()) {
            Text(
                text = "No tracks available.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            tracks.forEach { track ->
                TrackOptionRow(
                    label = track.title,
                    selected = track.selected,
                    onClick = { onSelect(track.id) },
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun TrackOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val container = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val border = if (selected) {
        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = container,
        border = border,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (selected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(modifier = Modifier.width(12.dp))
                Icon(
                    imageVector = MaterialSymbols.Rounded.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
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
