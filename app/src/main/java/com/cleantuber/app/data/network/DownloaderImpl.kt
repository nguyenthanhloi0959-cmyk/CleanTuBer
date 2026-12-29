package com.cleantuber.app.data.network

import android.net.Uri
import android.util.Log
import com.cleantuber.app.BuildConfig
import com.cleantuber.app.data.auth.AuthManager
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Custom NewPipeExtractor Downloader backed by OkHttp3.
 * Injects authenticated YouTube Cookies and SAPISIDHASH headers for InnerTube & YouTube requests.
 */
class DownloaderImpl private constructor(
    private val authManager: AuthManager
) : Downloader() {

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .dispatcher(
            Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            }
        )
        .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
        .readTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    @Throws(IOException::class, ReCaptchaException::class)
    override fun execute(request: Request): Response {
        val httpMethod = request.httpMethod()
        val url = request.url()
        val headers = request.headers()
        val dataToSend = request.dataToSend()

        val requestBody = when {
            dataToSend != null -> dataToSend.toRequestBody(null)
            httpMethod.equals("POST", ignoreCase = true) ||
                httpMethod.equals("PUT", ignoreCase = true) -> ByteArray(0).toRequestBody(null)
            else -> null
        }

        val builder = okhttp3.Request.Builder()
            .method(httpMethod, requestBody)
            .url(url)
            .header("User-Agent", USER_AGENT)

        // Apply headers provided by NewPipeExtractor
        headers.forEach { (headerName, headerValues) ->
            if (headerValues.size > 1) {
                builder.removeHeader(headerName)
                headerValues.forEach { value -> builder.addHeader(headerName, value) }
            } else if (headerValues.size == 1) {
                builder.header(headerName, headerValues[0])
            }
        }
        // Keep NewPipe's follow-up/related requests aligned with the app's vi-VN
        // InnerTube context so YouTube does not substitute translated English titles.
        builder.header("Accept-Language", "vi-VN,vi;q=0.9,en;q=0.6")

        // Only inject WEB YouTube auth headers when the request is not a non-WEB InnerTube client
        // (e.g., NewPipeExtractor's VISIONOS/ANDROID/IOS/TV player requests may omit
        // X-YouTube-Client-Name and only set context.client.clientName in the JSON body).
        val clientNameHeader = headers["X-YouTube-Client-Name"]?.firstOrNull()
        val bodyClientName = if (url.contains("youtubei/v1/") && dataToSend != null) {
            runCatching {
                JSONObject(String(dataToSend, Charsets.UTF_8))
                    .optJSONObject("context")
                    ?.optJSONObject("client")
                    ?.optString("clientName")
                    ?.uppercase()
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
        } else null
        val isNonWebInnerTubeClient =
            (clientNameHeader != null && clientNameHeader != "1") ||
                (bodyClientName != null && bodyClientName != "WEB")
        if (shouldAttachYouTubeAuth(url) && !isNonWebInnerTubeClient && authManager.hasValidSession()) {
            authManager.buildInnerTubeAuthHeaders().forEach { (key, value) ->
                if (!headers.containsKey(key)) {
                    builder.header(key, value)
                }
            }
        }

        val okRequest = builder.build()

        if (url.contains("youtubei/v1/player")) {
            recordPlayerClientUserAgent(okRequest, dataToSend)
        }

        if (BuildConfig.DEBUG && url.contains("youtubei/v1/")) {
            logInnerTubeRequest(okRequest, dataToSend)
        }

        val response = okHttpClient.newCall(okRequest).execute()

        if (response.code == 429) {
            response.close()
            throw ReCaptchaException("reCaptcha Challenge requested", url)
        }

        val responseBody = response.body?.string()
        val latestUrl = response.request.url.toString()

        return Response(
            response.code,
            response.message,
            response.headers.toMultimap(),
            responseBody,
            latestUrl
        )
    }

    private fun recordPlayerClientUserAgent(request: okhttp3.Request, bodyBytes: ByteArray?) {
        val ua = request.header("User-Agent") ?: return
        latestPlayerUserAgent = ua
        val bodyClientName = runCatching {
            if (bodyBytes == null) null
            else JSONObject(String(bodyBytes, Charsets.UTF_8))
                .optJSONObject("context")
                ?.optJSONObject("client")
                ?.optString("clientName")
                ?.uppercase()
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()

        if (bodyClientName != null) {
            playerClientUserAgents[bodyClientName] = ua
        }
    }

    private fun shouldAttachYouTubeAuth(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "www.youtube.com" ||
            host == "m.youtube.com" ||
            host == "youtube.com" ||
            host == "youtubei.googleapis.com"
    }

    private fun logInnerTubeRequest(request: okhttp3.Request, bodyBytes: ByteArray?) {
        val bodyPreview = bodyBytes?.let { String(it, Charsets.UTF_8).take(200) } ?: "<empty>"
        val authHeader = request.header("Authorization")
        val maskedAuth = authHeader?.let {
            if (it.length > 28) "${it.take(28)}..." else it
        } ?: "<missing>"

        Log.d(
            TAG,
            buildString {
                appendLine("InnerTube Request -> ${request.method} ${request.url}")
                appendLine("  Origin: ${request.header("Origin") ?: "<missing>"}")
                appendLine("  X-Goog-AuthUser: ${request.header("X-Goog-AuthUser") ?: "<missing>"}")
                appendLine("  Authorization: $maskedAuth")
                appendLine("  Cookie present: ${!request.header("Cookie").isNullOrBlank()}")
                append("  Body: $bodyPreview")
            }
        )
    }

    companion object {
        private const val TAG = "CleanTuberNet"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        @Volatile
        var latestPlayerUserAgent: String = USER_AGENT

        private val playerClientUserAgents = ConcurrentHashMap<String, String>()

        fun getPlayerUserAgent(clientParam: String?): String? {
            val key = clientParam?.uppercase()?.takeIf { it.isNotBlank() } ?: return null
            return playerClientUserAgents[key]
        }

        fun registerPlayerClientUserAgent(
            clientName: String,
            userAgent: String,
            updateLatest: Boolean = true
        ) {
            val key = clientName.uppercase().takeIf { it.isNotBlank() } ?: return
            if (userAgent.isNotBlank()) {
                playerClientUserAgents[key] = userAgent
                if (updateLatest) {
                    latestPlayerUserAgent = userAgent
                }
            }
        }

        @Volatile
        private var instance: DownloaderImpl? = null

        fun init(authManager: AuthManager): DownloaderImpl {
            return instance ?: synchronized(this) {
                instance ?: DownloaderImpl(authManager).also { instance = it }
            }
        }

        fun getInstance(): DownloaderImpl {
            return checkNotNull(instance) {
                "DownloaderImpl must be initialized in Application.onCreate() first."
            }
        }
    }
}
