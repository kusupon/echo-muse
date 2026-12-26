package jp.nuits.echomuse.service

import jp.nuits.echomuse.home.HomeClient
import jp.nuits.echomuse.home.HomeConfig
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class MusicCommandsTest {
    private lateinit var server: MockWebServer
    private lateinit var client: HomeClient
    private val received = LinkedBlockingQueue<JSONObject>()
    private val sockets = LinkedBlockingQueue<WebSocket>()
    private val localSkips = LinkedBlockingQueue<() -> Boolean>()

    @Before fun startServer() {
        server = MockWebServer()
        server.start()
        client = HomeClient(retryMs = 50, commandTimeoutMs = 2_000, holdLocalSkip = { localSkips.add(it) })
    }

    @After fun stopServer() {
        client.stop()
        server.shutdown()
    }

    private fun connectWithMediaPlayer(): WebSocket {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sockets.add(webSocket)
                webSocket.send("""{"type":"auth_required"}""")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                received.add(JSONObject(text))
            }
        }))
        val config = HomeConfig(
            server.url("/api/websocket").toString(),
            mapOf(Slot.MEDIA_PLAYER to "media_player.echo_muse"),
        )
        client.start(config, "secret")
        val ws = checkNotNull(sockets.poll(5, TimeUnit.SECONDS))
        assertEquals("auth", nextMessage().getString("type"))
        ws.send("""{"type":"auth_ok"}""")
        assertEquals("subscribe_entities", nextMessage().getString("type"))
        ws.send("""{"type":"result","id":1,"success":true}""")
        ws.send("""{"type":"event","id":1,"event":{"a":{"media_player.echo_muse":{"s":"playing","a":{"friendly_name":"Echo Muse","media_title":"アイドル","media_artist":"YOASOBI","media_album_name":"THE BOOK 3","volume_level":0.5,"is_volume_muted":false}}}}}""")
        awaitState { it.link == Link.ONLINE && it.entities["media_player.echo_muse"]?.isPlaying == true }
        return ws
    }

    private fun nextMessage(): JSONObject =
        checkNotNull(received.poll(5, TimeUnit.SECONDS)) { "Timed out waiting for WS message" }

    private fun awaitState(predicate: (HomeState) -> Boolean): HomeState {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            val s = client.state.value
            if (predicate(s)) return s
            Thread.sleep(10)
        }
        throw AssertionError("State never matched: ${client.state.value}")
    }

    private fun WebSocket.setPlayerState(value: String) {
        send("""{"type":"event","id":1,"event":{"c":{"media_player.echo_muse":{"+":{"s":"$value"}}}}}""")
        awaitState { it.entities["media_player.echo_muse"]?.state == value }
    }

    private fun WebSocket.acknowledge(service: String) {
        val request = nextMessage()
        assertEquals(service, request.getString("service"))
        assertEquals("media_player.echo_muse", request.getJSONObject("target").getString("entity_id"))
        send("""{"type":"result","id":${request.getInt("id")},"success":true,"result":{}}""")
    }

    @Test fun skipWaitsForActualPlaybackBeforePausingAndDoesNotPauseLaterPlays() {
        val ws = connectWithMediaPlayer()
        ws.setPlayerState("paused")
        client.mediaNext()
        ws.acknowledge("media_next_track")
        ws.setPlayerState("buffering")
        assertEquals(null, received.poll(100, TimeUnit.MILLISECONDS))
        ws.setPlayerState("playing")
        ws.acknowledge("media_pause")
        ws.setPlayerState("paused")
        ws.setPlayerState("playing")
        client.mediaPrevious()
        ws.acknowledge("media_previous_track")
        assertEquals(null, received.poll(100, TimeUnit.MILLISECONDS))
    }

    @Test fun repeatedPausedSkipsHoldOnlyTheLatestTrackAndRespectExplicitPlay() {
        val ws = connectWithMediaPlayer()
        ws.setPlayerState("paused")
        client.mediaNext()
        ws.acknowledge("media_next_track")
        ws.setPlayerState("buffering")
        client.mediaPrevious()
        ws.acknowledge("media_previous_track")
        assertFalse(localSkips.remove().invoke())
        val claim = localSkips.remove()
        assertTrue(claim())
        assertFalse(claim())
        ws.setPlayerState("paused")
        client.mediaPrevious()
        ws.acknowledge("media_previous_track")
        client.toggleMediaPlayPause()
        ws.acknowledge("media_play")
        assertFalse(localSkips.remove().invoke())
        ws.setPlayerState("playing")
        assertEquals(null, received.poll(100, TimeUnit.MILLISECONDS))
    }

    @Test fun disconnectedSkipCannotPausePlaybackOnAnotherConnection() {
        val ws = connectWithMediaPlayer()
        ws.setPlayerState("paused")
        client.mediaNext()
        ws.acknowledge("media_next_track")
        val claim = localSkips.remove()
        client.stop()
        connectWithMediaPlayer()
        assertFalse(claim())
        assertEquals(null, received.poll(100, TimeUnit.MILLISECONDS))
    }

    @Test fun playSearchTransportAndNowPlayingWorkOverHomeAssistant() = runBlocking {
        val ws = connectWithMediaPlayer()
        val cmds = MusicCommands(checkOwner = {}, client = client)

        // now_playing reflects merged entity attributes
        val now = cmds.execute("music.now_playing", JSONObject())
        assertTrue(now.getBoolean("configured"))
        assertEquals("playing", now.getString("state"))
        assertEquals("アイドル", now.getString("title"))
        assertEquals("YOASOBI", now.getString("artist"))
        assertEquals(50, now.getInt("volume_percent"))

        // music.play dispatches music_assistant.play_media
        val playJob = async(Dispatchers.IO) {
            cmds.execute("music.play", JSONObject()
                .put("query", "夜に駆ける")
                .put("media_type", "track")
                .put("artist", "YOASOBI")
                .put("enqueue", "replace")
                .put("radio_mode", true))
        }
        val playReq = nextMessage()
        assertEquals("music_assistant", playReq.getString("domain"))
        assertEquals("play_media", playReq.getString("service"))
        assertEquals("media_player.echo_muse", playReq.getJSONObject("target").getString("entity_id"))
        val playData = playReq.getJSONObject("service_data")
        assertEquals("夜に駆ける", playData.getString("media_id"))
        assertEquals("track", playData.getString("media_type"))
        assertEquals("YOASOBI", playData.getString("artist"))
        assertEquals("replace", playData.getString("enqueue"))
        assertTrue(playData.getBoolean("radio_mode"))
        ws.send("""{"type":"result","id":${playReq.getInt("id")},"success":true,"result":{}}""")
        val playRes = playJob.await()
        assertEquals("playing", playRes.getString("status"))

        // music.search dispatches music_assistant.search with return_response and compacts results
        val searchJob = async(Dispatchers.IO) {
            cmds.execute("music.search", JSONObject().put("query", "YOASOBI").put("media_type", "track").put("limit", 2))
        }
        val lookup = nextMessage()
        assertEquals("config/entity_registry/get", lookup.getString("type"))
        assertEquals("media_player.echo_muse", lookup.getString("entity_id"))
        ws.send("""{"type":"result","id":${lookup.getInt("id")},"success":true,"result":{"platform":"music_assistant","config_entry_id":"ma-entry"}}""")
        val searchReq = nextMessage()
        assertEquals("ma-entry", searchReq.getJSONObject("service_data").getString("config_entry_id"))
        assertEquals("music_assistant", searchReq.getString("domain"))
        assertEquals("search", searchReq.getString("service"))
        assertTrue(searchReq.getBoolean("return_response"))
        ws.send("""{"type":"result","id":${searchReq.getInt("id")},"success":true,"result":{"response":{"tracks":[{"name":"アイドル","uri":"apple_music://track/1","artists":[{"name":"YOASOBI"}],"album":{"name":"THE BOOK 3"}}],"albums":[]}}}""")
        val searchRes = searchJob.await()
        assertEquals(1, searchRes.getJSONArray("tracks").length())
        assertEquals("apple_music://track/1", searchRes.getJSONArray("tracks").getJSONObject(0).getString("uri"))
        assertEquals("YOASOBI", searchRes.getJSONArray("tracks").getJSONObject(0).getString("artist"))

        // music.next dispatches media_player.media_next_track
        val nextJob = async(Dispatchers.IO) { cmds.execute("music.next", JSONObject()) }
        val nextReq = nextMessage()
        assertEquals("media_player", nextReq.getString("domain"))
        assertEquals("media_next_track", nextReq.getString("service"))
        ws.send("""{"type":"result","id":${nextReq.getInt("id")},"success":true,"result":{}}""")
        assertEquals("sent", nextJob.await().getString("result"))
    }

    @Test fun searchRejectsPlayersOutsideMusicAssistant() = runBlocking {
        val ws = connectWithMediaPlayer()
        val cmds = MusicCommands(checkOwner = {}, client = client)
        val search = async(Dispatchers.IO) {
            try {
                cmds.execute("music.search", JSONObject().put("query", "sample"))
                null
            } catch (failure: CommandFailure) {
                failure.code
            }
        }
        val lookup = nextMessage()
        ws.send("""{"type":"result","id":${lookup.getInt("id")},"success":true,"result":{"platform":"dlna_dmr","config_entry_id":"other"}}""")
        assertEquals("invalid_player", search.await())
        assertTrue(received.isEmpty())
    }

    @Test fun voiceCallAutoPausesAndResumesUnlessUserExplicitlyPaused() = runBlocking {
        val ws = connectWithMediaPlayer()
        val cmds = MusicCommands(checkOwner = {}, client = client)

        // Call 1: playing -> auto-pause -> call ends -> auto-resume
        client.pauseForVoiceCall { false }
        val pauseReq1 = nextMessage()
        assertEquals("media_pause", pauseReq1.getString("service"))
        ws.send("""{"type":"result","id":${pauseReq1.getInt("id")},"success":true,"result":{}}""")

        client.resumeAfterVoiceCall {}
        val resumeReq1 = nextMessage()
        assertEquals("media_play", resumeReq1.getString("service"))
        ws.send("""{"type":"result","id":${resumeReq1.getInt("id")},"success":true,"result":{}}""")

        // Call 2: playing -> auto-pause -> Muse runs music.stop -> call ends -> must NOT resume
        client.pauseForVoiceCall { false }
        val pauseReq2 = nextMessage()
        assertEquals("media_pause", pauseReq2.getString("service"))
        ws.send("""{"type":"result","id":${pauseReq2.getInt("id")},"success":true,"result":{}}""")

        val stopJob = async(Dispatchers.IO) { cmds.execute("music.stop", JSONObject()) }
        val stopReq = nextMessage()
        assertEquals("media_stop", stopReq.getString("service"))
        ws.send("""{"type":"result","id":${stopReq.getInt("id")},"success":true,"result":{}}""")
        stopJob.await()

        var localResumed = false
        client.resumeAfterVoiceCall { localResumed = true }
        assertFalse(localResumed)
        assertEquals(null, received.poll(150, TimeUnit.MILLISECONDS))
    }

    @Test fun rejectsInvalidMediaType() = runBlocking {
        connectWithMediaPlayer()
        val cmds = MusicCommands(checkOwner = {}, client = client)
        val error = try {
            cmds.execute("music.play", JSONObject().put("query", "test").put("media_type", "movie"))
            null
        } catch (e: CommandFailure) {
            e
        }
        assertEquals("invalid_params", error?.code)
    }
}
