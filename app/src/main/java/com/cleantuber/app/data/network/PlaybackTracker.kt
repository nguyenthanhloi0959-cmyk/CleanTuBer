package com.cleantuber.app.data.network

import android.net.Uri
import android.util.Log
import com.cleantuber.app.data.auth.AuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale

/**
 * Syncs watch history back to the authenticated YouTube account by fetching
 * videostatsPlaybackUrl & videostatsWatchtimeUrl from InnerTube /player and reporting watch progress.
 */
class PlaybackTracker(
    private val authManager: AuthManager,
    private val downloader: DownloaderImpl
) {

    data class TrackingSession(
        val videoId: String,
        val cpn: String,
        val playbackUrl: String?,
        val watchtimeUrl: String?,
        var lastReportedSec: Double = 0.0,
        var hasReportedPlayback: Boolean = false
    )

    suspend fun initTrackingSession(videoId: String): TrackingSession? = withContext(Dispatchers.IO) {
        if (!authManager.hasValidSession() || videoId.isBlank()) return@withContext null

        val payload = JSONObject().apply {
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "WEB")
                    put("clientVersion", INNERTUBE_WEB_CLIENT_VERSION)
                    put("hl", "vi")
                    put("gl", "VN")
                })
            })
            put("videoId", videoId)
        }.toString()

        val requestBuilder = Request.Builder()
            .url(PLAYER_URL)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", DownloaderImpl.USER_AGENT)
            .header("Content-Type", "application/json")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", INNERTUBE_WEB_CLIENT_VERSION)

        authManager.buildInnerTubeAuthHeaders().forEach { (k, v) ->
            requestBuilder.header(k, v)
        }

        return@withContext runCatching {
            downloader.okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body?.string().orEmpty()
                val json = JSONObject(body)
                val tracking = json.optJSONObject("playbackTracking") ?: return@use null
                val playbackBase = tracking.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl")
                val watchtimeBase = tracking.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl")

                TrackingSession(
                    videoId = videoId,
                    cpn = generateCpn(),
                    playbackUrl = playbackBase?.takeIf { it.isNotBlank() },
                    watchtimeUrl = watchtimeBase?.takeIf { it.isNotBlank() }
                )
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to init tracking session for $videoId: ${err.message}")
        }.getOrNull()
    }

    suspend fun reportPlaybackStart(session: TrackingSession) = withContext(Dispatchers.IO) {
        if (session.hasReportedPlayback || !authManager.hasValidSession()) return@withContext
        val baseUrl = session.playbackUrl ?: return@withContext

        val pingUrl = Uri.parse(baseUrl).buildUpon()
            .appendQueryParameter("cpn", session.cpn)
            .appendQueryParameter("ver", "2")
            .appendQueryParameter("c", "WEB")
            .appendQueryParameter("cver", INNERTUBE_WEB_CLIENT_VERSION)
            .appendQueryParameter("el", "detailpage")
            .appendQueryParameter("lact", "0")
            .build()
            .toString()

        if (sendTrackingGet(pingUrl)) {
            session.hasReportedPlayback = true
            Log.d(TAG, "Reported playback start for ${session.videoId}")
        }
    }

    suspend fun reportWatchtime(
        session: TrackingSession,
        currentPositionSeconds: Double,
        isPlaying: Boolean
    ) = withContext(Dispatchers.IO) {
        if (!authManager.hasValidSession()) return@withContext
        val baseUrl = session.watchtimeUrl ?: return@withContext

        val startSec = session.lastReportedSec.coerceAtLeast(0.0)
        val endSec = currentPositionSeconds.coerceAtLeast(startSec)
        val state = if (isPlaying) "playing" else "paused"

        val pingUrl = Uri.parse(baseUrl).buildUpon()
            .appendQueryParameter("cpn", session.cpn)
            .appendQueryParameter("ver", "2")
            .appendQueryParameter("c", "WEB")
            .appendQueryParameter("cver", INNERTUBE_WEB_CLIENT_VERSION)
            .appendQueryParameter("el", "detailpage")
            .appendQueryParameter("state", state)
            .appendQueryParameter("st", String.format(Locale.US, "%.3f", startSec))
            .appendQueryParameter("et", String.format(Locale.US, "%.3f", endSec))
            .appendQueryParameter("cmt", String.format(Locale.US, "%.3f", endSec))
            .build()
            .toString()

        if (sendTrackingGet(pingUrl)) {
            session.lastReportedSec = endSec
            Log.d(TAG, "Reported watchtime ($state ${startSec}s -> ${endSec}s) for ${session.videoId}")
        }
    }

    private fun sendTrackingGet(url: String): Boolean {
        val requestBuilder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", DownloaderImpl.USER_AGENT)

        authManager.buildInnerTubeAuthHeaders().forEach { (k, v) ->
            requestBuilder.header(k, v)
        }

        return runCatching {
            downloader.okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                response.isSuccessful || response.code == 204
            }
        }.onFailure { err ->
            Log.w(TAG, "Tracking ping failed: ${err.message}")
        }.getOrDefault(false)
    }

    private fun generateCpn(): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val random = SecureRandom()
        return buildString(16) {
            repeat(16) {
                append(chars[random.nextInt(chars.length)])
            }
        }
    }

    companion object {
        private const val TAG = "CleanTuberTracker"
        private const val INNERTUBE_WEB_CLIENT_VERSION = "2.20250101.00.00"
        private const val PLAYER_URL = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
