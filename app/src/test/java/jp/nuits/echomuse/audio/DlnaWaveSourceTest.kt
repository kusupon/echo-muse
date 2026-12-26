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

    @Test fun cleartextRequiresAnExactSourceAndHttpsRemainsAvailable() {
        assertEquals("homeassistant.local", normalizeDlnaHost(" HomeAssistant.LOCAL "))
        for (invalid in listOf("", "192.168.1", "0.0.0.0", "192.168.1.256", "192.168.001.2",
            "192.168.1.2:8097", "http://192.168.1.2", "host/path", "dlna-stream.invalid", "*.local")) {
            assertNull(invalid, normalizeDlnaHost(invalid))
        }
        val host = "192.168.1.2"
        assertNull(DlnaStream.from("http://$host:8097/audio", null))
        assertNotNull(DlnaStream.from("https://other.local/audio", null))
        assertNotNull(DlnaStream.from("http://$host:8097/audio", host))
        assertNotNull(DlnaStream.from("https://other.local/audio", host))
        for (uri in listOf("http://192.168.1.20/audio", "http://$host.example/audio",
            "http://user@$host/audio", "http://dlna-stream.invalid/", "file:///audio")) {
            assertNull(uri, DlnaStream.from(uri, host))
        }
    }

    @Test fun nonWaveHttpKeepsOriginalHostQueryAndRange() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(250_000))))
            server.enqueue(MockResponse().setResponseCode(206).setBody("remaining"))
            val url = server.url("/song.flac?key=a%2Fb").newBuilder().host("127.0.0.1").build()
            DlnaWaveSource(checkNotNull(DlnaStream.from(url.toString(), url.host))).use { source ->
                val bytes = ByteArray(9)
                assertEquals(9, source.readAt(0, bytes, 0, bytes.size))
                assertEquals(250_000L, source.size)
                assertEquals(9, source.readAt(200_000, bytes, 0, bytes.size))
                assertEquals("remaining", String(bytes))
                val first = server.takeRequest()
                assertEquals("127.0.0.1:${url.port}", first.getHeader("Host"))
                assertEquals("/song.flac?key=a%2Fb", first.path)
                assertEquals("bytes=200000-", server.takeRequest().getHeader("Range"))
            }
        }
    }

    @Test fun cleartextRedirectDoesNotReachSecondServer() {
        MockWebServer().use { server ->
            MockWebServer().use { other ->
                other.enqueue(MockResponse().setBody("unexpected"))
                val target = other.url("/different").newBuilder().host("127.0.0.1").build()
                server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", target))
                val url = server.url("/redirect")
                val stream = checkNotNull(DlnaStream.from(url.toString(), url.host))
                stream.newCall(0).execute().use { assertEquals(302, it.code) }
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun streamingPcmSurvivesAndroidProbeAndRewindOnOneConnection() {
        MockWebServer().use { server ->
            val samples = ByteArray(270_000) { (it % 127).toByte() }
            val body = Buffer().write(wave(-1)).write(samples)
            server.enqueue(MockResponse().setChunkedBody(body, 4096))
            val url = server.url("/stream.wav")
            DlnaWaveSource(checkNotNull(DlnaStream.from(url.toString(), url.host))).use { source ->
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
