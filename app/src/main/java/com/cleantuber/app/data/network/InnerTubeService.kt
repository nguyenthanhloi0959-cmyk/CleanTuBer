package com.cleantuber.app.data.network

import android.util.Log
import android.os.Build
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

    /** Tries player API clients directly as a playback fallback when NewPipe gets UNPLAYABLE. */
    suspend fun playerJson(videoId: String): JSONObject = withContext(Dispatchers.IO) {
        require(videoId.isNotBlank()) { "Thiếu mã video YouTube." }
        data class PlayerClient(val name: String, val version: String, val headerId: String)
        val clients = listOf(
            PlayerClient("VISIONOS", "1.04", "101"),
            PlayerClient("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0", "85"),
            PlayerClient("WEB_EMBEDDED_PLAYER", INNERTUBE_WEB_CLIENT_VERSION, "56"),
            PlayerClient("IOS", "20.10.4", "5"),
            PlayerClient("ANDROID", INNERTUBE_ANDROID_CLIENT_VERSION, "3"),
            PlayerClient("WEB", INNERTUBE_WEB_CLIENT_VERSION, "1")
        )
        val visionOsVisitorData = fetchVisionOsVisitorData()
        var last: Exception? = null
        for (client in clients) {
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
                        "ANDROID" -> {
                            put("androidSdkVersion", Build.VERSION.SDK_INT)
                            put("osName", "Android")
                            Build.VERSION.RELEASE.takeIf(String::isNotBlank)?.let { put("osVersion", it) }
                            Build.MANUFACTURER.takeIf(String::isNotBlank)?.let { put("deviceMake", it) }
                            Build.MODEL.takeIf(String::isNotBlank)?.let { put("deviceModel", it) }
                        }
                    }
                })
                if (client.name == "WEB_EMBEDDED_PLAYER" || client.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER") {
                    context.put("thirdParty", JSONObject().put("embedUrl", "https://www.youtube.com/embed/$videoId"))
                }
                put("context", context)
            }.toString()
            val clientUserAgent = when (client.name) {
                "VISIONOS" -> "com.google.visionos.youtube/${client.version}(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
                "ANDROID" -> "com.google.android.youtube/${client.version} (Linux; U; Android ${Build.VERSION.RELEASE}; vi_VN; ${Build.MODEL} Build/${Build.ID})"
                "IOS" -> "com.google.ios.youtube/${client.version} (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
                else -> DownloaderImpl.USER_AGENT
            }
            DownloaderImpl.registerPlayerClientUserAgent(client.name, clientUserAgent)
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
                    if (client.name.startsWith("WEB") && authManager.hasValidSession()) {
                        authManager.buildInnerTubeAuthHeaders().forEach { (key, value) -> header(key, value) }
                    } else if (client.name.startsWith("WEB")) {
                        header("Origin", AuthManager.YOUTUBE_ORIGIN).header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/")
                    }
                }
                .build()
            try {
                // Bound each client attempt so unavailable/restricted videos do not leave the
                // player spinner waiting on several sequential player API requests.
                downloader.okHttpClient.newBuilder().callTimeout(5, TimeUnit.SECONDS).build()
                    .newCall(request).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    Log.d("CleanTuberPlayer", "player fallback videoId=$videoId client=${client.name} status=${response.code}")
                    if (!response.isSuccessful) {
                        last = IllegalStateException("YouTube player HTTP ${response.code}")
                    } else {
                        val json = JSONObject(responseBody)
                        val streamingData = json.optJSONObject("streamingData")
                        val hasDirectVideoUrl = listOf("formats", "adaptiveFormats").any { key ->
                            val candidates = streamingData?.optJSONArray(key)
                            var found = false
                            if (candidates != null) {
                                for (index in 0 until candidates.length()) {
                                    val item = candidates.optJSONObject(index) ?: continue
                                    if (item.optString("mimeType").startsWith("video/") && item.optString("url").startsWith("http")) {
                                        found = true
                                        break
                                    }
                                }
                            }
                            found
                        }
                        val hasHlsManifest = streamingData?.optString("hlsManifestUrl")?.startsWith("http") == true
                        val hasDashManifest = streamingData?.optString("dashManifestUrl")?.startsWith("http") == true
                        if (json.optJSONObject("playabilityStatus")?.optString("status") == "OK" &&
                            (hasDirectVideoUrl || hasHlsManifest || hasDashManifest)
                        ) {
                            return@withContext json
                        }
                        last = IllegalStateException("Client ${client.name} không trả về luồng phát khả dụng.")
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                last = error
            }
        }
        throw last ?: IllegalStateException("Không lấy được luồng phát từ YouTube.")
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
            downloader.okHttpClient.newBuilder().callTimeout(4, TimeUnit.SECONDS).build()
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
        private const val INNERTUBE_WEB_CLIENT_VERSION = "2.20250101.00.00"
        private const val INNERTUBE_ANDROID_CLIENT_VERSION = "20.10.38"
        private const val BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        private const val SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    @Volatile
    private var cachedVisionOsVisitorData: String? = null
}
