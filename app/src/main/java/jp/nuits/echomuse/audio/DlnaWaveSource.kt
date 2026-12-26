package jp.nuits.echomuse.audio

import android.media.MediaDataSource
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Android 11 rejects the unknown data length in Music Assistant's PCM stream. */
internal fun normalizeStreamingWaveHeader(bytes: ByteArray): Boolean {
    if (bytes.size < 44) return false
    val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" || header.getInt(4) != -1 ||
        String(bytes, 8, 8, Charsets.US_ASCII) != "WAVEfmt " ||
        header.getInt(16) != 16 || header.getShort(20).toInt() != 1 ||
        String(bytes, 36, 4, Charsets.US_ASCII) != "data" || header.getInt(40) != -1
    ) return false
    val align = header.getShort(32).toInt()
    if (align <= 0) return false
    // Keep the declared data inside the RIFF boundary. Actual EOF comes from HTTP.
    val length = (Int.MAX_VALUE - 44) / align * align
    header.putInt(4, length + 36)
    header.putInt(40, length)
    return true
}

internal class DlnaWaveSource(private val uri: String) : MediaDataSource() {
    private companion object {
        val client = OkHttpClient.Builder()
            .followRedirects(false)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        // Android 11 probes 130 KiB and rewinds before starting the PCM decoder.
        const val PROBE_BYTES = 192 * 1024
    }

    @Volatile private var closed = false
    @Volatile private var call: Call? = null
    private var input: BufferedInputStream? = null
    private var offset = 0L
    private var replayable = true
    @Volatile private var header: ByteArray? = null
    val unknownDuration get() = header != null

    private fun open(position: Long): BufferedInputStream {
        val request = Request.Builder().url(uri)
        if (position > 0) request.header("Range", "bytes=$position-")
        val pending = client.newCall(request.build())
        call = pending
        if (closed) throw IOException("Stream closed")
        val response = pending.execute()
        val body = response.body
        if (!response.isSuccessful || body == null || (position > 0 && response.code != 206)) {
            response.close()
            throw IOException("WAV request failed: HTTP ${response.code}")
        }
        val stream = BufferedInputStream(body.byteStream(), PROBE_BYTES)
        input = stream
        offset = position
        replayable = position == 0L
        if (replayable) {
            // Several format detectors probe the beginning of a stream before the WAV decoder.
            stream.mark(PROBE_BYTES)
            val prefix = ByteArray(44)
            var count = 0
            while (count < prefix.size) {
                val read = stream.read(prefix, count, prefix.size - count)
                if (read < 0) break
                count += read
            }
            stream.reset()
            header = prefix.takeIf { count == it.size && normalizeStreamingWaveHeader(it) }
        }
        return stream
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, destination: Int, size: Int): Int {
        if (closed || position < 0) return -1
        if (size == 0) return 0
        var stream = input ?: open(0)
        if (position < offset && replayable) {
            stream.reset()
            offset = 0
        }
        if (position < offset || position - offset > PROBE_BYTES) {
            stream.close()
            input = null
            stream = open(position)
        }
        while (offset < position) {
            val skipped = stream.skip(position - offset)
            if (skipped <= 0) return -1
            offset += skipped
        }
        val count = stream.read(buffer, destination, size)
        if (count <= 0) return -1
        header?.let {
            if (position < it.size) {
                val start = position.toInt()
                it.copyInto(buffer, destination, start, minOf(start + count, it.size))
            }
        }
        offset += count
        if (offset >= PROBE_BYTES) replayable = false
        return count
    }

    override fun getSize() = -1L

    override fun close() {
        closed = true
        call?.cancel()
        synchronized(this) {
            runCatching { input?.close() }
            input = null
        }
    }
}
