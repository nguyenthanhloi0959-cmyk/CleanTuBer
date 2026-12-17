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
import java.util.concurrent.atomic.AtomicInteger

/**
 * High-speed Media3 DataSource backed by OkHttp3 (HTTP/2 connection pooling).
 * - Matches the User-Agent expected by YouTube's googlevideo.com client (`c=ANDROID`, `c=IOS`, etc.).
 * - Uses YouTube's chunked `&range=<start>-<end>&rn=<n>` query parameters on progressive/adaptive
 *   videoplayback URLs to bypass CDN bandwidth throttling and prevent 403/stalls on long videos.
 */
@OptIn(UnstableApi::class)
class YouTubeOkHttpDataSource private constructor(
    private val okHttpClient: OkHttpClient
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val okHttpClient: OkHttpClient
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = YouTubeOkHttpDataSource(okHttpClient)
    }

    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseStream: InputStream? = null
    private var opened = false

    private var totalStreamLength: Long = C.LENGTH_UNSET.toLong()
    private var currentPosition: Long = 0L
    private var remainingRequestedBytes: Long = C.LENGTH_UNSET.toLong()
    private var isChunkedYouTubeStream = false
    private val requestCounter = AtomicInteger(0)

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        currentPosition = dataSpec.position
        remainingRequestedBytes = dataSpec.length
        totalStreamLength = C.LENGTH_UNSET.toLong()

        val uri = dataSpec.uri
        isChunkedYouTubeStream = shouldUseYouTubeChunking(uri, dataSpec)

        transferInitializing(dataSpec)
        openConnectionForPosition(dataSpec, currentPosition)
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

        val spec = dataSpec ?: return C.RESULT_END_OF_INPUT
        val bytesToRead = if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), remainingRequestedBytes).toInt()
        } else {
            length
        }

        val stream = responseStream ?: return C.RESULT_END_OF_INPUT
        var bytesRead = try {
            stream.read(buffer, offset, bytesToRead)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }

        // End of current 1MB chunk -> seamlessly open the next chunk if more data exists
        if (bytesRead == -1) {
            val reachedKnownTotal = totalStreamLength != C.LENGTH_UNSET.toLong() &&
                currentPosition >= totalStreamLength

            if (isChunkedYouTubeStream && !reachedKnownTotal) {
                closeConnectionQuietly()
                openConnectionForPosition(spec, currentPosition)
                val nextStream = responseStream ?: return C.RESULT_END_OF_INPUT
                bytesRead = try {
                    nextStream.read(buffer, offset, bytesToRead)
                } catch (e: IOException) {
                    throw HttpDataSource.HttpDataSourceException.createForIOException(
                        e,
                        spec,
                        HttpDataSource.HttpDataSourceException.TYPE_READ
                    )
                }
                if (bytesRead == -1) {
                    if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
                        throw HttpDataSource.HttpDataSourceException.createForIOException(
                            EOFException("Unexpected EOF during YouTube chunk read"),
                            spec,
                            HttpDataSource.HttpDataSourceException.TYPE_READ
                        )
                    }
                    return C.RESULT_END_OF_INPUT
                }
            } else {
                return C.RESULT_END_OF_INPUT
            }
        }

        currentPosition += bytesRead
        if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
            remainingRequestedBytes -= bytesRead
        }
        bytesTransferred(bytesRead)
        return bytesRead
    }

    override fun getUri(): Uri? = response?.request?.url?.toString()?.let(Uri::parse) ?: dataSpec?.uri

    override fun close() {
        dataSpec = null
        closeConnectionQuietly()
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    private fun openConnectionForPosition(
        spec: DataSpec,
        startPos: Long,
        bypassQueryRange: Boolean = false
    ) {
        val originalUri = spec.uri
        val userAgent = resolveClientUserAgent(originalUri)
        val useQueryChunking = isChunkedYouTubeStream && !bypassQueryRange

        val requestBuilder = Request.Builder().header("User-Agent", userAgent)

        if (useQueryChunking) {
            val maxEnd = if (spec.length != C.LENGTH_UNSET.toLong()) {
                val requestedEnd = spec.position + spec.length - 1L
                minOf(startPos + CHUNK_SIZE_BYTES - 1L, requestedEnd)
            } else if (totalStreamLength != C.LENGTH_UNSET.toLong()) {
                minOf(startPos + CHUNK_SIZE_BYTES - 1L, totalStreamLength - 1L)
            } else {
                startPos + CHUNK_SIZE_BYTES - 1L
            }

            if (maxEnd < startPos) {
                responseStream = null
                return
            }

            val rn = requestCounter.getAndIncrement()
            val rawUrl = originalUri.toString()
            val separator = if (rawUrl.contains('?')) '&' else '?'
            val chunkUrl = "$rawUrl${separator}range=$startPos-$maxEnd&rn=$rn"

            requestBuilder.url(chunkUrl)
        } else {
            requestBuilder.url(originalUri.toString())
            if (startPos > 0L || spec.length != C.LENGTH_UNSET.toLong()) {
                val rangeHeader = buildString {
                    append("bytes=")
                    append(startPos)
                    append("-")
                    if (spec.length != C.LENGTH_UNSET.toLong()) {
                        append(startPos + spec.length - 1L)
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
        if (code == 416 && useQueryChunking && startPos > spec.position) {
            okResponse.close()
            totalStreamLength = startPos
            responseStream = null
            return
        }
        if (!okResponse.isSuccessful) {
            val headers = okResponse.headers.toMultimap()
            okResponse.close()
            if (useQueryChunking && (code == 400 || code == 403)) {
                Log.w(
                    TAG,
                    "Query range got HTTP $code (c=${originalUri.getQueryParameter("c")}), retrying with standard HTTP Range"
                )
                isChunkedYouTubeStream = false
                openConnectionForPosition(spec, startPos, bypassQueryRange = true)
                return
            }
            Log.e(
                TAG,
                "HTTP $code opening stream host=${originalUri.host} c=${originalUri.getQueryParameter("c")} itag=${originalUri.getQueryParameter("itag")}"
            )
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                okResponse.message,
                null,
                headers,
                spec,
                ByteArray(0)
            )
        }

        response = okResponse
        val body = okResponse.body ?: throw HttpDataSource.HttpDataSourceException(
            "Empty response body",
            spec,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )

        // Extract total file length from Content-Range (`bytes start-end/total`) or Content-Length
        val contentRange = okResponse.header("Content-Range")
        if (contentRange != null) {
            val totalStr = contentRange.substringAfterLast("/", "").trim()
            totalStr.toLongOrNull()?.let { totalStreamLength = it }
        } else if (!useQueryChunking && code == 200) {
            val len = body.contentLength()
            if (len > 0L) {
                totalStreamLength = len
            }
        } else if (useQueryChunking) {
            // Also check `clen=` query param on googlevideo URLs as reliable total length
            originalUri.getQueryParameter("clen")?.toLongOrNull()?.let {
                totalStreamLength = it
            }
        }

        val stream = body.byteStream()
        // If non-chunked server ignored Range and returned 200 at offset > 0, skip leading bytes
        if (!useQueryChunking && code == 200 && startPos > 0L) {
            var toSkip = startPos
            val skipBuf = ByteArray(8 * 1024)
            while (toSkip > 0L) {
                val skipped = stream.read(skipBuf, 0, minOf(skipBuf.size.toLong(), toSkip).toInt())
                if (skipped == -1) break
                toSkip -= skipped
            }
        }
        responseStream = stream
    }

    private fun closeConnectionQuietly() {
        runCatching { responseStream?.close() }
        runCatching { response?.close() }
        responseStream = null
        response = null
    }

    private fun shouldUseYouTubeChunking(uri: Uri, spec: DataSpec): Boolean {
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        if (!host.contains("googlevideo.com") || !path.contains("videoplayback")) {
            return false
        }
        if (path.endsWith(".m3u8") || uri.getQueryParameter("range") != null) {
            return false
        }
        return spec.httpMethod == DataSpec.HTTP_METHOD_GET
    }

    private fun resolveClientUserAgent(uri: Uri): String {
        val clientParam = uri.getQueryParameter("c")?.uppercase()
        DownloaderImpl.getPlayerUserAgent(clientParam)?.let { return it }
        return when (clientParam) {
            "ANDROID" -> "com.google.android.youtube/19.28.35 (Linux; U; Android 14; en_US) gzip"
            "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.57.29 (Linux; U; Android 12L) gzip"
            "IOS" -> "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"
            "TVHTML5", "TVHTML5_SIMPLY" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
            else -> DownloaderImpl.latestPlayerUserAgent
        }
    }

    companion object {
        private const val TAG = "CleanTuberStreamNet"
        // 8 MB chunks minimize HTTP round-trips while keeping range-based YouTube CDN unthrottled
        private const val CHUNK_SIZE_BYTES = 8L * 1024L * 1024L
    }
}
