package com.cleantuber.app.data.network

import android.util.Log
import com.cleantuber.app.data.auth.AuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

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
        continuation: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                    put("hl", "vi")
                    put("gl", "VN")
                })
            })
            if (!continuation.isNullOrBlank()) {
                put("continuation", continuation)
            } else {
                put("browseId", browseId)
            }
        }.toString()

        val requestBuilder = Request.Builder()
            .url(BROWSE_URL)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)

        if (authManager.hasValidSession()) {
            authManager.buildInnerTubeAuthHeaders().forEach { (key, value) ->
                requestBuilder.header(key, value)
            }
        } else {
            requestBuilder.header("Origin", AuthManager.YOUTUBE_ORIGIN)
            requestBuilder.header("Referer", "${AuthManager.YOUTUBE_ORIGIN}/")
        }

        val okRequest = requestBuilder.build()
        Log.d(
            TAG,
            "InnerTube browse($browseId, cont=${continuation != null}) | " +
                "Origin=${okRequest.header("Origin")} | " +
                "X-Goog-AuthUser=${okRequest.header("X-Goog-AuthUser")} | " +
                "Authorization=${okRequest.header("Authorization")?.take(32)}... | " +
                "Cookie=${!okRequest.header("Cookie").isNullOrBlank()}"
        )

        downloader.okHttpClient.newCall(okRequest).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("InnerTube HTTP ${response.code}: ${body.take(200)}")
            }
            JSONObject(body)
        }
    }

    /**
     * Searches with the authenticated YouTube session. This lets YouTube apply the
     * account's search-history settings while the app still keeps its own local history.
     */
    suspend fun searchJson(
        query: String,
        continuation: String? = null
    ): JSONObject = withContext(Dispatchers.IO) {
        require(authManager.hasValidSession()) { "Cần đăng nhập YouTube để đồng bộ tìm kiếm." }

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
        private const val BROWSE_URL = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
        private const val SEARCH_URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
