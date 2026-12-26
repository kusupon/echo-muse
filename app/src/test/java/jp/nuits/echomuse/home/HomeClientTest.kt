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

    private fun WebSocket.initialState() {
        send("""{"type":"event","id":1,"event":{"a":{"light.desk":{"s":"off"}}}}""")
        awaitState { it.link == Link.ONLINE }
    }

    private fun networkRequest(): Int {
        val request = message()
        assertEquals("network", request.getString("type"))
        return request.getInt("id")
    }

    private fun WebSocket.replyNetwork(id: Int, address: String) {
        send("""{"type":"result","id":$id,"success":true,"result":{"adapters":[
            {"enabled":true,"default":false,"ipv4":[{"address":"192.168.1.22"}]},
            {"enabled":true,"default":true,"ipv4":[{"address":"$address","network_prefix":24}]}
        ]}}""")
    }

    @Test fun discoveryTracksOnlyTheCurrentConnectionAndDoesNotPoll() {
        client.setDlnaDiscovery(true)
        start()
        val socket = subscribe()
        socket.initialState()
        socket.replyNetwork(networkRequest(), "192.168.1.30")
        awaitState { it.dlnaDiscovery?.address == "192.168.1.30" }
        socket.send("""{"type":"event","id":1,"event":{"c":{"light.desk":{"+":{"s":"on"}}}}}""")
        awaitState { it.entities["light.desk"]?.on == true }
        assertTrue(messages.isEmpty())
        enqueue()
        socket.close(1000, "reconnect")
        val fresh = subscribe()
        assertNull(client.state.value.dlnaDiscovery)
        fresh.initialState()
        fresh.replyNetwork(networkRequest(), "10.0.0.8")
        awaitState { it.dlnaDiscovery?.address == "10.0.0.8" }
        client.stop()
        assertNull(client.state.value.dlnaDiscovery)
    }

    @Test fun permissionFailureAndLateDiscoveryNeverBreakControlsOrOverrideManualMode() {
        start()
        val socket = subscribe()
        socket.initialState()
        client.setDlnaDiscovery(true)
        val first = networkRequest()
        socket.send("""{"type":"result","id":$first,"success":false,"error":{"code":"unauthorized"}}""")
        val denied = awaitState { it.dlnaDiscovery?.permissionDenied == true }
        assertNull(denied.dlnaDiscovery?.address)
        client.switchLight(Slot.LIGHT, denied)
        val sent = message()
        assertEquals("turn_on", sent.getString("service"))
        socket.send("""{"type":"result","id":${sent.getInt("id")},"success":true}""")
        awaitState { it.pending.isEmpty() }
        client.setDlnaDiscovery(false)
        client.setDlnaDiscovery(true)
        val old = networkRequest()
        client.setDlnaDiscovery(false)
        socket.replyNetwork(old, "192.168.1.11")
        socket.send("""{"type":"event","id":1,"event":{"c":{"light.desk":{"+":{"s":"on"}}}}}""")
        assertNull(awaitState { it.entities["light.desk"]?.on == true }.dlnaDiscovery)
        assertEquals(1, server.requestCount)
    }

    @Test fun discoveryFailsClosedOnAmbiguousOrInvalidNetworks() {
        fun parse(vararg ips: String): String? {
            val entries = ips.joinToString(",") { """{"address":"$it"}""" }
            return discoverDlnaAddress(JSONObject("""{"adapters":[
                {"enabled":false,"default":true,"ipv4":[{"address":"192.168.1.4"}]},
                {"enabled":true,"default":true,"ipv4":[$entries]}
            ]}"""))
        }
        assertEquals("172.16.4.1", parse("172.16.4.1"))
        assertNull(parse("192.168.1.2", "192.168.1.3"))
        assertNull(parse("127.0.0.1", "192.168.foo.local", "10.0.0.400", "172.32.1.1", "::1"))
        assertNull(discoverDlnaAddress(JSONObject()))
    }

    @Test fun musicArtworkUsesHaProxyAndTracksPictureUpdatesWithoutLeakingPictureTokens() = runBlocking {
        val id = "media_player.echo_muse"
        val config = HomeConfig(server.url("/prefix/api/websocket").toString(), mapOf(Slot.MEDIA_PLAYER to id))
        enqueue()
        client.start(config, "test-only")
        val ws = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("auth", message().getString("type"))
        ws.send("""{"type":"auth_ok"}""")
        assertEquals("subscribe_entities", message().getString("type"))
        server.takeRequest()
        val direct = "http://192.168.1.20:8095/imageproxy/cover?size=500"
        val proxy = "/api/media_player_proxy/$id"
        ws.send("""{"type":"event","id":1,"event":{"a":{"$id":{"s":"paused","a":{
            "entity_picture":"$direct","entity_picture_local":"$proxy?token=picture-secret&cache=one"
        }}}}}""")
        val initial = awaitState { it.link == Link.ONLINE }.entities.getValue(id)
        val first = checkNotNull(initial.artworkUrl(id))
        assertEquals("$proxy?cache=one", first)
        assertFalse(initial.toString().contains("picture-secret"))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setHeader("Content-Type", "image/jpeg").setChunkedBody("first", 2))
        assertEquals("first", client.fetchArtwork(first)?.decodeToString())
        repeat(2) {
            val request = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("/prefix$first", request.path)
            assertEquals("Bearer test-only", request.getHeader("Authorization"))
        }
        assertEquals("first", client.fetchArtwork(first)?.decodeToString())
        assertEquals(3, server.requestCount)
        ws.send("""{"type":"event","id":1,"event":{"c":{"$id":{"+":{"a":{
            "entity_picture_local":"$proxy?cache=two&token=other"
        }}}}}}""")
        val next = awaitState { it.entities[id]?.entityPictureLocal == "$proxy?cache=two" }.entities.getValue(id)
        server.enqueue(MockResponse().setBody("second"))
        assertEquals("second", client.fetchArtwork(checkNotNull(next.artworkUrl(id)))?.decodeToString())
        assertEquals("/prefix$proxy?cache=two", server.takeRequest().path)
        ws.send("""{"type":"event","id":1,"event":{"c":{"$id":{"-":{"a":["entity_picture_local"]}}}}}""")
        val fallback = awaitState { it.entities[id]?.entityPictureLocal == null }.entities.getValue(id)
        assertTrue(checkNotNull(fallback.artworkUrl(id)).startsWith("$proxy?cache="))
        assertNull(client.fetchArtwork(direct))
        assertNull(client.fetchArtwork("//other.invalid/cover"))
        assertEquals(4, server.requestCount)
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

    @Test fun fetchesCalendarEventsAndDailyWeatherForecastOnConnect() {
        val now = java.time.ZonedDateTime.parse("2026-12-25T18:40:00+09:00")
        client = HomeClient(retryMs = 50, commandTimeoutMs = 1_000, clock = { now })
        enqueue()
        val config = HomeConfig(
            server.url("/api/websocket").toString(),
            mapOf(Slot.CALENDAR to "calendar.family", Slot.WEATHER to "weather.home"),
        )
        client.start(config, "test-only")
        val socket = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("test-only", message().getString("access_token"))
        socket.send("""{"type":"auth_ok"}""")

        val sub = message()
        assertEquals("subscribe_entities", sub.getString("type"))
        val calReq = message()
        assertEquals("calendar", calReq.getString("domain"))
        assertEquals("get_events", calReq.getString("service"))
        assertTrue(calReq.getBoolean("return_response"))
        val weatherReq = message()
        assertEquals("weather", weatherReq.getString("domain"))
        assertEquals("get_forecasts", weatherReq.getString("service"))
        assertTrue(weatherReq.getBoolean("return_response"))

        socket.send("""{"type":"result","id":1,"success":true}""")
        socket.send("""{"type":"event","id":1,"event":{"a":{"weather.home":{"s":"sunny","a":{"temperature":15,"temperature_unit":"°C"}},"calendar.family":{"s":"off"}}}}""")
        socket.send("""{"type":"result","id":${calReq.getInt("id")},"success":true,"result":{"response":{"calendar.family":{"events":[{"start":"2026-12-25T19:00:00+09:00","end":"2026-12-25T20:00:00+09:00","summary":"買い物"}]}}}}""")
        socket.send("""{"type":"result","id":${weatherReq.getInt("id")},"success":true,"result":{"response":{"weather.home":{"forecast":[{"temperature":16,"templow":5,"precipitation_probability":10}]}}}}""")

        val ready = awaitState { it.eventsLoaded && it.forecast != null && it.entities["weather.home"]?.temperature == 15.0 }
        assertEquals(1, ready.events.size)
        assertEquals("買い物", ready.events[0].summary)
        assertEquals(WeatherForecast(16.0, 5.0, 10), ready.forecast)
    }

    @Test fun fetchesMultipleCalendarsInOneServiceCallAndMergesEvents() {
        val now = java.time.ZonedDateTime.parse("2026-12-25T18:40:00+09:00")
        client = HomeClient(retryMs = 50, commandTimeoutMs = 1_000, clock = { now })
        enqueue()
        val config = HomeConfig(
            server.url("/api/websocket").toString(),
            mapOf(Slot.CALENDAR to "calendar.personal,calendar.work"),
        )
        client.start(config, "test-only")
        val socket = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("test-only", message().getString("access_token"))
        socket.send("""{"type":"auth_ok"}""")

        val sub = message()
        assertEquals("""["calendar.personal","calendar.work"]""", sub.getJSONArray("entity_ids").toString())
        val calReq = message()
        assertEquals("calendar", calReq.getString("domain"))
        assertEquals("get_events", calReq.getString("service"))
        assertEquals(
            """["calendar.personal","calendar.work"]""",
            calReq.getJSONObject("target").getJSONArray("entity_id").toString(),
        )

        socket.send("""{"type":"result","id":1,"success":true}""")
        socket.send("""{"type":"event","id":1,"event":{"a":{"calendar.personal":{"s":"off"},"calendar.work":{"s":"off"}}}}""")
        socket.send("""{"type":"result","id":${calReq.getInt("id")},"success":true,"result":{"response":{
            "calendar.personal":{"events":[{"start":"2026-12-25T20:00:00+09:00","end":"2026-12-25T21:00:00+09:00","summary":"個人予定"}]},
            "calendar.work":{"events":[{"start":"2026-12-25T19:00:00+09:00","end":"2026-12-25T19:30:00+09:00","summary":"仕事予定"}]}
        }}}""")

        val ready = awaitState { it.eventsLoaded }
        assertEquals(setOf("個人予定", "仕事予定"), ready.events.map { it.summary }.toSet())
    }
}
