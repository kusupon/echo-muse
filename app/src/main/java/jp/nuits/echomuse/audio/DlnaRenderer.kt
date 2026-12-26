package jp.nuits.echomuse.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.wifi.WifiManager
import android.security.NetworkSecurityPolicy
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

internal enum class DlnaTransportState(val wire: String) {
    STOPPED("STOPPED"),
    TRANSITIONING("TRANSITIONING"),
    PLAYING("PLAYING"),
    PAUSED_PLAYBACK("PAUSED_PLAYBACK"),
}

internal interface DlnaAudioBackend {
    var onStateChanged: ((DlnaTransportState) -> Unit)?
    var onTrackCompleted: (() -> Unit)?

    val state: DlnaTransportState
    fun playUri(uri: String, startPaused: Boolean = false)
    fun resume(): Boolean
    fun pause(): Boolean
    fun stop()
    fun seekTo(ms: Int)
    fun positionMs(): Int
    fun durationMs(): Int
    fun getVolumePercent(): Int
    fun setVolumePercent(percent: Int)
    fun isMuted(): Boolean
    fun setMuted(muted: Boolean)
    fun release()
}

internal class AndroidDlnaAudioBackend(private val context: Context) : DlnaAudioBackend {
    override var onStateChanged: ((DlnaTransportState) -> Unit)? = null
    override var onTrackCompleted: (() -> Unit)? = null

    private val lock = Any()
    private var player: MediaPlayer? = null
    private var waveSource: DlnaWaveSource? = null
    private var prepared = false
    private var currentState: DlnaTransportState = DlnaTransportState.STOPPED
    private var muted = false
    private var savedVolumeBeforeMute: Int? = null
    private var loadedUri: String? = null

    override val state: DlnaTransportState
        get() = synchronized(lock) { currentState }

    private fun audioManager(): AudioManager? =
        context.getSystemService(AudioManager::class.java)

    private fun updateStateLocked(next: DlnaTransportState) {
        if (currentState == next) return
        currentState = next
        val cb = onStateChanged
        cb?.invoke(next)
    }

    private fun releasePlayerLocked() {
        val old = player
        player = null
        prepared = false
        loadedUri = null
        waveSource?.close()
        waveSource = null
        // release() also stops playback and is valid while preparing or after a decoder error.
        if (old != null) runCatching { old.release() }
    }

    override fun playUri(uri: String, startPaused: Boolean) {
        if (uri.startsWith("http://", ignoreCase = true)) {
            val host = android.net.Uri.parse(uri).host
            if (host.isNullOrBlank() || !NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)) {
                Log.w(TAG, "DLNA HTTP stream blocked by network policy. Check dlnaHttpHost.")
                stop()
                return
            }
        }
        val mp = MediaPlayer()
        synchronized(lock) {
            releasePlayerLocked()
            player = mp
            loadedUri = uri
            prepared = false
            updateStateLocked(if (startPaused) DlnaTransportState.PAUSED_PLAYBACK else DlnaTransportState.TRANSITIONING)
        }
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            if (android.net.Uri.parse(uri).path?.endsWith(".wav", ignoreCase = true) == true) {
                synchronized(lock) {
                    if (player !== mp) return
                    val source = DlnaWaveSource(uri)
                    waveSource = source
                    mp.setDataSource(source)
                }
            } else {
                mp.setDataSource(uri)
            }
            mp.setOnPreparedListener { ready ->
                synchronized(lock) {
                    if (player !== ready) return@setOnPreparedListener
                    prepared = true
                    if (currentState == DlnaTransportState.PAUSED_PLAYBACK) return@setOnPreparedListener
                    runCatching {
                        ready.start()
                        updateStateLocked(DlnaTransportState.PLAYING)
                    }.onFailure { err ->
                        Log.w(TAG, "DLNA MediaPlayer start failed: ${err.message}")
                        stop()
                    }
                }
            }
            mp.setOnCompletionListener { done ->
                var notifyComplete = false
                synchronized(lock) {
                    if (player === done) {
                        prepared = false
                        updateStateLocked(DlnaTransportState.STOPPED)
                        notifyComplete = true
                    }
                }
                if (notifyComplete) onTrackCompleted?.invoke()
            }
            mp.setOnErrorListener { failed, what, extra ->
                Log.w(TAG, "DLNA MediaPlayer error what=$what extra=$extra")
                synchronized(lock) {
                    if (player === failed) {
                        releasePlayerLocked()
                        updateStateLocked(DlnaTransportState.STOPPED)
                    }
                }
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.w(TAG, "DLNA MediaPlayer prepare failed: ${e.message}")
            synchronized(lock) {
                if (player === mp) {
                    releasePlayerLocked()
                    updateStateLocked(DlnaTransportState.STOPPED)
                }
            }
        }
    }

    override fun resume(): Boolean {
        synchronized(lock) {
            val mp = player ?: return false
            if (!prepared) {
                if (currentState != DlnaTransportState.PAUSED_PLAYBACK) return false
                updateStateLocked(DlnaTransportState.TRANSITIONING)
                return true
            }
            return runCatching {
                mp.start()
                updateStateLocked(DlnaTransportState.PLAYING)
                true
            }.getOrDefault(false)
        }
    }

    override fun pause(): Boolean {
        synchronized(lock) {
            val mp = player ?: return false
            if (!prepared && currentState == DlnaTransportState.TRANSITIONING) {
                updateStateLocked(DlnaTransportState.PAUSED_PLAYBACK)
                return true
            }
            if (!prepared || currentState != DlnaTransportState.PLAYING) return false
            return runCatching {
                mp.pause()
                updateStateLocked(DlnaTransportState.PAUSED_PLAYBACK)
                true
            }.getOrDefault(false)
        }
    }

    override fun stop() {
        synchronized(lock) {
            releasePlayerLocked()
            updateStateLocked(DlnaTransportState.STOPPED)
        }
    }

    override fun seekTo(ms: Int) {
        synchronized(lock) {
            val mp = player ?: return
            if (!prepared) return
            runCatching { mp.seekTo(ms.coerceAtLeast(0)) }
        }
    }

    override fun positionMs(): Int = synchronized(lock) {
        val mp = player ?: return 0
        if (!prepared) return 0
        runCatching { mp.currentPosition.coerceAtLeast(0) }.getOrDefault(0)
    }

    override fun durationMs(): Int = synchronized(lock) {
        val mp = player ?: return 0
        if (!prepared || waveSource?.unknownDuration == true) return 0
        runCatching { mp.duration.coerceAtLeast(0) }.getOrDefault(0)
    }

    override fun getVolumePercent(): Int {
        val audio = audioManager() ?: return 50
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return 0
        val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((cur * 100.0) / max).roundToInt().coerceIn(0, 100)
    }

    override fun setVolumePercent(percent: Int) {
        val audio = audioManager() ?: return
        if (audio.isVolumeFixed) return
        val clamped = percent.coerceIn(0, 100)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (max <= 0) return
        val level = ((clamped * max) / 100.0).roundToInt().coerceIn(0, max)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0) }
        synchronized(lock) {
            if (clamped > 0) {
                muted = false
                savedVolumeBeforeMute = null
            }
        }
    }

    override fun isMuted(): Boolean = synchronized(lock) {
        muted || getVolumePercent() == 0
    }

    override fun setMuted(muted: Boolean) {
        synchronized(lock) {
            if (this.muted == muted) return
            this.muted = muted
            if (muted) {
                savedVolumeBeforeMute = getVolumePercent().takeIf { it > 0 }
                setVolumePercent(0)
            } else {
                val restore = savedVolumeBeforeMute
                savedVolumeBeforeMute = null
                if (restore != null) setVolumePercent(restore)
            }
        }
    }

    override fun release() {
        stop()
    }

    companion object {
        private const val TAG = "EchoMuseDlna"
    }
}

internal data class DlnaHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
)

internal data class DlnaHttpResponse(
    val statusCode: Int,
    val statusText: String,
    val contentType: String = "text/xml; charset=\"utf-8\"",
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
)

internal class DlnaProtocolHandler(
    val udn: String,
    val friendlyName: String = "Echo Muse",
    private val backend: DlnaAudioBackend,
    private val notifyCallback: (service: String, callbackUrl: String, sid: String, seq: Long, lastChangeXml: String) -> Unit = { _, _, _, _, _ -> },
) {
    private data class Subscription(
        val sid: String,
        val service: String,
        val callbackUrl: String,
        var expiresAtMs: Long,
        var seq: Long = 0L,
    )

    private val stateLock = Any()
    private var currentUri = ""
    private var currentMeta = ""
    private var nextUri = ""
    private var nextMeta = ""
    private var pausedSkip: (() -> Boolean)? = null
    private var uriReplaced = false
    private val subscriptions = ConcurrentHashMap<String, Subscription>()

    init {
        backend.onStateChanged = { emitAvTransportEvent() }
        backend.onTrackCompleted = { handleTrackCompleted() }
    }

    private fun handleTrackCompleted() {
        val queued = synchronized(stateLock) {
            if (nextUri.isNotEmpty()) {
                currentUri = nextUri
                currentMeta = nextMeta
                nextUri = ""
                nextMeta = ""
                currentUri
            } else {
                null
            }
        }
        if (queued != null) {
            backend.playUri(queued)
        }
        emitAvTransportEvent()
    }

    fun holdLocalSkip(claim: () -> Boolean) {
        if (backend.state != DlnaTransportState.PAUSED_PLAYBACK) return
        synchronized(stateLock) { pausedSkip = claim }
    }

    fun pauseForVoiceCall(): Boolean {
        val paused = backend.pause()
        if (paused) emitAvTransportEvent()
        return paused
    }

    fun resumeAfterVoiceCall() {
        if (backend.resume()) emitAvTransportEvent()
    }

    fun handle(req: DlnaHttpRequest): DlnaHttpResponse {
        val cleanPath = req.path.substringBefore('?')
        return when (req.method.uppercase(Locale.US)) {
            "GET", "HEAD" -> handleGet(cleanPath, headOnly = req.method.equals("HEAD", ignoreCase = true))
            "POST" -> handlePost(cleanPath, req)
            "SUBSCRIBE" -> handleSubscribe(cleanPath, req)
            "UNSUBSCRIBE" -> handleUnsubscribe(req)
            else -> DlnaHttpResponse(405, "Method Not Allowed", "text/plain", body = "Method Not Allowed")
        }
    }

    private fun handleGet(path: String, headOnly: Boolean): DlnaHttpResponse {
        val xml = when (path) {
            "/description.xml" -> deviceDescriptionXml()
            "/scpd/AVTransport.xml" -> AV_TRANSPORT_SCPD
            "/scpd/RenderingControl.xml" -> RENDERING_CONTROL_SCPD
            "/scpd/ConnectionManager.xml" -> CONNECTION_MANAGER_SCPD
            else -> return DlnaHttpResponse(404, "Not Found", "text/plain", body = "Not Found")
        }
        return DlnaHttpResponse(200, "OK", "text/xml; charset=\"utf-8\"", body = if (headOnly) "" else xml)
    }

    private fun handlePost(path: String, req: DlnaHttpRequest): DlnaHttpResponse {
        val rawAction = req.headers["soapaction"]?.trim()?.trim('"') ?: ""
        val action = rawAction.substringAfter('#', "")
        return when (path) {
            "/ctl/AVTransport" -> handleAvTransport(action, req.body)
            "/ctl/RenderingControl" -> handleRenderingControl(action, req.body)
            "/ctl/ConnectionManager" -> handleConnectionManager(action)
            else -> DlnaHttpResponse(404, "Not Found", "text/plain", body = "Not Found")
        }
    }

    private fun handleAvTransport(action: String, body: String): DlnaHttpResponse {
        val ns = SERVICE_AV_TRANSPORT
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = extractXmlTag(body, "CurrentURI").trim()
                val meta = extractXmlTag(body, "CurrentURIMetaData")
                if (uri.isNotEmpty() && !isAllowedMediaUri(uri)) {
                    return soapFault(716, "Resource not found")
                }
                synchronized(stateLock) {
                    currentUri = uri
                    currentMeta = meta
                    uriReplaced = true
                }
                if (uri.isEmpty()) backend.stop()
                emitAvTransportEvent()
                soapResponse(ns, action, "")
            }
            "SetNextAVTransportURI" -> {
                val uri = extractXmlTag(body, "NextURI").trim()
                val meta = extractXmlTag(body, "NextURIMetaData")
                if (uri.isNotEmpty() && !isAllowedMediaUri(uri)) {
                    return soapFault(716, "Resource not found")
                }
                synchronized(stateLock) {
                    nextUri = uri
                    nextMeta = meta
                }
                emitAvTransportEvent()
                soapResponse(ns, action, "")
            }
            "Play" -> {
                val replaced: Boolean
                val claim: (() -> Boolean)?
                val uri = synchronized(stateLock) {
                    replaced = uriReplaced
                    uriReplaced = false
                    claim = pausedSkip
                    pausedSkip = null
                    currentUri
                }
                if (!replaced && backend.state == DlnaTransportState.PAUSED_PLAYBACK && backend.resume()) {
                    emitAvTransportEvent()
                    soapResponse(ns, action, "")
                } else if (uri.isNotEmpty()) {
                    // A skip replaces the URI, whereas a normal Play resumes the loaded track.
                    backend.playUri(uri, startPaused = replaced && claim?.invoke() == true)
                    emitAvTransportEvent()
                    soapResponse(ns, action, "")
                } else {
                    soapFault(701, "Transition not available")
                }
            }
            "Pause" -> {
                backend.pause()
                emitAvTransportEvent()
                soapResponse(ns, action, "")
            }
            "Stop" -> {
                backend.stop()
                emitAvTransportEvent()
                soapResponse(ns, action, "")
            }
            "Seek" -> {
                val target = extractXmlTag(body, "Target").trim()
                parseUpnpTimeMs(target)?.let { backend.seekTo(it) }
                soapResponse(ns, action, "")
            }
            "GetTransportInfo" -> soapResponse(
                ns,
                action,
                "<CurrentTransportState>${backend.state.wire}</CurrentTransportState>" +
                    "<CurrentTransportStatus>OK</CurrentTransportStatus>" +
                    "<CurrentSpeed>1</CurrentSpeed>",
            )
            "GetPositionInfo" -> {
                val (uri, meta) = synchronized(stateLock) { currentUri to currentMeta }
                val dur = formatUpnpTime(backend.durationMs())
                val pos = formatUpnpTime(backend.positionMs())
                soapResponse(
                    ns,
                    action,
                    "<Track>${if (uri.isEmpty()) 0 else 1}</Track>" +
                        "<TrackDuration>$dur</TrackDuration>" +
                        "<TrackMetaData>${escapeXml(meta)}</TrackMetaData>" +
                        "<TrackURI>${escapeXml(uri)}</TrackURI>" +
                        "<RelTime>$pos</RelTime>" +
                        "<AbsTime>$pos</AbsTime>" +
                        "<RelCount>2147483647</RelCount>" +
                        "<AbsCount>2147483647</AbsCount>",
                )
            }
            "GetMediaInfo" -> {
                val (uri, meta, nUri, nMeta) = synchronized(stateLock) {
                    Quad(currentUri, currentMeta, nextUri, nextMeta)
                }
                val dur = formatUpnpTime(backend.durationMs())
                soapResponse(
                    ns,
                    action,
                    "<NrTracks>${if (uri.isEmpty()) 0 else 1}</NrTracks>" +
                        "<MediaDuration>$dur</MediaDuration>" +
                        "<CurrentURI>${escapeXml(uri)}</CurrentURI>" +
                        "<CurrentURIMetaData>${escapeXml(meta)}</CurrentURIMetaData>" +
                        "<NextURI>${escapeXml(nUri)}</NextURI>" +
                        "<NextURIMetaData>${escapeXml(nMeta)}</NextURIMetaData>" +
                        "<PlayMedium>NETWORK</PlayMedium>" +
                        "<RecordMedium>NOT_IMPLEMENTED</RecordMedium>" +
                        "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>",
                )
            }
            "GetTransportSettings" -> soapResponse(
                ns,
                action,
                "<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>",
            )
            "GetCurrentTransportActions" -> soapResponse(
                ns,
                action,
                "<Actions>Play,Pause,Stop,Seek</Actions>",
            )
            "GetDeviceCapabilities" -> soapResponse(
                ns,
                action,
                "<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>",
            )
            else -> soapFault(401, "Invalid Action")
        }
    }

    private fun handleRenderingControl(action: String, body: String): DlnaHttpResponse {
        val ns = SERVICE_RENDERING_CONTROL
        return when (action) {
            "GetVolume" -> soapResponse(ns, action, "<CurrentVolume>${backend.getVolumePercent()}</CurrentVolume>")
            "SetVolume" -> {
                val desired = extractXmlTag(body, "DesiredVolume").trim().toIntOrNull()
                    ?: return soapFault(402, "Invalid Args")
                backend.setVolumePercent(desired)
                emitRenderingEvent()
                soapResponse(ns, action, "")
            }
            "GetMute" -> soapResponse(ns, action, "<CurrentMute>${if (backend.isMuted()) 1 else 0}</CurrentMute>")
            "SetMute" -> {
                val raw = extractXmlTag(body, "DesiredMute").trim()
                val mute = raw == "1" || raw.equals("true", ignoreCase = true)
                backend.setMuted(mute)
                emitRenderingEvent()
                soapResponse(ns, action, "")
            }
            "ListPresets" -> soapResponse(ns, action, "<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>")
            "SelectPreset" -> soapResponse(ns, action, "")
            else -> soapFault(401, "Invalid Action")
        }
    }

    private fun handleConnectionManager(action: String): DlnaHttpResponse {
        val ns = SERVICE_CONNECTION_MANAGER
        return when (action) {
            "GetProtocolInfo" -> soapResponse(
                ns,
                action,
                "<Source></Source><Sink>${escapeXml(SINK_PROTOCOLS)}</Sink>",
            )
            "GetCurrentConnectionIDs" -> soapResponse(ns, action, "<ConnectionIDs>0</ConnectionIDs>")
            "GetCurrentConnectionInfo" -> soapResponse(
                ns,
                action,
                "<RcsID>0</RcsID><AVTransportID>0</AVTransportID><ProtocolInfo></ProtocolInfo>" +
                    "<PeerConnectionManager></PeerConnectionManager><PeerConnectionID>-1</PeerConnectionID>" +
                    "<Direction>Input</Direction><Status>OK</Status>",
            )
            else -> soapFault(401, "Invalid Action")
        }
    }

    private fun handleSubscribe(path: String, req: DlnaHttpRequest): DlnaHttpResponse {
        val service = when (path) {
            "/evt/AVTransport" -> "AVTransport"
            "/evt/RenderingControl" -> "RenderingControl"
            "/evt/ConnectionManager" -> "ConnectionManager"
            else -> return DlnaHttpResponse(404, "Not Found", "text/plain", body = "Not Found")
        }
        val existingSid = req.headers["sid"]?.trim()
        val now = System.currentTimeMillis()
        val ttlMs = 1_800_000L
        if (!existingSid.isNullOrEmpty()) {
            val sub = subscriptions[existingSid] ?: return DlnaHttpResponse(412, "Precondition Failed", "text/plain")
            sub.expiresAtMs = now + ttlMs
            return DlnaHttpResponse(200, "OK", "text/plain", mapOf("SID" to sub.sid, "TIMEOUT" to "Second-1800"))
        }
        val callbackHeader = req.headers["callback"] ?: return DlnaHttpResponse(412, "Precondition Failed", "text/plain")
        val callbackUrl = Regex("<(https?://[^>]+)>").find(callbackHeader)?.groupValues?.get(1)
            ?: return DlnaHttpResponse(412, "Precondition Failed", "text/plain")
        val sid = "uuid:${UUID.randomUUID()}"
        val sub = Subscription(sid, service, callbackUrl, now + ttlMs, 0L)
        subscriptions[sid] = sub
        val initialEvent = when (service) {
            "AVTransport" -> buildAvTransportLastChange()
            "RenderingControl" -> buildRenderingLastChange()
            else -> ""
        }
        if (initialEvent.isNotEmpty()) {
            val seq = synchronized(sub) { sub.seq++ }
            notifyCallback(service, sub.callbackUrl, sub.sid, seq, initialEvent)
        }
        return DlnaHttpResponse(200, "OK", "text/plain", mapOf("SID" to sid, "TIMEOUT" to "Second-1800"))
    }

    private fun handleUnsubscribe(req: DlnaHttpRequest): DlnaHttpResponse {
        val sid = req.headers["sid"]?.trim()
        if (!sid.isNullOrEmpty()) subscriptions.remove(sid)
        return DlnaHttpResponse(200, "OK", "text/plain")
    }

    fun emitAvTransportEvent() {
        val xml = buildAvTransportLastChange()
        broadcastEvent("AVTransport", xml)
    }

    fun emitRenderingEvent() {
        val xml = buildRenderingLastChange()
        broadcastEvent("RenderingControl", xml)
    }

    private fun broadcastEvent(service: String, lastChange: String) {
        val now = System.currentTimeMillis()
        val expired = mutableListOf<String>()
        subscriptions.forEach { (sid, sub) ->
            if (sub.expiresAtMs < now) {
                expired.add(sid)
            } else if (sub.service == service) {
                val seq = synchronized(sub) { sub.seq++ }
                notifyCallback(service, sub.callbackUrl, sid, seq, lastChange)
            }
        }
        expired.forEach { subscriptions.remove(it) }
    }

    fun buildAvTransportLastChange(): String {
        val (uri, meta) = synchronized(stateLock) { currentUri to currentMeta }
        val dur = formatUpnpTime(backend.durationMs())
        val inner = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/AVT/">""" +
            """<InstanceID val="0">""" +
            """<TransportState val="${backend.state.wire}"/>""" +
            """<TransportStatus val="OK"/>""" +
            """<CurrentPlayMode val="NORMAL"/>""" +
            """<TransportPlaySpeed val="1"/>""" +
            """<AVTransportURI val="${escapeXml(uri)}"/>""" +
            """<AVTransportURIMetaData val="${escapeXml(meta)}"/>""" +
            """<CurrentTrackURI val="${escapeXml(uri)}"/>""" +
            """<CurrentTrackMetaData val="${escapeXml(meta)}"/>""" +
            """<CurrentTrackDuration val="$dur"/>""" +
            """<CurrentMediaDuration val="$dur"/>""" +
            """<CurrentTransportActions val="Play,Pause,Stop,Seek"/>""" +
            """</InstanceID></Event>"""
        return """<?xml version="1.0" encoding="utf-8"?>""" +
            """<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">""" +
            """<e:property><LastChange>${escapeXml(inner)}</LastChange></e:property>""" +
            """</e:propertyset>"""
    }

    fun buildRenderingLastChange(): String {
        val inner = """<Event xmlns="urn:schemas-upnp-org:metadata-1-0/RCS/">""" +
            """<InstanceID val="0">""" +
            """<Volume channel="Master" val="${backend.getVolumePercent()}"/>""" +
            """<Mute channel="Master" val="${if (backend.isMuted()) 1 else 0}"/>""" +
            """</InstanceID></Event>"""
        return """<?xml version="1.0" encoding="utf-8"?>""" +
            """<e:propertyset xmlns:e="urn:schemas-upnp-org:event-1-0">""" +
            """<e:property><LastChange>${escapeXml(inner)}</LastChange></e:property>""" +
            """</e:propertyset>"""
    }

    fun deviceDescriptionXml(): String = """<?xml version="1.0" encoding="utf-8"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <device>
    <deviceType>$DEVICE_TYPE</deviceType>
    <friendlyName>${escapeXml(friendlyName)}</friendlyName>
    <manufacturer>Echo Muse</manufacturer>
    <modelName>Echo Show 5</modelName>
    <modelNumber>1.0</modelNumber>
    <UDN>uuid:$udn</UDN>
    <serviceList>
      <service>
        <serviceType>$SERVICE_AV_TRANSPORT</serviceType>
        <serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>
        <SCPDURL>/scpd/AVTransport.xml</SCPDURL>
        <controlURL>/ctl/AVTransport</controlURL>
        <eventSubURL>/evt/AVTransport</eventSubURL>
      </service>
      <service>
        <serviceType>$SERVICE_RENDERING_CONTROL</serviceType>
        <serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>
        <SCPDURL>/scpd/RenderingControl.xml</SCPDURL>
        <controlURL>/ctl/RenderingControl</controlURL>
        <eventSubURL>/evt/RenderingControl</eventSubURL>
      </service>
      <service>
        <serviceType>$SERVICE_CONNECTION_MANAGER</serviceType>
        <serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>
        <SCPDURL>/scpd/ConnectionManager.xml</SCPDURL>
        <controlURL>/ctl/ConnectionManager</controlURL>
        <eventSubURL>/evt/ConnectionManager</eventSubURL>
      </service>
    </serviceList>
  </device>
</root>"""

    fun ssdpTargets(): List<Pair<String, String>> = listOf(
        "upnp:rootdevice" to "uuid:$udn::upnp:rootdevice",
        "uuid:$udn" to "uuid:$udn",
        DEVICE_TYPE to "uuid:$udn::$DEVICE_TYPE",
        SERVICE_AV_TRANSPORT to "uuid:$udn::$SERVICE_AV_TRANSPORT",
        SERVICE_RENDERING_CONTROL to "uuid:$udn::$SERVICE_RENDERING_CONTROL",
        SERVICE_CONNECTION_MANAGER to "uuid:$udn::$SERVICE_CONNECTION_MANAGER",
    )

    fun buildSsdpResponses(searchTarget: String, locationUrl: String): List<String> {
        val st = searchTarget.trim()
        val matched = if (st.equals("ssdp:all", ignoreCase = true)) {
            ssdpTargets()
        } else {
            ssdpTargets().filter { it.first.equals(st, ignoreCase = true) }
        }
        if (matched.isEmpty()) return emptyList()
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC))
        return matched.map { (target, usn) ->
            "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "DATE: $date\r\n" +
                "EXT:\r\n" +
                "LOCATION: $locationUrl\r\n" +
                "SERVER: Android/11 UPnP/1.0 EchoMuse/1.0\r\n" +
                "ST: $target\r\n" +
                "USN: $usn\r\n\r\n"
        }
    }

    fun buildSsdpNotifyMessages(locationUrl: String, alive: Boolean): List<String> {
        val nts = if (alive) "ssdp:alive" else "ssdp:byebye"
        return ssdpTargets().map { (nt, usn) ->
            buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: 239.255.255.250:1900\r\n")
                if (alive) {
                    append("CACHE-CONTROL: max-age=1800\r\n")
                    append("LOCATION: $locationUrl\r\n")
                    append("SERVER: Android/11 UPnP/1.0 EchoMuse/1.0\r\n")
                }
                append("NT: $nt\r\n")
                append("NTS: $nts\r\n")
                append("USN: $usn\r\n\r\n")
            }
        }
    }

    private fun soapResponse(serviceType: String, action: String, innerXml: String): DlnaHttpResponse {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><u:${action}Response xmlns:u="$serviceType">$innerXml</u:${action}Response></s:Body>""" +
            """</s:Envelope>"""
        return DlnaHttpResponse(200, "OK", "text/xml; charset=\"utf-8\"", body = envelope)
    }

    private fun soapFault(code: Int, description: String): DlnaHttpResponse {
        val envelope = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">""" +
            """<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>""" +
            """<detail><UPnPError xmlns="urn:schemas-upnp-org:control-1-0">""" +
            """<errorCode>$code</errorCode><errorDescription>${escapeXml(description)}</errorDescription>""" +
            """</UPnPError></detail></s:Fault></s:Body></s:Envelope>"""
        return DlnaHttpResponse(500, "Internal Server Error", "text/xml; charset=\"utf-8\"", body = envelope)
    }

    private data class Quad(val a: String, val b: String, val c: String, val d: String)

    companion object {
        const val DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1"
        const val SERVICE_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val SERVICE_RENDERING_CONTROL = "urn:schemas-upnp-org:service:RenderingControl:1"
        const val SERVICE_CONNECTION_MANAGER = "urn:schemas-upnp-org:service:ConnectionManager:1"

        private const val SINK_PROTOCOLS =
            "http-get:*:audio/mpeg:*," +
                "http-get:*:audio/mp3:*," +
                "http-get:*:audio/flac:*," +
                "http-get:*:audio/x-flac:*," +
                "http-get:*:audio/mp4:*," +
                "http-get:*:audio/aac:*," +
                "http-get:*:audio/ogg:*," +
                "http-get:*:audio/wav:*," +
                "http-get:*:audio/x-wav:*," +
                "http-get:*:audio/L16;rate=44100;channels=2:*," +
                "http-get:*:*:*"

        fun isAllowedMediaUri(uri: String): Boolean =
            uri.startsWith("http://", ignoreCase = true) || uri.startsWith("https://", ignoreCase = true)

        fun escapeXml(input: String): String = buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&apos;")
                    else -> append(ch)
                }
            }
        }

        fun unescapeXml(input: String): String = input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")

        fun extractXmlTag(xml: String, tagName: String): String {
            val regex = Regex("<(?:[\\w-]+:)?$tagName(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?$tagName>", setOf(RegexOption.DOT_MATCHES_ALL))
            val match = regex.find(xml) ?: return ""
            return unescapeXml(match.groupValues[1])
        }

        fun formatUpnpTime(ms: Int): String {
            val totalSeconds = (ms.coerceAtLeast(0)) / 1000
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        }

        fun parseUpnpTimeMs(raw: String): Int? {
            val parts = raw.substringBefore('.').split(':')
            if (parts.size != 3) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val s = parts[2].toIntOrNull() ?: return null
            return ((h * 3600L + m * 60L + s) * 1000L).coerceAtLeast(0L).toInt()
        }

        val AV_TRANSPORT_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>SetAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>in</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>in</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetNextAVTransportURI</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NextURI</name><direction>in</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
      <argument><name>NextURIMetaData</name><direction>in</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Play</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Speed</name><direction>in</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Pause</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Stop</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>Seek</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Unit</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekMode</relatedStateVariable></argument>
      <argument><name>Target</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_SeekTarget</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentTransportState</name><direction>out</direction><relatedStateVariable>TransportState</relatedStateVariable></argument>
      <argument><name>CurrentTransportStatus</name><direction>out</direction><relatedStateVariable>TransportStatus</relatedStateVariable></argument>
      <argument><name>CurrentSpeed</name><direction>out</direction><relatedStateVariable>TransportPlaySpeed</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetPositionInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Track</name><direction>out</direction><relatedStateVariable>CurrentTrack</relatedStateVariable></argument>
      <argument><name>TrackDuration</name><direction>out</direction><relatedStateVariable>CurrentTrackDuration</relatedStateVariable></argument>
      <argument><name>TrackMetaData</name><direction>out</direction><relatedStateVariable>CurrentTrackMetaData</relatedStateVariable></argument>
      <argument><name>TrackURI</name><direction>out</direction><relatedStateVariable>CurrentTrackURI</relatedStateVariable></argument>
      <argument><name>RelTime</name><direction>out</direction><relatedStateVariable>RelativeTimePosition</relatedStateVariable></argument>
      <argument><name>AbsTime</name><direction>out</direction><relatedStateVariable>AbsoluteTimePosition</relatedStateVariable></argument>
      <argument><name>RelCount</name><direction>out</direction><relatedStateVariable>RelativeCounterPosition</relatedStateVariable></argument>
      <argument><name>AbsCount</name><direction>out</direction><relatedStateVariable>AbsoluteCounterPosition</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMediaInfo</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>NrTracks</name><direction>out</direction><relatedStateVariable>NumberOfTracks</relatedStateVariable></argument>
      <argument><name>MediaDuration</name><direction>out</direction><relatedStateVariable>CurrentMediaDuration</relatedStateVariable></argument>
      <argument><name>CurrentURI</name><direction>out</direction><relatedStateVariable>AVTransportURI</relatedStateVariable></argument>
      <argument><name>CurrentURIMetaData</name><direction>out</direction><relatedStateVariable>AVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>NextURI</name><direction>out</direction><relatedStateVariable>NextAVTransportURI</relatedStateVariable></argument>
      <argument><name>NextURIMetaData</name><direction>out</direction><relatedStateVariable>NextAVTransportURIMetaData</relatedStateVariable></argument>
      <argument><name>PlayMedium</name><direction>out</direction><relatedStateVariable>PlaybackStorageMedium</relatedStateVariable></argument>
      <argument><name>RecordMedium</name><direction>out</direction><relatedStateVariable>RecordStorageMedium</relatedStateVariable></argument>
      <argument><name>WriteStatus</name><direction>out</direction><relatedStateVariable>RecordMediumWriteStatus</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetTransportSettings</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PlayMode</name><direction>out</direction><relatedStateVariable>CurrentPlayMode</relatedStateVariable></argument>
      <argument><name>RecQualityMode</name><direction>out</direction><relatedStateVariable>CurrentRecordQualityMode</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentTransportActions</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Actions</name><direction>out</direction><relatedStateVariable>CurrentTransportActions</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetDeviceCapabilities</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PlayMedia</name><direction>out</direction><relatedStateVariable>PossiblePlaybackStorageMedia</relatedStateVariable></argument>
      <argument><name>RecMedia</name><direction>out</direction><relatedStateVariable>PossibleRecordStorageMedia</relatedStateVariable></argument>
      <argument><name>RecQualityModes</name><direction>out</direction><relatedStateVariable>PossibleRecordQualityModes</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportState</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentPlayMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>TransportPlaySpeed</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NumberOfTracks</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrack</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentMediaDuration</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTrackURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURI</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>NextAVTransportURIMetaData</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteTimePosition</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RelativeCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>AbsoluteCounterPosition</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PlaybackStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordStorageMedium</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossiblePlaybackStorageMedia</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossibleRecordStorageMedia</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>RecordMediumWriteStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentRecordQualityMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PossibleRecordQualityModes</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>CurrentTransportActions</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekMode</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_SeekTarget</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

        val RENDERING_CONTROL_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentVolume</name><direction>out</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetVolume</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredVolume</name><direction>in</direction><relatedStateVariable>Volume</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>CurrentMute</name><direction>out</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SetMute</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>Channel</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_Channel</relatedStateVariable></argument>
      <argument><name>DesiredMute</name><direction>in</direction><relatedStateVariable>Mute</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>ListPresets</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>CurrentPresetNameList</name><direction>out</direction><relatedStateVariable>PresetNameList</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>SelectPreset</name><argumentList>
      <argument><name>InstanceID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_InstanceID</relatedStateVariable></argument>
      <argument><name>PresetName</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_PresetName</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>LastChange</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>Volume</name><dataType>ui2</dataType><allowedValueRange><minimum>0</minimum><maximum>100</maximum><step>1</step></allowedValueRange></stateVariable>
    <stateVariable sendEvents="no"><name>Mute</name><dataType>boolean</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>PresetNameList</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Channel</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_InstanceID</name><dataType>ui4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_PresetName</name><dataType>string</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""

        val CONNECTION_MANAGER_SCPD = """<?xml version="1.0" encoding="utf-8"?>
<scpd xmlns="urn:schemas-upnp-org:service-1-0">
  <specVersion><major>1</major><minor>0</minor></specVersion>
  <actionList>
    <action><name>GetProtocolInfo</name><argumentList>
      <argument><name>Source</name><direction>out</direction><relatedStateVariable>SourceProtocolInfo</relatedStateVariable></argument>
      <argument><name>Sink</name><direction>out</direction><relatedStateVariable>SinkProtocolInfo</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionIDs</name><argumentList>
      <argument><name>ConnectionIDs</name><direction>out</direction><relatedStateVariable>CurrentConnectionIDs</relatedStateVariable></argument>
    </argumentList></action>
    <action><name>GetCurrentConnectionInfo</name><argumentList>
      <argument><name>ConnectionID</name><direction>in</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
      <argument><name>RcsID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_RcsID</relatedStateVariable></argument>
      <argument><name>AVTransportID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_AVTransportID</relatedStateVariable></argument>
      <argument><name>ProtocolInfo</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ProtocolInfo</relatedStateVariable></argument>
      <argument><name>PeerConnectionManager</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionManager</relatedStateVariable></argument>
      <argument><name>PeerConnectionID</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionID</relatedStateVariable></argument>
      <argument><name>Direction</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_Direction</relatedStateVariable></argument>
      <argument><name>Status</name><direction>out</direction><relatedStateVariable>A_ARG_TYPE_ConnectionStatus</relatedStateVariable></argument>
    </argumentList></action>
  </actionList>
  <serviceStateTable>
    <stateVariable sendEvents="yes"><name>SourceProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>SinkProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="yes"><name>CurrentConnectionIDs</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionStatus</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionManager</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_Direction</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ProtocolInfo</name><dataType>string</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_ConnectionID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_AVTransportID</name><dataType>i4</dataType></stateVariable>
    <stateVariable sendEvents="no"><name>A_ARG_TYPE_RcsID</name><dataType>i4</dataType></stateVariable>
  </serviceStateTable>
</scpd>"""
    }
}

internal class DlnaRenderer(
    private val context: Context,
    private val friendlyName: String = "Echo Muse",
) {
    private val lock = Any()
    @Volatile
    private var running = false
    private var httpServer: ServerSocket? = null
    private var ssdpSocket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var backend: AndroidDlnaAudioBackend? = null
    private var handler: DlnaProtocolHandler? = null
    private var httpThread: Thread? = null
    private var ssdpThread: Thread? = null
    private var scheduler: ScheduledExecutorService? = null
    private var eventExecutor = Executors.newSingleThreadExecutor()
    private var boundPort: Int = 0

    private fun loadOrCreateUdn(): String {
        val prefs = context.getSharedPreferences("dlna_renderer", Context.MODE_PRIVATE)
        val existing = prefs.getString("udn", null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString("udn", created).apply()
        return created
    }

    fun start() {
        synchronized(lock) {
            if (running) return
            running = true
            val udn = loadOrCreateUdn()
            val audio = AndroidDlnaAudioBackend(context.applicationContext)
            backend = audio
            if (eventExecutor.isShutdown) {
                eventExecutor = Executors.newSingleThreadExecutor()
            }
            val protocol = DlnaProtocolHandler(udn, friendlyName, audio) { _, callbackUrl, sid, seq, xml ->
                if (!running) return@DlnaProtocolHandler
                eventExecutor.execute { sendGenaNotify(callbackUrl, sid, seq, xml) }
            }
            handler = protocol

            val server = try {
                ServerSocket(PREFERRED_PORT)
            } catch (_: Exception) {
                runCatching { ServerSocket(0) }.getOrNull()
            }
            if (server == null) {
                Log.w(TAG, "Failed to bind DLNA HTTP server socket")
                running = false
                audio.release()
                backend = null
                handler = null
                return
            }
            httpServer = server
            boundPort = server.localPort

            runCatching {
                val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
                multicastLock = wifi?.createMulticastLock("echomuse-dlna")?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }

            httpThread = Thread({ runHttpLoop(server, protocol) }, "dlna-http").apply {
                isDaemon = true
                start()
            }
            ssdpThread = Thread({ runSsdpLoop(protocol) }, "dlna-ssdp").apply {
                isDaemon = true
                start()
            }
            val sched = Executors.newSingleThreadScheduledExecutor()
            scheduler = sched
            sched.scheduleAtFixedRate({
                if (running) broadcastSsdpNotify(protocol, alive = true)
            }, 1L, 120L, TimeUnit.SECONDS)
            Log.i(TAG, "DLNA renderer started on port $boundPort (udn=$udn)")
        }
    }

    fun stop() {
        val prevHandler: DlnaProtocolHandler?
        synchronized(lock) {
            if (!running) return
            running = false
            prevHandler = handler
            scheduler?.shutdownNow()
            scheduler = null
            runCatching { httpServer?.close() }
            httpServer = null
            runCatching { ssdpSocket?.close() }
            ssdpSocket = null
            runCatching {
                if (multicastLock?.isHeld == true) multicastLock?.release()
            }
            multicastLock = null
            backend?.release()
            backend = null
            handler = null
            httpThread = null
            ssdpThread = null
        }
        if (prevHandler != null) {
            eventExecutor.execute {
                broadcastSsdpNotify(prevHandler, alive = false)
            }
        }
        Log.i(TAG, "DLNA renderer stopped")
    }

    fun holdLocalSkip(claim: () -> Boolean) = handler?.holdLocalSkip(claim)

    fun pauseForVoiceCall(): Boolean = handler?.pauseForVoiceCall() ?: false

    fun resumeAfterVoiceCall() {
        handler?.resumeAfterVoiceCall()
    }

    private fun currentLocationUrl(): String? {
        val ip = findLocalIpv4() ?: return null
        val port = boundPort
        if (port <= 0) return null
        return "http://$ip:$port/description.xml"
    }

    private fun runHttpLoop(server: ServerSocket, protocol: DlnaProtocolHandler) {
        while (running && !server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: SocketException) {
                break
            } catch (e: Exception) {
                if (running) Log.w(TAG, "DLNA HTTP accept error: ${e.message}")
                continue
            }
            Thread({ handleHttpClient(client, protocol) }, "dlna-http-req").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handleHttpClient(socket: Socket, protocol: DlnaProtocolHandler) {
        socket.use { sock ->
            sock.soTimeout = 5_000
            val req = readHttpRequest(BufferedInputStream(sock.getInputStream())) ?: return
            val resp = protocol.handle(req)
            writeHttpResponse(sock.getOutputStream(), resp)
        }
    }

    private fun runSsdpLoop(protocol: DlnaProtocolHandler) {
        val group = InetAddress.getByName(SSDP_ADDR)
        val socket = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(SSDP_PORT))
                joinGroup(group)
                soTimeout = 3_000
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start SSDP listener: ${e.message}")
            return
        }
        synchronized(lock) {
            if (!running) {
                runCatching { socket.close() }
                return
            }
            ssdpSocket = socket
        }
        val buf = ByteArray(2048)
        while (running && !socket.isClosed) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: SocketException) {
                break
            } catch (_: Exception) {
                continue
            }
            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
            if (!text.startsWith("M-SEARCH ", ignoreCase = true)) continue
            val st = text.lineSequence()
                .firstOrNull { it.startsWith("ST:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?: continue
            val location = currentLocationUrl() ?: continue
            val replies = protocol.buildSsdpResponses(st, location)
            for (reply in replies) {
                val bytes = reply.toByteArray(Charsets.UTF_8)
                runCatching {
                    socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
                }
            }
        }
        runCatching { socket.leaveGroup(group) }
        runCatching { socket.close() }
    }

    private fun broadcastSsdpNotify(protocol: DlnaProtocolHandler, alive: Boolean) {
        val location = currentLocationUrl() ?: return
        val group = runCatching { InetAddress.getByName(SSDP_ADDR) }.getOrNull() ?: return
        runCatching {
            DatagramSocket().use { sock ->
                for (msg in protocol.buildSsdpNotifyMessages(location, alive)) {
                    val bytes = msg.toByteArray(Charsets.UTF_8)
                    sock.send(DatagramPacket(bytes, bytes.size, group, SSDP_PORT))
                }
            }
        }
    }

    private fun sendGenaNotify(callbackUrl: String, sid: String, seq: Long, bodyXml: String) {
        runCatching {
            val url = URL(callbackUrl)
            val host = url.host
            val port = if (url.port > 0) url.port else 80
            val path = url.file.ifEmpty { "/" }
            val bodyBytes = bodyXml.toByteArray(Charsets.UTF_8)
            Socket().use { sock ->
                sock.connect(InetSocketAddress(host, port), 3_000)
                sock.soTimeout = 3_000
                val out = sock.getOutputStream()
                val header = "NOTIFY $path HTTP/1.1\r\n" +
                    "HOST: $host:$port\r\n" +
                    "CONTENT-TYPE: text/xml; charset=\"utf-8\"\r\n" +
                    "CONTENT-LENGTH: ${bodyBytes.size}\r\n" +
                    "NT: upnp:event\r\n" +
                    "NTS: upnp:propchange\r\n" +
                    "SID: $sid\r\n" +
                    "SEQ: $seq\r\n" +
                    "CONNECTION: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.UTF_8))
                out.write(bodyBytes)
                out.flush()
            }
        }
    }

    companion object {
        private const val TAG = "EchoMuseDlna"
        private const val PREFERRED_PORT = 49152
        private const val SSDP_ADDR = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val MAX_BODY_BYTES = 256 * 1024

        internal fun findLocalIpv4(): String? {
            val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return null
            var fallback: String? = null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan") || iface.name.startsWith("eth")) return ip
                        if (fallback == null) fallback = ip
                    }
                }
            }
            return fallback
        }

        internal fun readHttpRequest(input: BufferedInputStream): DlnaHttpRequest? {
            val headerBytes = ByteArrayOutputStream()
            var prev3 = 0
            var prev2 = 0
            var prev1 = 0
            while (headerBytes.size() < 16 * 1024) {
                val b = input.read()
                if (b < 0) return null
                headerBytes.write(b)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                prev3 = prev2
                prev2 = prev1
                prev1 = b
            }
            val headerText = headerBytes.toString(Charsets.UTF_8.name())
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(' ') ?: return null
            if (requestLine.size < 2) return null
            val method = requestLine[0]
            val path = requestLine[1]
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
            val bodyBytes = ByteArray(contentLength)
            var read = 0
            while (read < contentLength) {
                val n = input.read(bodyBytes, read, contentLength - read)
                if (n < 0) break
                read += n
            }
            return DlnaHttpRequest(method, path, headers, String(bodyBytes, 0, read, Charsets.UTF_8))
        }

        internal fun writeHttpResponse(out: OutputStream, resp: DlnaHttpResponse) {
            val bodyBytes = resp.body.toByteArray(Charsets.UTF_8)
            val sb = StringBuilder()
            sb.append("HTTP/1.1 ${resp.statusCode} ${resp.statusText}\r\n")
            sb.append("CONTENT-TYPE: ${resp.contentType}\r\n")
            sb.append("CONTENT-LENGTH: ${bodyBytes.size}\r\n")
            sb.append("SERVER: Android/11 UPnP/1.0 EchoMuse/1.0\r\n")
            sb.append("CONNECTION: close\r\n")
            resp.headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
            out.flush()
        }
    }
}
