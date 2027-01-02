package eu.kanade.tachiyomi.ui.anime

import android.content.Context
import eu.kanade.tachiyomi.network.GET
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import mihon.app.di.appGraph
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

/**
 * SY-specific file
 * Fetches anime intro/outro/recap skip intervals from the AniSkip API (`api.aniskip.com`),
 * following the workflow used by https://github.com/synacktraa/ani-skip.
 */
data class AniSkipInterval(
    val skipType: String,
    val startTimeSec: Double,
    val endTimeSec: Double,
) {
    val label: String
        get() = when (skipType) {
            "op", "mixed-op" -> "Skip Intro"
            "ed", "mixed-ed" -> "Skip Outro"
            "recap" -> "Skip Recap"
            else -> "Skip"
        }
}

object AniSkipClient {

    private const val ANILIST_ENDPOINT = "https://graphql.anilist.co"
    private const val ANISKIP_BASE_URL = "https://api.aniskip.com/v2/skip-times"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val json = Json { ignoreUnknownKeys = true }
    private val malIdCache = ConcurrentHashMap<String, Int>()
    private val EPISODE_REGEX = Regex("""(?:ep(?:isode)?\.?\s*|^|\s)(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)

    suspend fun fetchSkipTimes(
        context: Context,
        animeTitle: String,
        episodeNumber: Float,
        episodeLengthSec: Double,
    ): List<AniSkipInterval> = withContext(Dispatchers.IO) {
        val cleanTitle = normalizeTitle(animeTitle)
        if (cleanTitle.isBlank()) return@withContext emptyList()
        val epInt = episodeNumber.takeIf { it > 0f }?.toInt() ?: return@withContext emptyList()
        val client = context.applicationContext.appGraph.networkHelper.client

        val malId = malIdCache[cleanTitle] ?: resolveMalId(client, cleanTitle)?.also { id ->
            malIdCache[cleanTitle] = id
        } ?: return@withContext emptyList()

        val lengthParam = episodeLengthSec.takeIf { it > 60.0 }?.roundToInt() ?: 0
        val url = "$ANISKIP_BASE_URL/$malId/$epInt" +
            "?types[]=op&types[]=ed&types[]=recap&types[]=mixed-op&types[]=mixed-ed" +
            "&episodeLength=$lengthParam"

        runCatching {
            client.newCall(GET(url)).execute().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body.string()
                val parsed = json.decodeFromString<AniSkipResponse>(body)
                if (!parsed.found) return@withContext emptyList()
                parsed.results.mapNotNull { result ->
                    val start = result.interval.startTime
                    val end = result.interval.endTime
                    if (end <= start) return@mapNotNull null
                    AniSkipInterval(
                        skipType = result.skipType,
                        startTimeSec = start,
                        endTimeSec = end,
                    )
                }.sortedBy { it.startTimeSec }
            }
        }.getOrElse { err ->
            logcat(LogPriority.WARN, err) { "AniSkip lookup failed for malId=$malId ep=$epInt" }
            emptyList()
        }
    }

    fun parseEpisodeNumber(subtitle: String): Float {
        val match = EPISODE_REGEX.find(subtitle) ?: return -1f
        return match.groupValues.getOrNull(1)?.toFloatOrNull() ?: -1f
    }

    private fun resolveMalId(client: okhttp3.OkHttpClient, title: String): Int? {
        val payload = json.encodeToString(
            AniListQuery.serializer(),
            AniListQuery(
                query = "query(\$search:String){Media(search:\$search,type:ANIME){idMal}}",
                variables = AniListVariables(search = title),
            ),
        )
        val request = Request.Builder()
            .url(ANILIST_ENDPOINT)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val parsed = json.decodeFromString<AniListResponse>(response.body.string())
                parsed.data?.media?.idMal
            }
        }.getOrElse { err ->
            logcat(LogPriority.WARN, err) { "AniList MAL ID lookup failed for '$title'" }
            null
        }
    }

    private fun normalizeTitle(raw: String): String {
        return raw
            .replace(Regex("""\s*\(\d{4}\)\s*"""), " ")
            .replace(Regex("""\s*\[(sub|dub|tv|uncensored|bluray)\]\s*""", RegexOption.IGNORE_CASE), " ")
            .trim()
    }

    @Serializable
    private data class AniListQuery(
        val query: String,
        val variables: AniListVariables,
    )

    @Serializable
    private data class AniListVariables(
        val search: String,
    )

    @Serializable
    private data class AniListResponse(
        val data: AniListData? = null,
    )

    @Serializable
    private data class AniListData(
        @SerialName("Media") val media: AniListMedia? = null,
    )

    @Serializable
    private data class AniListMedia(
        val idMal: Int? = null,
    )

    @Serializable
    private data class AniSkipResponse(
        val found: Boolean = false,
        val results: List<AniSkipResult> = emptyList(),
    )

    @Serializable
    private data class AniSkipResult(
        val interval: AniSkipRange,
        val skipType: String,
    )

    @Serializable
    private data class AniSkipRange(
        val startTime: Double,
        val endTime: Double,
    )
}
