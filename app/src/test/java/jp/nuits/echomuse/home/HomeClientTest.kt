package jp.nuits.echomuse.home

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class HomeClientTest {
    private val server = MockWebServer()
    private var client = HomeClient(retryMs = 50, commandTimeoutMs = 1_000)
    private val messages = LinkedBlockingQueue<JSONObject>()
    private val sockets = LinkedBlockingQueue<WebSocket>()
    private val ids = mapOf(Slot.LIGHT to "light.desk")

    @Before fun setup() = server.start()
    @After fun cleanup() {
        client.stop()
        server.shutdown()
    }

    private fun enqueue() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sockets.add(webSocket)
                webSocket.send("""{"type":"auth_required"}""")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                messages.add(JSONObject(text))
            }
        }))
    }

    private fun start() {
        enqueue()
        client.start(HomeConfig(server.url("/api/websocket").toString(), ids), "test-only")
    }

    private fun message() = checkNotNull(messages.poll(5, TimeUnit.SECONDS))
    private fun awaitState(test: (HomeState) -> Boolean) = runBlocking {
        withTimeout(5_000) { client.state.first(test) }
    }

    private fun subscribe(): WebSocket {
        val socket = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("test-only", message().getString("access_token"))
        socket.send("""{"type":"auth_ok"}""")
        val sub = message()
        assertEquals("subscribe_entities", sub.getString("type"))
        assertEquals("""["light.desk"]""", sub.getJSONArray("entity_ids").toString())
        socket.send("""{"type":"result","id":1,"success":true}""")
        return socket
    }

    private fun subscribeAnnouncements(): WebSocket {
        val socket = subscribe()
        val sub = message()
        assertEquals("subscribe_events", sub.getString("type"))
        assertEquals("echo_muse_announce", sub.getString("event_type"))
        assertEquals(2, sub.getInt("id"))
        return socket
    }

    @Test fun speechUsesOnlyConfiguredServerAndNeverCompetesWithCalls() {
        val played = LinkedBlockingQueue<String>()
        val stopped = LinkedBlockingQueue<Boolean>()
        val busy = java.util.concurrent.atomic.AtomicBoolean()
        val speaker = HomeAnnouncements(busy::get) { bytes ->
            played.add(bytes.decodeToString())
            try { awaitCancellation() } finally { stopped.add(true) }
        }
        client = HomeClient(announcements = speaker)
        start()
        val socket = subscribeAnnouncements()
        server.takeRequest()
        socket.send("""{"type":"result","id":2,"success":true}""")
        val event = """{"type":"event","id":2,"event":{"event_type":"echo_muse_announce","data":{"message":"換気の時間です","engine_id":"tts.test"}}}"""
        busy.set(true)
        socket.send(event)
        socket.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        val initial = awaitState { it.link == Link.ONLINE }
        busy.set(false)
        socket.send(event.replace("echo_muse_announce", "other"))
        socket.send(event.replace("換気の時間です", " "))
        socket.send(event.replace("engine_id", "unused"))
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))

        fun announce() {
            server.enqueue(MockResponse().setBody("""{"path":"/api/tts_proxy/test-1","url":"https://other.invalid/audio"}"""))
            server.enqueue(MockResponse().setBody("voice"))
            socket.send(event)
            val request = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/api/tts_get_url", request.path)
            assertEquals("Bearer test-only", request.getHeader("Authorization"))
            val json = JSONObject(request.body.readUtf8())
            assertEquals("ja", json.getString("language"))
            assertEquals("換気の時間です", json.getString("message"))
            assertEquals("tts.test", json.getString("engine_id"))
            assertFalse(json.getBoolean("cache"))
            val audio = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("/api/tts_proxy/test-1", audio.path)
            assertNull(audio.getHeader("Authorization"))
            assertEquals("voice", played.poll(3, TimeUnit.SECONDS))
        }
        announce()
        socket.send(event)
        socket.send("""{"type":"event","id":1,"event":{"c":{"light.desk":{"+":{"s":"on"}}}}}""")
        awaitState { it.entities["light.desk"]?.on == true }
        busy.set(true)
        speaker.interrupt()
        assertTrue(stopped.poll(3, TimeUnit.SECONDS) == true)
        busy.set(false)
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
        assertEquals(initial.config, client.state.value.config)
        announce()
        client.stop()
        assertTrue(stopped.poll(3, TimeUnit.SECONDS) == true)
    }

    @Test fun speechRejectsUntrustedPathsAndRedirectsWithoutSendingCredentials() {
        val played = LinkedBlockingQueue<ByteArray>()
        client = HomeClient(announcements = HomeAnnouncements({ false }) { played.add(it) })
        start()
        val socket = subscribeAnnouncements()
        server.takeRequest()
        socket.send("""{"type":"result","id":2,"success":true}""")
        val event = """{"type":"event","id":2,"event":{"event_type":"echo_muse_announce","data":{"message":"テスト","engine_id":"tts.test"}}}"""
        for (response in listOf(
            MockResponse().setBody("""{"path":"/api/tts_proxy/../../private"}"""),
            MockResponse().setBody("""{"path":"https://other.invalid/api/tts_proxy/audio.mp3"}"""),
            MockResponse().setResponseCode(307).addHeader("Location", server.url("/unexpected")),
        )) {
            server.enqueue(response)
            socket.send(event)
            assertEquals("/api/tts_get_url", server.takeRequest(3, TimeUnit.SECONDS)?.path)
            assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
        }
        assertTrue(played.isEmpty())
    }

    @Test fun refusedEventSubscriptionDoesNotBreakLightsOrReconnect() {
        client = HomeClient(retryMs = 50, announcements = HomeAnnouncements({ false }) {})
        start()
        val socket = subscribeAnnouncements()
        socket.send("""{"type":"result","id":2,"success":false}""")
        socket.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        client.switchLight(Slot.LIGHT, awaitState { it.link == Link.ONLINE })
        assertEquals(3, message().getInt("id"))
        socket.send("""{"type":"result","id":3,"success":true}""")
        assertTrue(awaitState { it.pending.isEmpty() }.failed.isEmpty())
        assertEquals(1, server.requestCount)
        enqueue()
        socket.close(1000, "reconnect")
        subscribeAnnouncements()
    }

    @Test fun appearanceChangesKeepSubscriptionAndLiveState() {
        start()
        val socket = subscribe()
        socket.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        val initial = awaitState { it.link == Link.ONLINE }
        val next = initial.config!!.copy(icons = mapOf(Slot.LIGHT to ButtonIcon.PLUG))
        client.updateAppearance(next)
        assertEquals(initial.copy(config = next), client.state.value)
        socket.send("""{"type":"event","id":1,"event":{"c":{"light.desk":{"+":{"s":"on"}}}}}""")
        assertEquals(next, awaitState { it.entities["light.desk"]?.on == true }.config)
        assertEquals(1, server.requestCount)
        enqueue()
        socket.close(1000, "reconnect after changing icon")
        val fresh = subscribe()
        fresh.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        assertEquals(next, awaitState { it.link == Link.ONLINE }.config)
    }

    @Test fun stateComesFromServerAndCommandsAreNeverReplayed() {
        start()
        val socket = subscribe()
        socket.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        val initial = awaitState { it.link == Link.ONLINE }
        client.switchLight(Slot.LIGHT, initial)
        client.switchLight(Slot.LIGHT, initial)
        val sent = message()
        assertEquals("call_service", sent.getString("type"))
        assertEquals("turn_on", sent.getString("service"))
        assertEquals("light.desk", sent.getJSONObject("target").getString("entity_id"))
        assertFalse(client.state.value.entities.getValue("light.desk").on)
        socket.send("""{"type":"result","id":2,"success":false}""")
        val failed = awaitState { "light.desk" in it.failed }
        client.switchLight(Slot.LIGHT, failed)
        assertEquals(3, message().getInt("id"))
        socket.send("""{"type":"event","id":1,"event":{"c":{"light.desk":{"+":{"s":"on"}}}}}""")
        socket.send("""{"type":"result","id":3,"success":true}""")
        awaitState { it.pending.isEmpty() && it.entities["light.desk"]?.on == true }
        enqueue()
        socket.close(1000, "reconnect")
        val fresh = subscribe()
        assertTrue(client.state.value.entities.isEmpty())
        fresh.send("""{"type":"event","id":1,"event":{"a":{}}}""")
        awaitState { it.link == Link.ONLINE }
        client.switchLight(Slot.LIGHT, initial)
        assertNull(messages.poll(200, TimeUnit.MILLISECONDS))
        assertEquals(2, server.requestCount)
    }

    @Test fun missingResponseReleasesOnlyThePendingControl() {
        start()
        val socket = subscribe()
        socket.send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"on"}}}}""")
        val initial = awaitState { it.link == Link.ONLINE }
        client.switchLight(Slot.LIGHT, initial)
        assertEquals("turn_off", message().getString("service"))
        val failed = awaitState { "light.desk" in it.failed }
        assertTrue(failed.pending.isEmpty())
        assertEquals(initial.entities, failed.entities)
        assertEquals(Link.ONLINE, failed.link)
        assertEquals(1, server.requestCount)
    }

    @Test fun browseBeforeInitialSetupUsesApiPrefixAndNeverFollowsRedirects() {
        val endpoint = server.url("/prefix/api/websocket").toString()
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", server.url("/unexpected")))
        server.enqueue(MockResponse().setResponseCode(401))
        repeat(2) {
            assertThrows(DirectoryError::class.java) {
                runBlocking { client.listEntities(endpoint, "draft") }
            }
            val request = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/prefix/api/states", request.path)
            assertEquals("Bearer draft", request.getHeader("Authorization"))
        }
        assertEquals(2, server.requestCount)
        assertEquals(HomeState(), client.state.value)
    }

    @Test fun invalidTokenStopsRetryUntilReconfigured() {
        start()
        val socket = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        message()
        socket.send("""{"type":"auth_invalid"}""")
        awaitState { it.link == Link.AUTH_ERROR }
        assertNull(sockets.poll(200, TimeUnit.MILLISECONDS))
        assertEquals(1, server.requestCount)
        start()
        val fresh = subscribe()
        fresh.send("""{"type":"result","id":1,"success":false}""")
        awaitState { it.link == Link.SUBSCRIPTION_ERROR }
        client.stop()
        assertEquals(HomeState(), client.state.value)
    }
}
