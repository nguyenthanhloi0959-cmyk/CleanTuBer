package com.cleantuber.app.data.network

import android.util.Log
import android.os.Build
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.data.auth.AuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.json.JSONArray

/**
 * Direct InnerTube API client for authenticated endpoints such as FEwhat_to_watch,
 * FEsubscriptions, FEhistory, and continuation pagination.
 */
class InnerTubeService(
    private val authManager: AuthManager,
    private val downloader: DownloaderImpl
) {

    data class DebugBrowseResult(
        val statusCode: Int,
        val sentOrigin: String?,
        val sentAuthUser: String?,
        val sentAuthorizationPrefix: String?,
        val hasCookie: Boolean,
        val responsePreview: String
    )

    /**
     * Calls youtubei/v1/browse and returns the parsed JSONObject (or throws on HTTP/network error).
     */
    suspend fun browseJson(
        browseId: String,
        continuation: String? = null,
        params: String? = null,
        clientOrder: List<String> = listOf("WEB", "ANDROID")
    ): JSONObject = withContext(Dispatchers.IO) {
        data class ClientProfile(val name: String, val version: String, val headerId: String)
        val allProfiles = listOf(
            ClientProfile("WEB", INNERTUBE_WEB_CLIENT_VERSION, "1"),
            ClientProfile("ANDROID", INNERTUBE_ANDROID_CLIENT_VERSION, "3")
        )
        val profiles = clientOrder.mapNotNull { name -> allProfiles.firstOrNull { it.name == name.uppercase() } }
            .distinctBy { it.name }.ifEmpty { allProfiles }
        var lastRequestError: Exception? = null

        for ((profileIndex, profile) in profiles.withIndex()) {
            val payload = JSONObject().apply {
                put("context", JSONObject().apply {
                    put("client", JSONObject().apply {
                        put("clientName", profile.name)
                        put("clientVersion", profile.version)
                        put("hl", "vi")
                        put("gl", "VN")
                        if (profile.name == "ANDROID") {
                            put("androidSdkVersion", Build.VERSION.SDK_INT)
                            put("osName", "Android")
                            Build.VERSION.RELEASE.takeIf(String::isNotBlank)?.let { put("osVersion", it) }
                            Build.MANUFACTURER.takeIf(String::isNotBlank)?.let { put("deviceMake", it) }
                            Build.MODEL.takeIf(String::isNotBlank)?.let { put("deviceModel", it) }
                        }
                    })
                })
                if (!continuation.isNullOrBlank()) {
                    put("continuation", continuation)
                } else {
                    put("browseId", browseId)
                    params?.takeIf(String::isNotBlank)?.let { put("params", it) }
                }
            }.toString()

            val requestBuilder = Request.Builder()
                .url(BROWSE_URL)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header(
                    "User-Agent",
                    if (profile.name == "ANDROID") {
                        "com.google.android.youtube/${profile.version} (Linux; U; Android ${Build.VERSION.RELEASE}; vi_VN; ${Build.MODEL} Build/${Build.ID})"
                    } else DownloaderImpl.USER_AGENT
                )
                .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", profile.headerId)
                .header("X-YouTube-Client-Version", profile.version)

            if (authManager.hasValidSession()) {
                authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> requestBuilder.header(key, value) }
            } else {
                requestBuilder.header("Origin", AuthManager.YOUTUBE_ORIGIN)
                requestBuilder.header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/")
            }

            val okRequest = requestBuilder.build()
            Log.d(
                TAG,
                "InnerTube browse($browseId, client=${profile.name}, cont=${!continuation.isNullOrBlank()}, hasParams=${!params.isNullOrBlank()}) | " +
                    "Origin=${okRequest.header("Origin")} | X-Goog-AuthUser=${okRequest.header("X-Goog-AuthUser")} | " +
                    "Cookie=${!okRequest.header("Cookie").isNullOrBlank()}"
            )

            val response = try {
                downloader.okHttpClient.newCall(okRequest).execute()
            } catch (error: IOException) {
                lastRequestError = error
                Log.w("CleanTuberChannel", "browseId=$browseId client=${profile.name} network error=${error.message}")
                if (profileIndex == profiles.lastIndex) throw error
                continue
            }
            response.use {
                val body = it.body?.string().orEmpty()
                Log.d("CleanTuberChannel", "browseId=$browseId client=${profile.name} rawResponseLength=${body.length} status=${it.code}")
                if (it.isSuccessful) return@withContext JSONObject(body)
                lastRequestError = IllegalStateException("InnerTube HTTP ${it.code}: ${body.take(200)}")
            }
        }
        throw lastRequestError ?: IllegalStateException("InnerTube không thể tải nội dung.")
    }

    data class PlayerApiResult(
        val json: JSONObject,
        val clientName: String
    )

    class MadeForKidsException(
        val videoId: String,
        val title: String = ""
    ) : IllegalStateException("Nội dung dành cho trẻ em: $videoId")

    /** Tries player API clients directly as a playback fallback when NewPipe gets UNPLAYABLE. */
    suspend fun playerJson(videoId: String): JSONObject =
        playerJsonWithClient(videoId).json

    /**
     * Multi-client InnerTube /player fallback that skips [excludedClients], logs playabilityStatus
     * and HTTP failures, accepts muxed/adaptive/HLS/DASH manifests, and bounds total latency.
     * Keeps ANDROID_VR #1 for VOD.
     */
    suspend fun playerJsonWithClient(
        videoId: String,
        excludedClients: Set<String> = emptySet()
    ): PlayerApiResult = playerJsonWithClientInternal(
        videoId = videoId,
        excludedClients = excludedClients,
        requireDashManifest = false
    )

    /**
     * Dedicated live DASH (.mpd) probe:
     * - ONLY stops and succeeds when streamingData.dashManifestUrl is non-blank (dash=true).
     * - Clients returning status=OK with hls=true/dash=false (e.g. VISIONOS/IOS) are skipped
     *   after keeping their HLS url as a fallback, so we continue probing for a real DASH .mpd.
     * - Uses a web-first client order (pushes VISIONOS/IOS to the end).
     * - Attaches web auth headers (Cookie/SAPISIDHASH) ONLY to web clients (WEB, MWEB,
     *   WEB_EMBEDDED_PLAYER, TVHTML5_SIMPLY_EMBEDDED_PLAYER) when logged in; NEVER to
     *   ANDROID_VR / VISIONOS / IOS.
     */
    suspend fun probeLiveDashManifest(
        videoId: String,
        excludedClients: Set<String> = emptySet()
    ): PlayerApiResult = playerJsonWithClientInternal(
        videoId = videoId,
        excludedClients = excludedClients,
        requireDashManifest = true
    )

    data class LiveHeadInfo(
        val headSeq: Long,
        val headTimeMs: Long,
        val serverNowMs: Long
    )

    /**
     * Dedicated live adaptive-format extraction:
     * Queries IOS -> ANDROID -> VISIONOS (never touching VOD client order) to obtain
     * full-resolution live adaptiveFormats (up to 1440p60 / 2160p60) that accept `&sq=<N>`.
     * VISIONOS is placed last because YouTube enforces poToken 403s on VISIONOS first.
     */
    suspend fun probeLiveAdaptiveFormats(
        videoId: String,
        excludedClients: Set<String> = emptySet()
    ): PlayerApiResult = playerJsonWithClientInternal(
        videoId = videoId,
        excludedClients = excludedClients,
        requireDashManifest = false,
        liveAdaptiveOrder = true
    )

    /**
     * Fetches a tiny 1-byte Range request on a live adaptiveFormat URL to read `X-Head-Seqnum`,
     * `X-Head-Time-Millis`, and server `Date`. Optionally verifies an actual `&sq=` segment
     * so clients that pass `Range: 0-0` but 403 on `&sq=` are rejected immediately.
     */
    suspend fun probeLiveHeadInfo(
        url: String,
        clientName: String,
        videoUrlToVerify: String? = null
    ): LiveHeadInfo? = withContext(Dispatchers.IO) {
        val cleanClient = clientName.trim().uppercase()
            .removePrefix("INNERTUBE:")
            .removePrefix("IT:")
        val userAgent = DownloaderImpl.getPlayerUserAgent(cleanClient) ?: when (cleanClient) {
            "VISIONOS" -> "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
            "IOS" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
            "ANDROID" -> "com.google.android.youtube/$INNERTUBE_ANDROID_CLIENT_VERSION (Linux; U; Android ${Build.VERSION.RELEASE}; vi_VN; ${Build.MODEL} Build/${Build.ID})"
            else -> DownloaderImpl.USER_AGENT
        }
        val probeClient = downloader.okHttpClient.newBuilder()
            .callTimeout(3_500L, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Range", "bytes=0-0")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        runCatching {
            val info = probeClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG_PLAYER, "LIVE_HEAD_PROBE HTTP=${response.code} client=$cleanClient")
                    return@use null
                }
                val headSeq = response.header("X-Head-Seqnum")?.toLongOrNull() ?: return@use null
                val headTimeMs = response.header("X-Head-Time-Millis")?.toLongOrNull()
                    ?: response.header("X-Head-Time-Sec")?.toLongOrNull()?.times(1_000L)
                    ?: 0L
                val serverNowMs = response.headers.getDate("Date")?.time ?: System.currentTimeMillis()
                LiveHeadInfo(headSeq = headSeq, headTimeMs = headTimeMs, serverNowMs = serverNowMs)
            } ?: return@runCatching null

            // Verify real `&sq=` segment access on audio & video (tiny Range header to save bandwidth).
            val testSeq = (info.headSeq - 2L).coerceAtLeast(0L)
            val urlsToCheck = buildList {
                add("audio" to url)
                if (!videoUrlToVerify.isNullOrBlank()) add("video" to videoUrlToVerify)
            }
            for ((kind, baseUrl) in urlsToCheck) {
                val sep = if (baseUrl.contains("?")) "&" else "?"
                val segReq = Request.Builder()
                    .url("$baseUrl${sep}sq=$testSeq")
                    .header("User-Agent", userAgent)
                    .header("Range", "bytes=0-0")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build()
                val segOk = probeClient.newCall(segReq).execute().use { segResp ->
                    if (!segResp.isSuccessful) {
                        Log.w(TAG_PLAYER, "LIVE_HEAD_PROBE sq_verify FAIL kind=$kind sq=$testSeq HTTP=${segResp.code} client=$cleanClient")
                        false
                    } else {
                        true
                    }
                }
                if (!segOk) return@runCatching null
            }

            Log.d(
                TAG_PLAYER,
                "LIVE_HEAD_PROBE OK client=$cleanClient headSeq=${info.headSeq} verifiedSq=$testSeq " +
                    "headTimeMs=${info.headTimeMs} serverNowMs=${info.serverNowMs}"
            )
            info
        }.onFailure { err ->
            Log.w(TAG_PLAYER, "LIVE_HEAD_PROBE ERR client=$cleanClient: ${err.message}")
        }.getOrNull()
    }

    /**
     * Fetches a fresh `/youtubei/v1/player` response and extracts `itag -> url` map from
     * `formats` + `adaptiveFormats` (trying [preferredClient] first so container/codec stay
     * identical, then rotating through compatible clients).
     * Intended for seamless inline HTTP 403 `ei` refresh inside `YouTubeOkHttpDataSource`.
     */
    fun refreshItagUrlsBlocking(
        videoId: String,
        preferredClient: String?,
        isLive: Boolean
    ): Pair<String, Map<Int, String>>? {
        if (videoId.isBlank()) return null
        val cleanPreferred = preferredClient?.trim()?.uppercase()
            ?.removePrefix("INNERTUBE:")
            ?.removePrefix("IT:")
            ?.removePrefix("NEWPIPE:")
            ?.takeIf { it.isNotBlank() && it != "UNKNOWN" && it != "NEWPIPE" }

        val candidateClients = buildList {
            if (cleanPreferred != null) add(cleanPreferred)
            if (isLive) {
                add("IOS")
                add("ANDROID")
                add("VISIONOS")
            } else {
                add("ANDROID_VR")
                add("IOS")
                add("ANDROID")
                add("VISIONOS")
            }
        }.distinct()

        for (clientName in candidateClients) {
            val result = runCatching {
                kotlinx.coroutines.runBlocking(Dispatchers.IO) {
                    playerJsonWithClientInternal(
                        videoId = videoId,
                        excludedClients = emptySet(),
                        requireDashManifest = false,
                        liveAdaptiveOrder = isLive,
                        onlyClientName = clientName
                    )
                }
            }.getOrNull() ?: continue

            val streaming = result.json.optJSONObject("streamingData") ?: continue
            val urlMap = HashMap<Int, String>()
            for (arrayKey in listOf("formats", "adaptiveFormats")) {
                val arr = streaming.optJSONArray(arrayKey) ?: continue
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val itag = obj.optInt("itag", 0)
                    val url = obj.optString("url")
                    if (itag > 0 && (url.startsWith("https://") || url.startsWith("http://"))) {
                        urlMap[itag] = url
                    }
                }
            }
            if (urlMap.isNotEmpty()) {
                return result.clientName to urlMap
            }
        }
        return null
    }

    private suspend fun playerJsonWithClientInternal(
        videoId: String,
        excludedClients: Set<String>,
        requireDashManifest: Boolean,
        liveAdaptiveOrder: Boolean = false,
        onlyClientName: String? = null
    ): PlayerApiResult = withContext(Dispatchers.IO) {
        require(videoId.isNotBlank()) { "Thiếu mã video YouTube." }
        data class PlayerClient(val name: String, val version: String, val headerId: String)
        val allClients = when {
            liveAdaptiveOrder -> listOf(
                PlayerClient("IOS", "20.10.4", "5"),
                PlayerClient("ANDROID", INNERTUBE_ANDROID_CLIENT_VERSION, "3"),
                PlayerClient("VISIONOS", "1.04", "101")
            )
            requireDashManifest -> listOf(
                PlayerClient("IOS", "20.10.4", "5"),
                PlayerClient("ANDROID", INNERTUBE_ANDROID_CLIENT_VERSION, "3"),
                PlayerClient("VISIONOS", "1.04", "101"),
                PlayerClient("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85"),
                PlayerClient("ANDROID_VR", "1.60.19", "28"),
                PlayerClient("WEB_EMBEDDED_PLAYER", INNERTUBE_WEB_CLIENT_VERSION, "56"),
                PlayerClient("MWEB", INNERTUBE_WEB_CLIENT_VERSION, "2"),
                PlayerClient("WEB", INNERTUBE_WEB_CLIENT_VERSION, "1")
            )
            else -> listOf(
                // VOD order unchanged: ANDROID_VR stays #1.
                PlayerClient("ANDROID_VR", "1.60.19", "28"),
                PlayerClient("VISIONOS", "1.04", "101"),
                PlayerClient("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85"),
                PlayerClient("WEB_EMBEDDED_PLAYER", INNERTUBE_WEB_CLIENT_VERSION, "56"),
                PlayerClient("ANDROID", INNERTUBE_ANDROID_CLIENT_VERSION, "3"),
                PlayerClient("MWEB", INNERTUBE_WEB_CLIENT_VERSION, "2"),
                PlayerClient("WEB", INNERTUBE_WEB_CLIENT_VERSION, "1"),
                PlayerClient("IOS", "20.10.4", "5")
            )
        }
        val excludedUpper = excludedClients.map { it.uppercase() }.toSet()
        // Respect namespaced exclusions: NEWPIPE:VISIONOS must NOT block IT:VISIONOS.
        val filteredClients = allClients.filterNot { client ->
            val raw = client.name.uppercase()
            raw in excludedUpper || "IT:$raw" in excludedUpper || "INNERTUBE:$raw" in excludedUpper
        }
        val clients = if (!onlyClientName.isNullOrBlank()) {
            filteredClients.filter { it.name.equals(onlyClientName, ignoreCase = true) }
        } else {
            filteredClients
        }
        if (clients.isEmpty()) {
            throw IllegalStateException("Đã thử tất cả client dự phòng nhưng không lấy được luồng phát.")
        }

        val startedAtNs = System.nanoTime()
        val budgetMs = if (requireDashManifest) LIVE_DASH_PROBE_BUDGET_MS else PLAYER_FALLBACK_BUDGET_MS
        var last: Exception? = null
        var lastPlayabilitySummary = ""
        var bestHlsOnlyResult: PlayerApiResult? = null
        for (client in clients) {
            val elapsedMs = (System.nanoTime() - startedAtNs) / 1_000_000L
            if (elapsedMs >= budgetMs) {
                Log.w(TAG_PLAYER, "player fallback budget exhausted (${elapsedMs}ms, requireDash=$requireDashManifest) for videoId=$videoId")
                break
            }
            val isWebFamilyClient = client.name == "WEB" ||
                client.name == "MWEB" ||
                client.name == "WEB_EMBEDDED_PLAYER" ||
                client.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER"
            val attachWebAuth = isWebFamilyClient && authManager.hasValidSession()
            val visionOsVisitorData = if (client.name == "VISIONOS") fetchVisionOsVisitorData() else null
            val body = JSONObject().apply {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                val context = JSONObject().put("client", JSONObject().apply {
                    put("clientName", client.name)
                    put("clientVersion", client.version)
                    put("hl", "vi")
                    put("gl", "VN")
                    when (client.name) {
                        "ANDROID_VR" -> {
                            put("deviceMake", "Oculus")
                            put("deviceModel", "Quest 3")
                            put("osName", "Android")
                            put("osVersion", "12L")
                            put("androidSdkVersion", 32)
                        }
                        "VISIONOS" -> {
                            put("deviceMake", "Apple")
                            put("deviceModel", "RealityDevice17,1")
                            put("osName", "visionOS")
                            put("osVersion", "26.6.0.23O770")
                            put("platform", "MOBILE")
                            put("clientFormFactor", "UNKNOWN_FORM_FACTOR")
                            put("clientScreen", "WATCH")
                            if (!visionOsVisitorData.isNullOrBlank()) {
                                put("visitorData", visionOsVisitorData)
                            }
                        }
                        "IOS" -> {
                            put("deviceMake", "Apple")
                            put("deviceModel", "iPhone16,2")
                            put("osName", "iOS")
                            put("osVersion", "18.3.2.22D82")
                        }
                        "ANDROID" -> {
                            put("androidSdkVersion", Build.VERSION.SDK_INT)
                            put("osName", "Android")
                            Build.VERSION.RELEASE.takeIf(String::isNotBlank)?.let { put("osVersion", it) }
                            Build.MANUFACTURER.takeIf(String::isNotBlank)?.let { put("deviceMake", it) }
                            Build.MODEL.takeIf(String::isNotBlank)?.let { put("deviceModel", it) }
                        }
                        "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> {
                            put("clientScreen", "EMBED")
                        }
                        "MWEB" -> {
                            put("platform", "MOBILE")
                        }
                    }
                })
                if (client.name == "WEB_EMBEDDED_PLAYER" || client.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER") {
                    context.put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/"))
                }
                put("context", context)
            }.toString()
            val clientUserAgent = when (client.name) {
                "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/${client.version} (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
                "VISIONOS" -> "com.google.visionos.youtube/${client.version}(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
                "ANDROID" -> "com.google.android.youtube/${client.version} (Linux; U; Android ${Build.VERSION.RELEASE}; vi_VN; ${Build.MODEL} Build/${Build.ID})"
                "IOS" -> "com.google.ios.youtube/${client.version} (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
                "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
                "MWEB" -> "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                else -> DownloaderImpl.USER_AGENT
            }
            DownloaderImpl.registerPlayerClientUserAgent(client.name, clientUserAgent, updateLatest = false)
            val request = Request.Builder()
                .url(PLAYER_URL)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .header("User-Agent", clientUserAgent)
                .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
                .header("Content-Type", "application/json")
                .header("X-YouTube-Client-Name", client.headerId)
                .header("X-YouTube-Client-Version", client.version)
                .apply {
                    if (client.name == "VISIONOS") {
                        header("X-Goog-Api-Format-Version", "2")
                        if (!visionOsVisitorData.isNullOrBlank()) {
                            header("X-Goog-Visitor-Id", visionOsVisitorData)
                        }
                    }
                    when {
                        client.name == "MWEB" -> {
                            if (attachWebAuth) {
                                authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) }
                            }
                            header("Origin", "https://m.youtube.com")
                            header("Referer", "https://m.youtube.com/watch?v=$videoId")
                        }
                        client.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> {
                            if (attachWebAuth) {
                                authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) }
                            }
                            header("Origin", AuthManager.YOUTUBE_ORIGIN)
                            header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/embed/$videoId")
                        }
                        client.name.startsWith("WEB") && attachWebAuth -> {
                            authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) }
                        }
                        client.name.startsWith("WEB") -> {
                            header("Origin", AuthManager.YOUTUBE_ORIGIN)
                            header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/")
                        }
                    }
                }
                .build()
            try {
                // Bound each client attempt so unavailable/restricted/Kids videos fail over fast.
                downloader.okHttpClient.newBuilder().callTimeout(PLAYER_CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
                    .newCall(request).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        Log.w(
                            TAG_PLAYER,
                            "player fallback videoId=$videoId client=${client.name} HTTP=${response.code} body=${responseBody.take(180)}"
                        )
                        last = IllegalStateException("YouTube player HTTP ${response.code}")
                    } else {
                        val json = JSONObject(responseBody)
                        if (isMadeForKidsResponse(json)) {
                            val title = json.optJSONObject("videoDetails")?.optString("title").orEmpty()
                            Log.w(
                                TAG_PLAYER,
                                "Made for Kids detected videoId=$videoId client=${client.name}; stopping client retries"
                            )
                            throw MadeForKidsException(videoId, title)
                        }
                        val playability = json.optJSONObject("playabilityStatus")
                        val status = playability?.optString("status").orEmpty()
                        val reason = playability?.optString("reason").orEmpty()
                        val subreason = playability
                            ?.optJSONObject("errorScreen")
                            ?.optJSONObject("playerErrorMessageRenderer")
                            ?.optJSONObject("subreason")
                            ?.let { sub ->
                                sub.optString("simpleText").ifBlank {
                                    sub.optJSONArray("runs")?.let { runs ->
                                        (0 until runs.length()).joinToString("") { idx ->
                                            runs.optJSONObject(idx)?.optString("text").orEmpty()
                                        }
                                    }.orEmpty()
                                }
                            }.orEmpty()

                        val streamingData = json.optJSONObject("streamingData")
                        val formats = streamingData?.optJSONArray("formats")
                        val adaptive = streamingData?.optJSONArray("adaptiveFormats")
                        var hasMuxedUrl = false
                        if (formats != null) {
                            for (index in 0 until formats.length()) {
                                val item = formats.optJSONObject(index) ?: continue
                                if (item.optString("mimeType").startsWith("video/") &&
                                    item.optString("url").startsWith("http")
                                ) {
                                    hasMuxedUrl = true
                                    break
                                }
                            }
                        }
                        var hasAdaptiveVideoUrl = false
                        var hasAdaptiveAudioUrl = false
                        var discreteVideoCount = 0
                        var maxDiscreteW = 0
                        var maxDiscreteH = 0
                        var maxDiscreteFps = 0
                        if (adaptive != null) {
                            for (index in 0 until adaptive.length()) {
                                val item = adaptive.optJSONObject(index) ?: continue
                                val mime = item.optString("mimeType")
                                val hasHttpUrl = item.optString("url").startsWith("http")
                                if (!hasHttpUrl) continue
                                if (mime.startsWith("video/")) {
                                    hasAdaptiveVideoUrl = true
                                    discreteVideoCount++
                                    val w = item.optInt("width", 0)
                                    val h = item.optInt("height", 0)
                                    val f = item.optInt("fps", 0)
                                    if (h > maxDiscreteH || (h == maxDiscreteH && f > maxDiscreteFps)) {
                                        maxDiscreteW = w
                                        maxDiscreteH = h
                                        maxDiscreteFps = f
                                    }
                                }
                                if (mime.startsWith("audio/")) hasAdaptiveAudioUrl = true
                            }
                        }
                        val hasHlsManifest = streamingData?.optString("hlsManifestUrl")?.startsWith("http") == true
                        val hasDashManifest = streamingData?.optString("dashManifestUrl")?.startsWith("http") == true
                        val isPlayable = hasMuxedUrl ||
                            (hasAdaptiveVideoUrl && hasAdaptiveAudioUrl) ||
                            hasHlsManifest ||
                            hasDashManifest

                        if (requireDashManifest && BuildConfig.DEBUG) {
                            val maxDesc = if (maxDiscreteH > 0) "${maxDiscreteW}x${maxDiscreteH}@${maxDiscreteFps}" else "-"
                            Log.d(
                                TAG_PLAYER,
                                "LIVE_DASH_PROBE videoId=$videoId client=${client.name} auth=$attachWebAuth " +
                                    "status=$status dash=$hasDashManifest hls=$hasHlsManifest " +
                                    "discrete=$discreteVideoCount maxDiscrete=$maxDesc"
                            )
                        }

                        val summary = "status=$status reason=${reason.ifBlank { "-" }} subreason=${subreason.ifBlank { "-" }} " +
                            "muxed=$hasMuxedUrl adaptiveV=$hasAdaptiveVideoUrl adaptiveA=$hasAdaptiveAudioUrl " +
                            "hls=$hasHlsManifest dash=$hasDashManifest"
                        if (status == "OK" && isPlayable) {
                            if (liveAdaptiveOrder && !(hasAdaptiveVideoUrl && hasAdaptiveAudioUrl)) {
                                last = IllegalStateException("Client ${client.name} returned OK without live adaptiveFormats.")
                            } else if (requireDashManifest && !hasDashManifest) {
                                // Keep first valid HLS-only result as backup and keep probing for real DASH .mpd!
                                if (hasHlsManifest && bestHlsOnlyResult == null) {
                                    bestHlsOnlyResult = PlayerApiResult(json, client.name)
                                }
                                last = IllegalStateException("Client ${client.name} returned OK without dashManifestUrl.")
                            } else {
                                Log.d(TAG_PLAYER, "player fallback SUCCESS videoId=$videoId client=${client.name} auth=$attachWebAuth $summary")
                                return@withContext PlayerApiResult(json, client.name)
                            }
                        } else {
                            lastPlayabilitySummary = "$status ${reason.ifBlank { subreason }}".trim()
                            Log.w(TAG_PLAYER, "player fallback REJECTED videoId=$videoId client=${client.name} HTTP=${response.code} $summary")
                            last = IllegalStateException(
                                "Client ${client.name} ($lastPlayabilitySummary) không trả về luồng phát khả dụng."
                            )
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException || error is MadeForKidsException) throw error
                if (requireDashManifest && BuildConfig.DEBUG) {
                    Log.w(
                        TAG_PLAYER,
                        "LIVE_DASH_PROBE videoId=$videoId client=${client.name} auth=$attachWebAuth " +
                            "status=ERROR dash=false hls=false discrete=0 maxDiscrete=- err=${error.javaClass.simpleName}: ${error.message}"
                    )
                }
                Log.w(TAG_PLAYER, "player fallback ERROR videoId=$videoId client=${client.name} err=${error.javaClass.simpleName}: ${error.message}")
                last = error
            }
        }
        if (requireDashManifest && bestHlsOnlyResult != null) {
            Log.w(TAG_PLAYER, "LIVE_DASH_PROBE finished without DASH for videoId=$videoId; returning HLS fallback client=${bestHlsOnlyResult!!.clientName}")
            return@withContext bestHlsOnlyResult!!
        }
        throw last ?: IllegalStateException(
            if (lastPlayabilitySummary.isNotBlank()) "Không lấy được luồng phát ($lastPlayabilitySummary)."
            else "Không lấy được luồng phát từ YouTube."
        )
    }

    private fun fetchVisionOsVisitorData(): String? {
        cachedVisionOsVisitorData?.let { return it }
        val payload = JSONObject().put(
            "context",
            JSONObject().put("client", JSONObject().apply {
                put("clientName", "VISIONOS")
                put("clientVersion", "1.04")
                put("hl", "vi")
                put("gl", "VN")
                put("deviceMake", "Apple")
                put("deviceModel", "RealityDevice17,1")
                put("osName", "visionOS")
                put("osVersion", "26.6.0.23O770")
                put("platform", "MOBILE")
            })
        ).toString()
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header(
                "User-Agent",
                "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
            )
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "101")
            .header("X-YouTube-Client-Version", "1.04")
            .header("X-Goog-Api-Format-Version", "2")
            .build()
        return runCatching {
            downloader.okHttpClient.newBuilder().callTimeout(2_500L, TimeUnit.MILLISECONDS).build()
                .newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val visitor = JSONObject(response.body?.string().orEmpty())
                        .optJSONObject("responseContext")
                        ?.optString("visitorData")
                        ?.takeIf(String::isNotBlank)
                    if (visitor != null) cachedVisionOsVisitorData = visitor
                    visitor
                }
        }.getOrNull()
    }

    /** Loads related-video renderers without relying on translated extractor summaries. */
    suspend fun nextJson(videoId: String): JSONObject = withContext(Dispatchers.IO) {
        require(videoId.isNotBlank()) { "Thiếu mã video YouTube." }
        val payload = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().put("client", JSONObject().apply {
                put("clientName", "WEB")
                put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                put("hl", "vi")
                put("gl", "VN")
            }))
        }.toString()
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/next?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)
            .apply {
                if (authManager.hasValidSession()) authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) }
                else header("Origin", AuthManager.YOUTUBE_ORIGIN).header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/")
            }
            .build()
        // Related metadata is supplementary; keep it from holding up playback for long.
        downloader.okHttpClient.newBuilder().callTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
            .newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw IllegalStateException("YouTube next HTTP ${response.code}")
                JSONObject(body)
            }
    }

    /** Fetches the public Atom feed for a channel as a resilient fallback for channel uploads. */
    suspend fun fetchChannelRss(channelId: String): String = withContext(Dispatchers.IO) {
        require(channelId.startsWith("UC")) { "Mã kênh YouTube không hợp lệ." }
        val request = Request.Builder()
            .url("https://www.youtube.com/feeds/videos.xml?channel_id=$channelId")
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Accept", "application/atom+xml, application/xml, text/xml")
            .get()
            .build()
        downloader.okHttpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            Log.d("CleanTuberChannel", "channelId=$channelId source=RSS rawResponseLength=${body.length} status=${response.code}")
            if (!response.isSuccessful) throw IllegalStateException("YouTube RSS HTTP ${response.code}")
            body
        }
    }

    /** Searches YouTube results with the authenticated session. */
    suspend fun searchJson(
        query: String,
        continuation: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        require(authManager.hasValidSession()) { "Cần đăng nhập CleanTuber để đồng bộ tìm kiếm." }

        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                    put("hl", "vi")
                    put("gl", "VN")
                })
            })
            if (continuation.isNullOrBlank()) {
                put("query", query)
            } else {
                put("continuation", continuation)
            }
        }.toString()

        val requestBuilder = Request.Builder()
            .url(SEARCH_URL)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)

        authManager.buildInnerTubeAuthHeaders().forEach { (key, value) ->
            requestBuilder.header(key, value)
        }

        downloader.okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("YouTube Search HTTP ${response.code}")
            }
            JSONObject(body)
        }
    }

    suspend fun setChannelSubscription(channelId: String, subscribed: Boolean) = withContext(Dispatchers.IO) {
        require(authManager.hasValidSession()) { "Đăng nhập CleanTuber để đồng bộ đăng ký kênh." }
        val action = if (subscribed) "subscribe" else "unsubscribe"
        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                    put("hl", "vi")
                    put("gl", "VN")
                })
            })
            put("channelIds", JSONArray().put(channelId))
        }.toString()
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/subscription/$action?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)
            .apply { authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) } }
            .build()
        downloader.okHttpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("YouTube đăng ký kênh HTTP ${response.code}: ${body.take(160)}")
            if (runCatching { JSONObject(body).has("error") }.getOrDefault(false)) {
                throw IllegalStateException("YouTube từ chối cập nhật đăng ký kênh.")
            }
        }
    }

    /** Returns a display name from the authenticated account menu when YouTube exposes it. */
    suspend fun getAccountDisplayName(): String? = withContext(Dispatchers.IO) {
        if (!authManager.hasValidSession()) return@withContext null
        val payload = JSONObject().put("context", JSONObject().put("client", JSONObject().apply {
            put("clientName", "WEB")
            put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
            put("hl", "vi")
            put("gl", "VN")
        })).toString()
        val request = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)
            .apply { authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) } }
            .build()
        downloader.okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@withContext null
            val root = JSONObject(response.body?.string().orEmpty())
            fun extractText(value: Any?): String? = when (value) {
                is String -> value.takeIf { it.isNotBlank() }
                is JSONObject -> {
                    value.optString("simpleText").takeIf { it.isNotBlank() }
                        ?: value.optJSONArray("runs")?.let { runs ->
                            buildString {
                                for (index in 0 until runs.length()) {
                                    append(extractText(runs.optJSONObject(index)?.opt("text")).orEmpty())
                                }
                            }.takeIf { it.isNotBlank() }
                        }
                        ?: value.optString("text").takeIf { it.isNotBlank() }
                }
                is JSONArray -> (0 until value.length()).asSequence().mapNotNull { extractText(value.opt(it)) }.firstOrNull()
                else -> null
            }
            fun findField(value: Any?, field: String): String? = when (value) {
                is JSONObject -> {
                    extractText(value.opt(field))
                        ?: value.keys().asSequence().mapNotNull { findField(value.opt(it), field) }.firstOrNull()
                }
                is JSONArray -> (0 until value.length()).asSequence().mapNotNull { findField(value.opt(it), field) }.firstOrNull()
                else -> null
            }
            val accountName = findField(root, "accountName") ?: findField(root, "name")
            val email = findField(root, "email")?.substringBefore('@')
            (accountName?.takeIf { it != "YouTube" } ?: email)?.trim()?.take(40)?.takeIf { it.isNotBlank() }
        }
    }

    /**
     * Debug helper returning header & response preview for Stage 1/3 diagnostics.
     */
    suspend fun browse(browseId: String): DebugBrowseResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                    put("hl", "vi")
                    put("gl", "VN")
                })
            })
            put("browseId", browseId)
        }.toString()

        val authHeaders = authManager.buildInnerTubeAuthHeaders()
        val requestBuilder = Request.Builder()
            .url(BROWSE_URL)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)

        authHeaders.forEach { (key, value) ->
            requestBuilder.header(key, value)
        }

        val okRequest = requestBuilder.build()
        val origin = okRequest.header("Origin")
        val authUser = okRequest.header("X-Goog-AuthUser")
        val authPrefix = okRequest.header("Authorization")?.take(32)
        val hasCookie = !okRequest.header("Cookie").isNullOrBlank()

        downloader.okHttpClient.newCall(okRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            DebugBrowseResult(
                statusCode = response.code,
                sentOrigin = origin,
                sentAuthUser = authUser,
                sentAuthorizationPrefix = authPrefix,
                hasCookie = hasCookie,
                responsePreview = body.take(400)
            )
        }
    }

    companion object {
        private const val TAG = "CleanTuberInnerTube"
        private const val TAG_PLAYER = "CleanTuberPlayer"
        private const val PLAYER_CLIENT_TIMEOUT_MS = 3_000L
        private const val PLAYER_FALLBACK_BUDGET_MS = 7_500L
        private const val LIVE_DASH_PROBE_BUDGET_MS = 12_000L
        private const val INNERTUBE_WEB_CLIENT_VERSION = "2.20250101.00.00"
        private const val INNERTUBE_ANDROID_CLIENT_VERSION = "20.10.38"
        private const val BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        private const val SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Checks explicit YouTube Made-for-Kids flags (never isFamilySafe):
         * - isMadeForKids / madeForKids booleans
         * - playabilityStatus.miniplayer.miniplayerRenderer (PLAYBACK_MODE_PAUSED_ONLY +
         *   help article answer=9632097 or kids notice text)
         */
        fun isMadeForKidsResponse(root: JSONObject): Boolean {
            fun hasFlag(obj: JSONObject?): Boolean {
                if (obj == null) return false
                return obj.optBoolean("isMadeForKids", false) || obj.optBoolean("madeForKids", false)
            }
            val miniplayer = root.optJSONObject("playabilityStatus")
                ?.optJSONObject("miniplayer")
                ?.optJSONObject("miniplayerRenderer")
            val miniplayerIsKids = if (miniplayer != null) {
                val raw = miniplayer.toString()
                raw.contains("answer=9632097", ignoreCase = true) ||
                    raw.contains("dành cho trẻ em", ignoreCase = true) ||
                    raw.contains("made for kids", ignoreCase = true)
            } else {
                false
            }
            return miniplayerIsKids ||
                hasFlag(root) ||
                hasFlag(root.optJSONObject("videoDetails")) ||
                hasFlag(root.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")) ||
                hasFlag(root.optJSONObject("playabilityStatus")) ||
                hasFlag(root.optJSONObject("playerConfig"))
        }
    }

    @Volatile
    private var cachedVisionOsVisitorData: String? = null
}
