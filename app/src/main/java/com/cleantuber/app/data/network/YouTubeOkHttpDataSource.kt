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
    private val bytesTransferredCounter: AtomicLong?
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val okHttpClient: OkHttpClient,
        private val bytesTransferredCounter: AtomicLong? = null
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            YouTubeOkHttpDataSource(okHttpClient, bytesTransferredCounter)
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
                    Log.w(TAG, "Chunk read error at pos=$currentPosition (retry $retryCount/$MAX_CHUNK_RETRIES): ${e.message}")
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
                    Log.w(TAG, "Premature chunk EOF at pos=$currentPosition with $currentChunkRemaining bytes left (retry $retryCount/$MAX_CHUNK_RETRIES)")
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
        isInitialOpen: Boolean
    ): Boolean {
        val originalUri = spec.uri
        val userAgent = resolveClientUserAgent(originalUri)
        val chunkable = shouldChunkRequest(originalUri)

        val requestBuilder = Request.Builder()
            .url(originalUri.toString())
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")

        val requestedChunkLength: Long = if (chunkable) {
            if (remainingRequestedBytes != C.LENGTH_UNSET.toLong()) {
                minOf(remainingRequestedBytes, CHUNK_SIZE_BYTES)
            } else {
                CHUNK_SIZE_BYTES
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
        if (!path.contains("videoplayback")) return false
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
        if (path.contains("/sq/") || path.endsWith(".ts") || path.endsWith(".m4s") || path.contains("/range/")) {
            return false
        }
        if (uri.getQueryParameter("range") != null) return false
        return true
    }

    private fun closeConnectionQuietly() {
        runCatching { responseStream?.close() }
        runCatching { response?.close() }
        responseStream = null
        response = null
    }

    private fun resolveClientUserAgent(uri: Uri): String {
        val clientParam = uri.getQueryParameter("c")?.uppercase()
        DownloaderImpl.getPlayerUserAgent(clientParam)?.let { return it }
        return when (clientParam) {
            "VISIONOS" -> "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; VN)"
            "ANDROID" -> "com.google.android.youtube/20.10.38 (Linux; U; Android 14; en_US) gzip"
            "ANDROID_VR" -> "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
            "IOS" -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X)"
            "MWEB" -> "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            "TVHTML5", "TVHTML5_SIMPLY", "TVHTML5_SIMPLY_EMBEDDED_PLAYER" -> "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
            else -> DownloaderImpl.latestPlayerUserAgent
        }
    }

    companion object {
        private const val TAG = "CleanTuberStreamNet"
        private const val CHUNK_SIZE_BYTES = 2L * 1024L * 1024L // 2 MB chunks defeat CDN throttling
        private const val MAX_CHUNK_RETRIES = 2
    }
}
