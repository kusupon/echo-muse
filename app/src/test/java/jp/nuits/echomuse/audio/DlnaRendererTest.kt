package jp.nuits.echomuse.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaRendererTest {
    private val httpHost = { "192.168.1.2" }

    private class FakeBackend : DlnaAudioBackend {
        override var onStateChanged: ((DlnaTransportState) -> Unit)? = null
        override var onTrackCompleted: (() -> Unit)? = null

        override var state: DlnaTransportState = DlnaTransportState.STOPPED
        val playedUris = mutableListOf<String>()
        var seekedMs: Int? = null
        var currentPosMs = 42_000
        var currentDurationMs = 185_000
        var volume = 60
        var mutedState = false

        override fun play(stream: DlnaStream) {
            playedUris.add(stream.url.toString())
            state = DlnaTransportState.PLAYING
            onStateChanged?.invoke(state)
        }

        override fun resume(): Boolean {
            if (state != DlnaTransportState.PAUSED_PLAYBACK) return false
            state = DlnaTransportState.PLAYING
            onStateChanged?.invoke(state)
            return true
        }

        override fun pause(): Boolean {
            if (state != DlnaTransportState.PLAYING) return false
            state = DlnaTransportState.PAUSED_PLAYBACK
            onStateChanged?.invoke(state)
            return true
        }

        override fun stop() {
            state = DlnaTransportState.STOPPED
            onStateChanged?.invoke(state)
        }

        override fun seekTo(ms: Int) {
            seekedMs = ms
        }

        override fun positionMs(): Int = currentPosMs
        override fun durationMs(): Int = currentDurationMs
        override fun getVolumePercent(): Int = volume
        override fun setVolumePercent(percent: Int) {
            volume = percent.coerceIn(0, 100)
        }

        override fun isMuted(): Boolean = mutedState
        override fun setMuted(muted: Boolean) {
            mutedState = muted
        }

        override fun release() {
            stop()
        }

        fun triggerCompletion() {
            state = DlnaTransportState.STOPPED
            onTrackCompleted?.invoke()
        }
    }

    private fun soap(path: String, serviceType: String, action: String, innerXml: String = ""): DlnaHttpRequest =
        DlnaHttpRequest(
            method = "POST",
            path = path,
            headers = mapOf("soapaction" to "\"$serviceType#$action\""),
            body = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:$action xmlns:u="$serviceType">$innerXml</u:$action></s:Body></s:Envelope>""",
        )

    @Test fun changingHostPreservesActivePlaybackButRechecksQueuedAndNewTracks() {
        val backend = FakeBackend()
        var host = "192.168.1.2"
        val handler = DlnaProtocolHandler("test", backend = backend, httpHost = { host })
        fun command(action: String, body: String = "") = handler.handle(
            soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, action, body)
        ).statusCode
        val first = "http://192.168.1.2/first.wav"
        val next = "http://192.168.1.3/next.wav"
        assertEquals(200, command("SetAVTransportURI", "<CurrentURI>$first</CurrentURI>"))
        assertEquals(200, command("Play"))
        assertEquals(200, command("SetNextAVTransportURI", "<NextURI>$first</NextURI>"))
        host = "192.168.1.3"
        assertEquals(500, command("SetAVTransportURI", "<CurrentURI>$first</CurrentURI>"))
        assertEquals(500, command("SetNextAVTransportURI", "<NextURI>$first</NextURI>"))
        assertEquals(DlnaTransportState.PLAYING, backend.state)
        backend.triggerCompletion()
        assertEquals(DlnaTransportState.STOPPED, backend.state)
        assertEquals(500, command("Play"))
        assertEquals(200, command("SetAVTransportURI", "<CurrentURI>$next</CurrentURI>"))
        assertEquals(200, command("Play"))
        assertEquals(listOf(first, next), backend.playedUris)
    }

    @Test fun playStartsReplacementTrackAndResumesUnchangedTrack() {
        val backend = FakeBackend()
        val handler = DlnaProtocolHandler("test", backend = backend, httpHost = httpHost)
        fun command(action: String, body: String = "") {
            val request = soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, action, body)
            assertEquals(200, handler.handle(request).statusCode)
        }
        val first = "http://192.168.1.2/one.wav"
        val next = "http://192.168.1.2/two.wav"
        command("SetAVTransportURI", "<CurrentURI>$first</CurrentURI>")
        command("Play")
        command("Pause")
        command("SetAVTransportURI", "<CurrentURI>$next</CurrentURI>")
        command("Play")
        assertEquals(DlnaTransportState.PLAYING, backend.state)
        command("Pause")
        assertEquals(DlnaTransportState.PAUSED_PLAYBACK, backend.state)
        command("Play")
        assertEquals(DlnaTransportState.PLAYING, backend.state)
        assertEquals(listOf(first, next), backend.playedUris)
    }

    @Test fun deviceDescriptionAndScpdDocumentsAreSelfConsistent() {
        val backend = FakeBackend()
        val handler = DlnaProtocolHandler("11111111-2222-3333-4444-555555555555", "Echo Muse", backend, httpHost)

        val desc = handler.handle(DlnaHttpRequest("GET", "/description.xml", emptyMap(), ""))
        assertEquals(200, desc.statusCode)
        assertTrue(desc.body.contains("<UDN>uuid:11111111-2222-3333-4444-555555555555</UDN>"))
        assertTrue(desc.body.contains(DlnaProtocolHandler.DEVICE_TYPE))

        val scpdPaths = listOf("/scpd/AVTransport.xml", "/scpd/RenderingControl.xml", "/scpd/ConnectionManager.xml")
        for (path in scpdPaths) {
            val res = handler.handle(DlnaHttpRequest("GET", path, emptyMap(), ""))
            assertEquals(200, res.statusCode)
            val declaredVars = Regex("<stateVariable[^>]*><name>([^<]+)</name>").findAll(res.body)
                .map { it.groupValues[1] }.toSet()
            val referencedVars = Regex("<relatedStateVariable>([^<]+)</relatedStateVariable>").findAll(res.body)
                .map { it.groupValues[1] }.toSet()
            assertTrue("Missing state vars in $path: ${referencedVars - declaredVars}", declaredVars.containsAll(referencedVars))
        }
    }

    @Test fun avTransportPlaybackLifecycleNextTrackAndGenaEvents() {
        val backend = FakeBackend()
        val events = mutableListOf<Triple<String, Long, String>>()
        val handler = DlnaProtocolHandler("udn-1", "Echo Muse", backend, httpHost) { service, _, _, seq, xml ->
            events.add(Triple(service, seq, xml))
        }

        // Subscribe to AVTransport events
        val sub = handler.handle(DlnaHttpRequest(
            method = "SUBSCRIBE",
            path = "/evt/AVTransport",
            headers = mapOf("callback" to "<http://192.168.1.10:8095/notify>", "nt" to "upnp:event"),
            body = "",
        ))
        assertEquals(200, sub.statusCode)
        val sid = sub.headers["SID"]!!
        assertTrue(sid.startsWith("uuid:"))
        assertEquals(1, events.size)
        assertEquals(0L, events[0].second)

        // Reject unsafe non-HTTP URI schemes
        val badUri = handler.handle(soap(
            "/ctl/AVTransport",
            DlnaProtocolHandler.SERVICE_AV_TRANSPORT,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>file:///etc/passwd</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>",
        ))
        assertEquals(500, badUri.statusCode)

        // Set URI and play
        val setUri = handler.handle(soap(
            "/ctl/AVTransport",
            DlnaProtocolHandler.SERVICE_AV_TRANSPORT,
            "SetAVTransportURI",
            "<InstanceID>0</InstanceID><CurrentURI>http://192.168.1.2:8097/stream.flac?a=1&amp;b=2</CurrentURI><CurrentURIMetaData></CurrentURIMetaData>",
        ))
        assertEquals(200, setUri.statusCode)

        val play = handler.handle(soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, "Play", "<InstanceID>0</InstanceID><Speed>1</Speed>"))
        assertEquals(200, play.statusCode)
        assertEquals(listOf("http://192.168.1.2:8097/stream.flac?a=1&b=2"), backend.playedUris)

        val info = handler.handle(soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, "GetTransportInfo"))
        assertTrue(info.body.contains("<CurrentTransportState>PLAYING</CurrentTransportState>"))

        // Voice call pause & resume
        assertTrue(handler.pauseForVoiceCall())
        assertEquals(DlnaTransportState.PAUSED_PLAYBACK, backend.state)
        handler.resumeAfterVoiceCall()
        assertEquals(DlnaTransportState.PLAYING, backend.state)

        // Queue next URI and simulate track completion -> auto-advances to next URI
        handler.handle(soap(
            "/ctl/AVTransport",
            DlnaProtocolHandler.SERVICE_AV_TRANSPORT,
            "SetNextAVTransportURI",
            "<InstanceID>0</InstanceID><NextURI>http://192.168.1.2:8097/next.flac</NextURI><NextURIMetaData></NextURIMetaData>",
        ))
        backend.triggerCompletion()
        assertEquals(listOf("http://192.168.1.2:8097/stream.flac?a=1&b=2", "http://192.168.1.2:8097/next.flac"), backend.playedUris)

        // Position formatting & seek
        val pos = handler.handle(soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, "GetPositionInfo"))
        assertTrue(pos.body.contains("<RelTime>0:00:42</RelTime>"))
        assertTrue(pos.body.contains("<TrackDuration>0:03:05</TrackDuration>"))
        handler.handle(soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, "Seek", "<Unit>REL_TIME</Unit><Target>0:01:30</Target>"))
        assertEquals(90_000, backend.seekedMs)

        // Unsubscribe stops future events
        val beforeUnsub = events.size
        handler.handle(DlnaHttpRequest("UNSUBSCRIBE", "/evt/AVTransport", mapOf("sid" to sid), ""))
        handler.handle(soap("/ctl/AVTransport", DlnaProtocolHandler.SERVICE_AV_TRANSPORT, "Stop"))
        assertEquals(DlnaTransportState.STOPPED, backend.state)
        assertEquals(beforeUnsub, events.size)
    }

    @Test fun renderingControlVolumeMuteAndConnectionManagerProtocols() {
        val backend = FakeBackend()
        val handler = DlnaProtocolHandler("udn-2", "Echo Muse", backend, httpHost)

        handler.handle(soap("/ctl/RenderingControl", DlnaProtocolHandler.SERVICE_RENDERING_CONTROL, "SetVolume", "<DesiredVolume>35</DesiredVolume>"))
        assertEquals(35, backend.volume)
        val vol = handler.handle(soap("/ctl/RenderingControl", DlnaProtocolHandler.SERVICE_RENDERING_CONTROL, "GetVolume"))
        assertTrue(vol.body.contains("<CurrentVolume>35</CurrentVolume>"))

        handler.handle(soap("/ctl/RenderingControl", DlnaProtocolHandler.SERVICE_RENDERING_CONTROL, "SetMute", "<DesiredMute>1</DesiredMute>"))
        assertTrue(backend.mutedState)
        handler.handle(soap("/ctl/RenderingControl", DlnaProtocolHandler.SERVICE_RENDERING_CONTROL, "SetMute", "<DesiredMute>0</DesiredMute>"))
        assertFalse(backend.mutedState)

        val proto = handler.handle(soap("/ctl/ConnectionManager", DlnaProtocolHandler.SERVICE_CONNECTION_MANAGER, "GetProtocolInfo"))
        assertTrue(proto.body.contains("audio/flac"))
        assertTrue(proto.body.contains("audio/mpeg"))
    }

    @Test fun ssdpResponsesMatchTargetAndAliveMessages() {
        val handler = DlnaProtocolHandler("udn-3", "Echo Muse", FakeBackend(), httpHost)
        val all = handler.buildSsdpResponses("ssdp:all", "http://192.168.1.50:49152/description.xml")
        assertEquals(6, all.size)
        val single = handler.buildSsdpResponses(DlnaProtocolHandler.DEVICE_TYPE, "http://192.168.1.50:49152/description.xml")
        assertEquals(1, single.size)
        assertTrue(single[0].contains("LOCATION: http://192.168.1.50:49152/description.xml"))
        assertTrue(handler.buildSsdpResponses("urn:schemas-upnp-org:device:Other:1", "http://192.168.1.50:49152/description.xml").isEmpty())

        val alive = handler.buildSsdpNotifyMessages("http://192.168.1.50:49152/description.xml", alive = true)
        assertEquals(6, alive.size)
        assertTrue(alive.all { it.contains("NTS: ssdp:alive") })
    }
}
