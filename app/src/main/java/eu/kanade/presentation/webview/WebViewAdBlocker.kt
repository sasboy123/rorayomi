package eu.kanade.presentation.webview

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import androidx.core.content.edit
import eu.kanade.tachiyomi.network.GET
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.core.downloadrs.RustAdblockClient
import tachiyomi.core.common.util.system.logcat
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * SY-specific file
 * WebView ad, tracker, popup, and cosmetic blocker powered by Brave's `adblock-rust` engine
 * over UniFFI (parsing EasyList, EasyPrivacy, and uBlock Origin filter lists), with a
 * built-in fallback ruleset before lists finish downloading or when offline.
 */
object WebViewAdBlocker {

    private const val PREFS_NAME = "webview_adblock_prefs"
    private const val KEY_ALLOWLISTED_HOSTS = "allowlisted_hosts"
    private const val KEY_LISTS_VERSION = "filter_lists_version"
    private const val FILTER_LISTS_VERSION = 2
    private val REFRESH_INTERVAL_MS = TimeUnit.DAYS.toMillis(7)

    val DEFAULT_FILTER_LIST_URLS = listOf(
        "https://easylist.to/easylist/easylist.txt",
        "https://easylist.to/easylist/easyprivacy.txt",
        "https://ublockorigin.github.io/uAssets/filters/filters.min.txt",
        "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt",
        "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/quick-fixes.txt",
        "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/resource-abuse.txt",
        "https://filters.adtidy.org/extension/ublock/filters/11.txt",
        "https://filters.adtidy.org/extension/ublock/filters/19.txt",
    )

    private val EMPTY_BYTES = ByteArray(0)
    private val refreshLock = Mutex()

    @Volatile
    private var allowlistedHosts: Set<String> = emptySet()

    @Volatile
    private var prefsLoaded = false

    private val ALLOWED_CHALLENGE_HOSTS = setOf(
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "newassets.hcaptcha.com",
        "imgs.hcaptcha.com",
        "recaptcha.net",
        "www.recaptcha.net",
        "www.gstatic.com",
    )

    private val FALLBACK_BLOCKED_HOST_SUFFIXES = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "googletagmanager.com",
        "google-analytics.com",
        "analytics.google.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "amazon-adsystem.com",
        "advertising.com",
        "adnxs.com",
        "rubiconproject.com",
        "pubmatic.com",
        "openx.net",
        "casalemedia.com",
        "criteo.com",
        "criteo.net",
        "adsrvr.org",
        "adform.net",
        "media.net",
        "outbrain.com",
        "taboola.com",
        "revcontent.com",
        "mgid.com",
        "adskeeper.com",
        "adskeeper.co.uk",
        "scorecardresearch.com",
        "quantserve.com",
        "moatads.com",
        "hotjar.com",
        "clarity.ms",
        "mc.yandex.ru",
        "an.yandex.ru",
        "histats.com",
        "statcounter.com",
        "onesignal.com",
        "pushwoosh.com",
        "popads.net",
        "popcash.net",
        "propellerads.com",
        "propush.me",
        "monetag.com",
        "alwingulla.com",
        "adsterra.com",
        "effectivegatecpm.com",
        "highperformanceformat.com",
        "highrevenuegate.com",
        "profitablecpmrate.com",
        "topcreativeformat.com",
        "realizationnewest.com",
        "syndication.exdynsrv.com",
        "exdynsrv.com",
        "exoclick.com",
        "exosrv.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficjunky.com",
        "trafficfactory.biz",
        "trafficstars.com",
        "clickadu.com",
        "hilltopads.net",
        "hilltopads.com",
        "adcash.com",
        "acscdn.com",
        "yllix.com",
        "a-ads.com",
        "coinzilla.com",
        "bitmedia.io",
        "galaksion.com",
        "onclkds.com",
        "onclickalgo.com",
        "onclickmax.com",
        "onclicksuper.com",
        "pushame.com",
        "pushengage.com",
        "izooto.com",
        "bet365.com",
        "1xbet.com",
        "melbet.com",
        "adspyglass.com",
        "a.magsrv.com",
        "magsrv.com",
        "realsrv.com",
        "syndication.realsrv.com",
        "pemsrv.com",
        "admaven.com",
        "ad-maven.com",
        "dolohen.com",
        "richpush.co",
        "richads.com",
        "evadav.com",
        "infolinks.com",
        "viglink.com",
        "skimresources.com",
        "coinhive.com",
        "jsecoin.com",
        "cryptoloot.pro",
    )

    private val MEDIA_EXTENSIONS = listOf(
        ".m3u8",
        ".mpd",
        ".mp4",
        ".mkv",
        ".webm",
        ".ts",
        ".m4s",
        ".vtt",
        ".ass",
        ".srt",
    )

    private val FALLBACK_URL_PATTERNS = listOf(
        "/pagead/",
        "/ads/js/",
        "/adserver",
        "/popunder",
        "/pop.js",
        "/pops.js",
        "/prebid",
        "/vast.xml",
        "/adsbygoogle.js",
        "effectivegatecpm",
        "highrevenuegate",
        "profitablecpmrate",
        "topcreativeformat",
    )

    private val FALLBACK_COSMETIC_CSS = listOf(
        "ins.adsbygoogle",
        "[id^=\"div-gpt-ad\"]",
        "[id^=\"google_ads_\"]",
        "[data-ad-slot]",
        "[data-ad-client]",
        ".adsbygoogle",
        ".ad-banner",
        ".ad-container",
        ".ad-wrapper",
        ".adsbox",
        ".ad-overlay",
        ".popunder",
        "iframe[src*=\"doubleclick.net\"]",
        "iframe[src*=\"googlesyndication.com\"]",
        "iframe[src*=\"exoclick.com\"]",
        "iframe[src*=\"exosrv.com\"]",
        "iframe[src*=\"magsrv.com\"]",
        "iframe[src*=\"juicyads.com\"]",
        "iframe[src*=\"trafficjunky\"]",
        "iframe[src*=\"highperformanceformat\"]",
        "iframe[src*=\"adsterra\"]",
    ).joinToString(",") +
        "{display:none!important;visibility:hidden!important;pointer-events:none!important;height:0!important;width:0!important;}"

    private val POPUP_HINTS = listOf(
        "popads", "popcash", "propellerads", "monetag", "adsterra",
        "effectivegatecpm", "highperformanceformat", "highrevenuegate",
        "profitablecpmrate", "exoclick", "exdynsrv", "juicyads",
        "trafficjunky", "trafficstars", "clickadu", "hilltopads",
        "adcash", "admaven", "ad-maven", "doubleclick", "bet365",
        "1xbet", "melbet", "onclkds", "onclick", "dolohen",
    )

    fun ensurePrefsLoaded(context: Context) {
        if (prefsLoaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        allowlistedHosts = prefs.getStringSet(KEY_ALLOWLISTED_HOSTS, emptySet()).orEmpty().toSet()
        prefsLoaded = true
    }

    fun isHostAllowlisted(host: String?): Boolean {
        val normalized = host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return normalized in allowlistedHosts
    }

    fun setHostAllowlisted(context: Context, host: String?, allowlisted: Boolean) {
        val normalized = host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return
        ensurePrefsLoaded(context)
        val updated = if (allowlisted) {
            allowlistedHosts + normalized
        } else {
            allowlistedHosts - normalized
        }
        allowlistedHosts = updated
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putStringSet(KEY_ALLOWLISTED_HOSTS, updated)
        }
    }

    fun loadedRuleCount(): Int = RustAdblockClient.loadedRuleCount()

    fun isRustEngineLoaded(): Boolean = RustAdblockClient.isLoaded()

    suspend fun ensureEngineReady(context: Context) {
        val appContext = context.applicationContext
        ensurePrefsLoaded(appContext)
        val loadedCache = RustAdblockClient.loadFromCache(appContext)
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedVersion = prefs.getInt(KEY_LISTS_VERSION, 0)
        val ageMs = System.currentTimeMillis() - RustAdblockClient.lastUpdatedMillis(appContext)
        if (!loadedCache || cachedVersion < FILTER_LISTS_VERSION || ageMs > REFRESH_INTERVAL_MS) {
            val rules = refreshFilterLists(appContext)
            if (rules > 0) {
                prefs.edit { putInt(KEY_LISTS_VERSION, FILTER_LISTS_VERSION) }
            }
        }
    }

    suspend fun refreshFilterLists(context: Context): Int = withContext(Dispatchers.IO) {
        if (!RustAdblockClient.isAvailable()) return@withContext 0
        val appContext = context.applicationContext
        refreshLock.withLock {
            val client = appContext.appGraph.networkHelper.client
            val downloaded = mutableListOf<String>()
            for (url in DEFAULT_FILTER_LIST_URLS) {
                runCatching {
                    client.newCall(GET(url)).execute().use { response ->
                        if (response.isSuccessful) {
                            response.body.string().takeIf { it.isNotBlank() }?.let(downloaded::add)
                        }
                    }
                }.onFailure { err ->
                    logcat(LogPriority.WARN, err) { "Failed to download filter list $url" }
                }
            }
            if (downloaded.isEmpty()) {
                return@withLock RustAdblockClient.loadedRuleCount()
            }
            RustAdblockClient.replaceFromLists(appContext, downloaded)
        }
    }

    fun shouldBlock(
        uri: Uri?,
        sourceUrl: String = "",
        requestType: String = "other",
    ): Boolean {
        val rawUrl = uri?.toString() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (isChallengeHost(host)) return false

        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        if (path.startsWith("/cdn-cgi/") || path.startsWith("/recaptcha/")) return false
        if (MEDIA_EXTENSIONS.any { path.endsWith(it) }) return false

        // Consult Brave's adblock-rust engine (EasyList + EasyPrivacy + uBlock Origin) first.
        val rustDecision = RustAdblockClient.shouldBlock(
            url = rawUrl,
            sourceUrl = sourceUrl.ifBlank { rawUrl },
            requestType = requestType,
        )
        if (rustDecision != null) {
            return rustDecision
        }

        // Fast fallback before full filter lists finish downloading.
        if (isFallbackBlockedHost(host)) return true
        val lowerUrl = rawUrl.lowercase(Locale.ROOT)
        return FALLBACK_URL_PATTERNS.any { lowerUrl.contains(it) }
    }

    fun inferRequestType(uri: Uri?, isMainFrame: Boolean): String {
        if (isMainFrame) return "document"
        val path = uri?.path?.lowercase(Locale.ROOT).orEmpty()
        return when {
            path.endsWith(".js") || path.endsWith(".mjs") -> "script"
            path.endsWith(".css") -> "stylesheet"
            path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg") -> "image"
            path.endsWith(".woff") || path.endsWith(".woff2") || path.endsWith(".ttf") -> "font"
            path.endsWith(".xml") || path.endsWith(".json") -> "xmlhttprequest"
            else -> "other"
        }
    }

    fun emptyResponse(): WebResourceResponse {
        return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
    }

    fun cosmeticJs(pageUrl: String): String {
        val rustCss = if (pageUrl.startsWith("http")) RustAdblockClient.cosmeticCss(pageUrl) else ""
        val combinedCss = buildString {
            append(FALLBACK_COSMETIC_CSS)
            if (rustCss.isNotBlank()) {
                append('\n')
                append(rustCss)
            }
        }
        val escapedCss = combinedCss
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "")
            .replace("\r", "")
        val hintsArray = POPUP_HINTS.joinToString(prefix = "[", postfix = "]") { "'$it'" }
        return """
            (function() {
                try {
                    var id = '__rorayomi_adblock_css';
                    var style = document.getElementById(id);
                    if (!style) {
                        style = document.createElement('style');
                        style.id = id;
                        (document.head || document.documentElement).appendChild(style);
                    }
                    style.textContent = '$escapedCss';
                } catch (e) {}
                if (!window.__rorayomiAdBlockOpenPatched) {
                    window.__rorayomiAdBlockOpenPatched = true;
                    try {
                        var origOpen = window.open;
                        var blockedHints = $hintsArray;
                        window.open = function(url) {
                            if (typeof url === 'string' && url.length > 0) {
                                var lower = url.toLowerCase();
                                for (var i = 0; i < blockedHints.length; i++) {
                                    if (lower.indexOf(blockedHints[i]) !== -1) {
                                        return null;
                                    }
                                }
                            }
                            return origOpen ? origOpen.apply(window, arguments) : null;
                        };
                    } catch (e) {}
                }
            })();
        """.trimIndent()
    }

    private fun isChallengeHost(host: String): Boolean {
        return ALLOWED_CHALLENGE_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun isFallbackBlockedHost(host: String): Boolean {
        return FALLBACK_BLOCKED_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
    }
}
