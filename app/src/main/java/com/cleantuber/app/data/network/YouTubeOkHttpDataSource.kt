package com.cleantuber.app.data.network

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * High-speed Media3 DataSource backed by OkHttp3 (HTTP/2 connection pooling).
 * - Matches the User-Agent expected by YouTube's googlevideo.com client (`c=ANDROID`, `c=IOS`, etc.).
 * - Transparently chunks progressive `googlevideo.com/videoplayback` streams into 2 MB HTTP Range
 *   requests so YouTube CDN throttling and long-lived socket drops (e.g., 100-hour videos or
 *   stalls after ~3 seconds) cannot stall playback.
 */
@OptIn(UnstableApi::class)
class YouTubeOkHttpDataSource private constructor(
    private val okHttpClient: OkHttpClient,
    private val bytesTransferredCounter: AtomicLong?,
    private val sourceClient: String? = null,
    private val streamUrlRefresher: StreamUrlRefresher? = null
) : BaseDataSource(/* isNetwork = */ true) {

    /**
     * Enables transparent, single-flight inline refresh of expired/403 YouTube `googlevideo`
     * session URLs (`ei` rotation) right inside the DataSource loader thread — zero buffering,
     * zero player reload, works identically for both LIVE (`&sq=`) and VOD (byte Range).
     */
    interface StreamUrlRefresher {
        /** Returns a newer URL (preserving `sq` when present) if [originalUri]'s `ei` was already replaced. */
        fun resolveLatestUri(originalUri: Uri, clientHint: String?): Uri?

        /** Single-flight refresh after HTTP 403; returns a new URL to retry immediately, or null. */
        fun refreshAfterHttp403(failingUri: Uri, clientHint: String?): Uri?
    }

    class Factory(
        private val okHttpClient: OkHttpClient,
        private val bytesTransferredCounter: AtomicLong? = null,
        private val sourceClient: String? = null,
        private val streamUrlRefresher: StreamUrlRefresher? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            YouTubeOkHttpDataSource(okHttpClient, bytesTransferredCounter, sourceClient, streamUrlRefresher)
    }

    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseStream: InputStream? = null
    private var opened = false

    private var totalStreamLength: Long = C.LENGTH_UNSET.toLong()
    private var currentPosition: Long = 0L
    private var remainingRequestedBytes: Long = C.LENGTH_UNSET.toLong()
    private var isChunkedResponse = false
    private var currentChunkRemaining: Long = C.LENGTH_UNSET.toLong()

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        currentPosition = dataSpec.position
        remainingRequestedBytes = dataSpec.length
        totalStreamLength = C.LENGTH_UNSET.toLong()
        isChunkedResponse = false
        currentChunkRemaining = C.LENGTH_UNSET.toLong()

        transferInitializing(dataSpec)
        openConnectionForPosition(dataSpec, currentPosition, isInitialOpen = true)
        opened = true
        transferStarted(dataSpec)

        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else if (totalStreamLength != C.LENGTH_UNSET.toLong()) {
            (totalStreamLength - currentPosition).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remainingRequestedBytes == 0L) return C.RESULT_END_OF_INPUT
        if (totalStreamLength != C.LENGTH_UNSET.toLong() && currentPosition >= totalStreamLength) {
            return C.RESULT_END_OF_INPUT
        }

        val spec = dataSpec ?: return C.RESULT_END_OF_INPUT
        var retryCount = 0

        while (true) {
            if (totalStreamLength != C.LENGTH_UNSET.toLong() && currentPosition >= totalStreamLength) {
                return C.RESULT_END_OF_INPUT
            }

            if (responseStream == null || (isChunkedResponse && currentChunkRemaining == 0L)) {
                closeConnectionQuietly()
                val openedNext = openConnectionForPosition(spec, currentPosition, isInitialOpen = false)
                if (!openedNext) {
                    return C.RESULT_END_OF_INPUT
                }
            }

            var bytesToRead = length.toLong()
            if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
                bytesToRead = minOf(bytesToRead, remainingRequestedBytes)
            }
            if (isChunkedResponse && currentChunkRemaining != C.LENGTH_UNSET.toLong()) {
                bytesToRead = minOf(bytesToRead, currentChunkRemaining)
            }
            if (bytesToRead <= 0L) {
                return C.RESULT_END_OF_INPUT
            }

            val stream = responseStream ?: return C.RESULT_END_OF_INPUT
            val bytesRead = try {
                stream.read(buffer, offset, bytesToRead.toInt())
            } catch (e: IOException) {
                if (isChunkedResponse && retryCount < MAX_CHUNK_RETRIES) {
                    retryCount++
                    val itag = spec.uri.getQueryParameter("itag") ?: "-"
                    val mime = spec.uri.getQueryParameter("mime") ?: "-"
                    val msg = "Chunk read error itag=$itag mime=$mime pos=$currentPosition (retry $retryCount/$MAX_CHUNK_RETRIES): ${e.message}"
                    if (retryCount >= 2) Log.w(TAG, msg) else Log.d(TAG, msg)
                    closeConnectionQuietly()
                    continue
                }
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    e,
                    spec,
                    HttpDataSource.HttpDataSourceException.TYPE_READ
                )
            }

            if (bytesRead == -1) {
                if (isChunkedResponse && currentChunkRemaining == 0L) {
                    closeConnectionQuietly()
                    continue
                }
                if (isChunkedResponse && currentChunkRemaining > 0L && retryCount < MAX_CHUNK_RETRIES) {
                    retryCount++
                    val itag = spec.uri.getQueryParameter("itag") ?: "-"
                    val mime = spec.uri.getQueryParameter("mime") ?: "-"
                    val msg = "Premature chunk EOF itag=$itag mime=$mime pos=$currentPosition left=$currentChunkRemaining (retry $retryCount/$MAX_CHUNK_RETRIES)"
                    if (retryCount >= 2) Log.w(TAG, msg) else Log.d(TAG, msg)
                    closeConnectionQuietly()
                    continue
                }
                if (remainingRequestedBytes != C.LENGTH_UNSET.toLong() && remainingRequestedBytes > 0L) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        EOFException("Unexpected EOF with $remainingRequestedBytes bytes still requested"),
                        spec,
                        HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                return C.RESULT_END_OF_INPUT
            }

            currentPosition += bytesRead
            if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
                remainingRequestedBytes -= bytesRead
            }
            if (isChunkedResponse && currentChunkRemaining != C.LENGTH_UNSET.toLong()) {
                currentChunkRemaining = (currentChunkRemaining - bytesRead).coerceAtLeast(0L)
            }
            bytesTransferredCounter?.addAndGet(bytesRead.toLong())
            bytesTransferred(bytesRead)
            return bytesRead
        }
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: dataSpec?.uri

    override fun close() {
        dataSpec = null
        totalStreamLength = C.LENGTH_UNSET.toLong()
        currentPosition = 0L
        remainingRequestedBytes = C.LENGTH_UNSET.toLong()
        isChunkedResponse = false
        currentChunkRemaining = C.LENGTH_UNSET.toLong()
        closeConnectionQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    /**
     * Opens an HTTP connection for [startPos]. Returns false only when a subsequent chunk hits
     * HTTP 416 at an unknown total length (signaling clean end-of-stream).
     */
    @Throws(HttpDataSource.HttpDataSourceException::class)
    private fun openConnectionForPosition(
        spec: DataSpec,
        startPos: Long,
        isInitialOpen: Boolean,
        overrideUri: Uri? = null,
        hasRefreshed403: Boolean = false
    ): Boolean {
        val baseUri = overrideUri ?: spec.uri
        val originalUri = if (!hasRefreshed403 && streamUrlRefresher != null) {
            streamUrlRefresher.resolveLatestUri(baseUri, sourceClient) ?: baseUri
        } else {
            baseUri
        }
        val clientName = resolveClientName(originalUri)
        val userAgent = resolveClientUserAgent(clientName)
        val chunkable = shouldChunkRequest(originalUri)

        val requestBuilder = Request.Builder()
            .url(originalUri.toString())
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")

        // Attach Origin/Referer only for web-family clients targeting YouTube CDN hosts.
        val host = originalUri.host?.lowercase().orEmpty()
        if (host.contains("googlevideo.com")) {
            when (clientName) {
                "WEB", "WEB_EMBEDDED_PLAYER", "TVHTML5", "TVHTML5_SIMPLY", "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> {
                    requestBuilder.header("Origin", "https://www.youtube.com")
                    requestBuilder.header("Referer", "https://www.youtube.com/")
                }
                "MWEB" -> {
                    requestBuilder.header("Origin", "https://m.youtube.com")
                    requestBuilder.header("Referer", "https://m.youtube.com/")
                }
            }
        }

        val chunkSize = resolveChunkSizeBytes(originalUri)
        val requestedChunkLength: Long = if (chunkable) {
            if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
                minOf(remainingRequestedBytes, chunkSize)
            } else {
                chunkSize
            }
        } else {
            remainingRequestedBytes
        }

        val effectiveLength = if (totalStreamLength != C.LENGTH_UNSET.toLong() && requestedChunkLength != C.LENGTH_UNSET.toLong()) {
            minOf(requestedChunkLength, (totalStreamLength - startPos).coerceAtLeast(0L))
        } else {
            requestedChunkLength
        }
        if (totalStreamLength != C.LENGTH_UNSET.toLong() && startPos >= totalStreamLength) {
            return false
        }

        if (chunkable || startPos > 0L || effectiveLength != C.LENGTH_UNSET.toLong()) {
            if (originalUri.getQueryParameter("range") == null) {
                val rangeHeader = buildString {
                    append("bytes=")
                    append(startPos)
                    append("-")
                    if (effectiveLength != C.LENGTH_UNSET.toLong() && effectiveLength > 0L) {
                        append(startPos + effectiveLength - 1L)
                    }
                }
                requestBuilder.header("Range", rangeHeader)
            }
        }

        val okResponse = try {
            okHttpClient.newCall(requestBuilder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        val code = okResponse.code
        if (code == 416 && !isInitialOpen && totalStreamLength == C.LENGTH_UNSET.toLong()) {
            okResponse.close()
            return false
        }
        if (!okResponse.isSuccessful) {
            val headers = okResponse.headers.toMultimap()
            okResponse.close()
            val sqParam = extractParam(originalUri, "sq")
            val eiParam = extractParam(originalUri, "ei")?.take(8) ?: "-"
            val itagParam = extractParam(originalUri, "itag") ?: "-"

            // Transparent inline HTTP 403 refresh: fetch a fresh `ei` URL once (single-flight shared
            // across audio + video threads) and retry the exact same `sq` or byte Range immediately
            // BEFORE ExoPlayer's buffer ever drains or sees an error!
            if (code == 403 && !hasRefreshed403 && streamUrlRefresher != null) {
                val refreshedUri = streamUrlRefresher.refreshAfterHttp403(originalUri, clientName)
                if (refreshedUri != null && refreshedUri != originalUri) {
                    val newEi = extractParam(refreshedUri, "ei")?.take(8) ?: "-"
                    Log.i(
                        LIVE_RELOAD_TAG,
                        "INLINE_403_REFRESH_RETRY client=${clientName ?: "-"} itag=$itagParam " +
                            "sq=${sqParam ?: "-"} oldEi=$eiParam newEi=$newEi pos=$startPos"
                    )
                    return openConnectionForPosition(
                        spec = spec,
                        startPos = startPos,
                        isInitialOpen = isInitialOpen,
                        overrideUri = refreshedUri,
                        hasRefreshed403 = true
                    )
                }
            }

            Log.e(
                TAG,
                "HTTP $code opening stream host=${originalUri.host} c=${clientName ?: "-"} " +
                    "itag=$itagParam sq=${sqParam ?: "-"} ei=$eiParam path=${originalUri.path?.take(80)}"
            )
            if (sqParam != null) {
                Log.w(
                    LIVE_RELOAD_TAG,
                    "HTTP_ERR code=$code client=${clientName ?: "-"} itag=$itagParam sq=$sqParam ei=$eiParam host=${originalUri.host}"
                )
            }
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                okResponse.message,
                null,
                headers,
                spec,
                ByteArray(0)
            )
        }

        // Guard against YouTube returning HTTP 200 with empty body or text/html on a live `&sq=` edge segment;
        // throwing a retryable IOException lets ExoPlayer retry cleanly instead of freezing playback.
        val sqParamForCheck = extractParam(originalUri, "sq")
        if (sqParamForCheck != null) {
            val contentType = okResponse.header("Content-Type")?.lowercase().orEmpty()
            val declaredLen = okResponse.body?.contentLength() ?: -1L
            if (declaredLen == 0L || contentType.contains("text/html")) {
                okResponse.close()
                Log.w(
                    LIVE_RELOAD_TAG,
                    "EMPTY_OR_HTML_SEGMENT code=$code client=${clientName ?: "-"} " +
                        "itag=${extractParam(originalUri, "itag") ?: "-"} sq=$sqParamForCheck " +
                        "ct=${contentType.ifBlank { "-" }} len=$declaredLen"
                )
                throw HttpDataSource.HttpDataSourceException.createForIOException(
                    IOException("Invalid live segment response (ct=$contentType, len=$declaredLen)"),
                    spec,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
        }

        response = okResponse
        val body = okResponse.body ?: run {
            okResponse.close()
            response = null
            throw HttpDataSource.HttpDataSourceException(
                "Empty response body",
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }

        val contentRange = okResponse.header("Content-Range")
        if (code == 206 && contentRange != null) {
            val totalStr = contentRange.substringAfterLast("/", "").trim()
            totalStr.toLongOrNull()?.let { totalStreamLength = it }

            val rangeBounds = contentRange.substringAfter("bytes ", "").substringBefore("/").trim()
            val rangeStart = rangeBounds.substringBefore("-", "").toLongOrNull()
            val rangeEnd = rangeBounds.substringAfter("-", "").toLongOrNull()
            val chunkLenFromHeader = if (rangeStart != null && rangeEnd != null && rangeEnd >= rangeStart) {
                rangeEnd - rangeStart + 1L
            } else {
                body.contentLength().takeIf { it > 0L } ?: C.LENGTH_UNSET.toLong()
            }

            isChunkedResponse = chunkable && chunkLenFromHeader != C.LENGTH_UNSET.toLong()
            currentChunkRemaining = chunkLenFromHeader
        } else {
            isChunkedResponse = false
            currentChunkRemaining = C.LENGTH_UNSET.toLong()
            if (code == 200) {
                val len = body.contentLength()
                if (len > 0L) {
                    totalStreamLength = len
                }
            }
        }

        val stream = body.byteStream()
        // Some CDNs ignore Range and return the full body; seek forward in that response.
        if (code == 200 && startPos > 0L) {
            var toSkip = startPos
            val skipBuf = ByteArray(8 * 1024)
            while (toSkip > 0L) {
                val skipped = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                if (skipped == -1) break
                toSkip -= skipped
            }
        }
        responseStream = stream
        return true
    }

    private fun shouldChunkRequest(uri: Uri): Boolean {
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        if (!host.contains("googlevideo.com")) return false
        if (path.contains("/api/manifest/")) return false
        if (!path.contains("videoplayback")) return false
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
        if (path.contains("/sq/") || path.endsWith(".ts") || path.endsWith(".m4s") || path.contains("/range/")) {
            return false
        }
        if (uri.getQueryParameter("range") != null || uri.getQueryParameter("sq") != null) {
            return false
        }
        // Never slice live broadcast chunks or unknown-length streams with forced 2MB Range headers:
        // YouTube live DASH segments can exceed 2MB (1440p60) and reject/stall arbitrary byte ranges.
        val sourceParam = extractParam(uri, "source")?.lowercase()
        if (sourceParam == "yt_live_broadcast") return false
        if (extractParam(uri, "live") == "1") return false
        if (extractParam(uri, "noclen") == "1") return false
        if (extractParam(uri, "headm") != null) return false
        if (extractParam(uri, "playlist_type") != null) return false
        if (extractParam(uri, "clen") == null) return false
        return true
    }

    private fun resolveChunkSizeBytes(uri: Uri): Long {
        val mime = extractParam(uri, "mime")?.lowercase().orEmpty()
        val itag = extractParam(uri, "itag")?.toIntOrNull() ?: 0
        val isAudio = mime.startsWith("audio/") || itag in AUDIO_ITAGS
        return if (isAudio) AUDIO_CHUNK_SIZE_BYTES else VIDEO_CHUNK_SIZE_BYTES
    }

    private fun closeConnectionQuietly() {
        runCatching { responseStream?.close() }
        runCatching { response?.close() }
        responseStream = null
        response = null
    }

    /** Reads either `?key=value` query param or DASH/manifest slash-encoded `/key/value/` segment. */
    private fun extractParam(uri: Uri, key: String): String? {
        uri.getQueryParameter(key)?.takeIf { it.isNotBlank() }?.let { return it }
        val segments = uri.pathSegments
        for (index in 0 until segments.size - 1) {
            if (segments[index].equals(key, ignoreCase = true)) {
                return segments[index + 1].takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun resolveClientName(uri: Uri): String? {
        val rawParam = extractParam(uri, "c")?.uppercase()?.takeIf { it.isNotBlank() }
        // YouTube adaptiveFormats URLs often carry an opaque base64 client token like
        // `c=EgVo2aDSNQ==` instead of a readable name; ignore unknown tokens so sourceClient wins.
        if (rawParam != null && rawParam in KNOWN_CLIENT_NAMES) {
            return rawParam
        }
        var cleaned = sourceClient?.trim()?.uppercase().orEmpty()
        while (cleaned.startsWith("INNERTUBE:") || cleaned.startsWith("IT:") || cleaned.startsWith("NEWPIPE:")) {
            cleaned = cleaned
                .removePrefix("INNERTUBE:")
                .removePrefix("IT:")
                .removePrefix("NEWPIPE:")
        }
        return cleaned.takeIf { it.isNotBlank() && it != "NEWPIPE" && it != "UNKNOWN" }
    }

    private fun resolveClientUserAgent(clientParam: String?): String {
        DownloaderImpl.getPlayerUserAgent(clientParam)?.let { return it }
        return when (clientParam) {
            "VISIONOS" -> "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
            "ANDROID" -> "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
            "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            "IOS" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
            "MWEB" -> "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            "WEB", "WEB_EMBEDDED_PLAYER" -> DownloaderImpl.USER_AGENT
            "TVHTML5", "TVHTML5_SIMPLY", "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
            else -> DownloaderImpl.latestPlayerUserAgent
        }
    }

    companion object {
        private const val TAG = "CleanTuberStreamNet"
        private const val LIVE_RELOAD_TAG = "CleanTuberLiveReload"
        private const val VIDEO_CHUNK_SIZE_BYTES = 6L * 1024L * 1024L // 6 MB chunks keep 4K/4K60 smooth with 3x fewer Range roundtrips
        private const val AUDIO_CHUNK_SIZE_BYTES = 1L * 1024L * 1024L // 1 MB chunks for audio reduce Range overhead
        private val AUDIO_ITAGS = setOf(139, 140, 141, 171, 172, 249, 250, 251, 256, 258, 599, 600)
        private val KNOWN_CLIENT_NAMES = setOf(
            "VISIONOS",
            "ANDROID",
            "ANDROID_VR",
            "IOS",
            "MWEB",
            "WEB",
            "WEB_EMBEDDED_PLAYER",
            "TVHTML5",
            "TVHTML5_SIMPLY",
            "TVHTML5_SIMPLY_EMBEDDED_PLAYER"
        )
        private const val MAX_CHUNK_RETRIES = 2
    }
}
