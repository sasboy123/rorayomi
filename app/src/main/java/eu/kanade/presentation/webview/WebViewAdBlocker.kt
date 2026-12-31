package eu.kanade.presentation.webview

import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * SY-specific file
 * Built-in EasyList / uBlock-style request, popup, and cosmetic ad blocker for Android WebView.
 * Android WebView does not support browser WebExtensions (such as uBlock Origin directly), so
 * this provides lightweight in-process filtering that preserves Cloudflare challenges and media streams.
 */
object WebViewAdBlocker {

    private val EMPTY_BYTES = ByteArray(0)

    private val ALLOWED_CHALLENGE_HOSTS = setOf(
        "challenges.cloudflare.com",
        "hcaptcha.com",
        "newassets.hcaptcha.com",
        "imgs.hcaptcha.com",
        "recaptcha.net",
        "www.recaptcha.net",
        "www.gstatic.com",
    )

    private val BLOCKED_HOST_SUFFIXES = setOf(
        // Major ad & tracking networks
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
        // Anime / streaming popup & redirect networks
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

    private val BLOCKED_URL_PATTERNS = listOf(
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

    private val COSMETIC_AND_POPUP_JS = """
        (function() {
            if (window.__rorayomiAdBlockApplied) return;
            window.__rorayomiAdBlockApplied = true;
            try {
                var style = document.createElement('style');
                style.id = '__rorayomi_adblock_css';
                style.textContent = [
                    'ins.adsbygoogle',
                    '[id^="div-gpt-ad"]',
                    '[id^="google_ads_"]',
                    '[data-ad-slot]',
                    '[data-ad-client]',
                    '.adsbygoogle',
                    '.ad-banner',
                    '.ad-container',
                    '.ad-wrapper',
                    '.adsbox',
                    '.ad-overlay',
                    '.popunder',
                    'iframe[src*="doubleclick.net"]',
                    'iframe[src*="googlesyndication.com"]',
                    'iframe[src*="exoclick.com"]',
                    'iframe[src*="exosrv.com"]',
                    'iframe[src*="magsrv.com"]',
                    'iframe[src*="juicyads.com"]',
                    'iframe[src*="trafficjunky"]',
                    'iframe[src*="highperformanceformat"]',
                    'iframe[src*="adsterra"]'
                ].join(',') + '{ display:none !important; visibility:hidden !important; pointer-events:none !important; height:0 !important; width:0 !important; }';
                (document.head || document.documentElement).appendChild(style);
            } catch (e) {}
            try {
                var origOpen = window.open;
                var blockedHints = ${jsBlockedHintsArray()};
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
        })();
    """.trimIndent()

    private fun jsBlockedHintsArray(): String {
        val hints = listOf(
            "popads", "popcash", "propellerads", "monetag", "adsterra",
            "effectivegatecpm", "highperformanceformat", "highrevenuegate",
            "profitablecpmrate", "exoclick", "exdynsrv", "juicyads",
            "trafficjunky", "trafficstars", "clickadu", "hilltopads",
            "adcash", "admaven", "ad-maven", "doubleclick", "bet365",
            "1xbet", "melbet", "onclkds", "onclick", "dolohen",
        )
        return hints.joinToString(prefix = "[", postfix = "]") { "'$it'" }
    }

    fun shouldBlock(uri: Uri?): Boolean {
        val rawUrl = uri?.toString() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme != "http" && scheme != "https") return false

        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (isChallengeHost(host)) return false

        val path = uri.path?.lowercase(Locale.ROOT).orEmpty()
        if (path.startsWith("/cdn-cgi/") || path.startsWith("/recaptcha/")) return false
        if (MEDIA_EXTENSIONS.any { path.endsWith(it) }) return false

        if (isBlockedHost(host)) return true

        val lowerUrl = rawUrl.lowercase(Locale.ROOT)
        return BLOCKED_URL_PATTERNS.any { lowerUrl.contains(it) }
    }

    fun emptyResponse(): WebResourceResponse {
        return WebResourceResponse("text/plain", "utf-8", 204, "No Content", emptyMap(), ByteArrayInputStream(EMPTY_BYTES))
    }

    fun cosmeticJs(): String = COSMETIC_AND_POPUP_JS

    private fun isChallengeHost(host: String): Boolean {
        return ALLOWED_CHALLENGE_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    private fun isBlockedHost(host: String): Boolean {
        return BLOCKED_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
    }
}
