package jp.nuits.echomuse.audio

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DlnaWaveSourceTest {
    private fun wave(size: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(if (size < 0) -1 else size + 36)
        .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(2)
        .putInt(48_000).putInt(288_000).putShort(6).putShort(24)
        .put("data".toByteArray()).putInt(size).array()

    @Test fun preservesFiniteAndNonPcmHeaders() {
        for (bytes in listOf(wave(960), wave(-1).apply { this[20] = 3 }, ByteArray(8))) {
            val original = bytes.copyOf()
            assertFalse(normalizeStreamingWaveHeader(bytes))
            assertArrayEquals(original, bytes)
        }
    }

    @Test fun streamingPcmSurvivesAndroidProbeAndRewindOnOneConnection() {
        MockWebServer().use { server ->
            val samples = ByteArray(270_000) { (it % 127).toByte() }
            val body = Buffer().write(wave(-1)).write(samples)
            server.enqueue(MockResponse().setChunkedBody(body, 4096))
            DlnaWaveSource(server.url("/stream.wav").toString()).use { source ->
                val probe = ByteArray(4096)
                var pos = 0L
                while (pos < 133120) {
                    val n = source.readAt(pos, probe, 0, probe.size)
                    assertTrue(n > 0)
                    pos += n
                }
                val prefix = ByteArray(44)
                assertEquals(44, source.readAt(0, prefix, 0, prefix.size))
                assertTrue(source.unknownDuration)
                val header = ByteBuffer.wrap(prefix).order(ByteOrder.LITTLE_ENDIAN)
                val length = header.getInt(40)
                assertTrue(length > 0)
                assertEquals(0, length % 6)
                assertEquals(length + 36, header.getInt(4))
                val pcm = ByteArray(samples.size)
                var offset = 0
                while (offset < pcm.size) {
                    val n = source.readAt(44L + offset, pcm, offset, pcm.size - offset)
                    assertTrue(n > 0)
                    offset += n
                }
                assertArrayEquals(samples, pcm)
                assertEquals(-1, source.readAt(44L + offset, probe, 0, probe.size))
                assertEquals(1, server.requestCount)
            }
        }
    }
}
