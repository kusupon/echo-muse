package jp.nuits.echomuse.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

internal class HomeServiceException(val code: String, override val message: String) : IOException(message)

internal class HomeClient(
    private val retryMs: Long = 1_000,
    private val commandTimeoutMs: Long = 10_000,
    private val announcements: HomeAnnouncements? = null,
    private val calendarRefreshMs: Long = 600_000,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
) {
    private val factory by lazy {
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .pingInterval(30, TimeUnit.SECONDS).build()
    }
    suspend fun listEntities(endpoint: String, token: String) =
        fetchEntities(factory, endpoint, token)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(HomeState())
    val state = mutable.asStateFlow()
    private var socket: WebSocket? = null
    private var activeToken: String? = null
    private var timer: Job? = null
    private var refreshJob: Job? = null
    private var discoverDlnaHost = false
    private var discoveryJob: Job? = null
    private var requestCalendarAction: (() -> Unit)? = null
    private var lastCalendarRequestMs = 0L
    private var backoff = retryMs
    private var sequence = 1
    private val requests = mutableMapOf<Int, Pair<String, Job>>()
    private val pendingReplies = mutableMapOf<Int, CompletableDeferred<JSONObject>>()
    private var pausedPlayerIdForCall: String? = null
    private var pausedLocalDlnaForCall: Boolean = false
    private var cachedArtworkKey: String? = null
    private var cachedArtworkBytes: ByteArray? = null

    @Synchronized
    fun refreshCalendarIfStale(minIntervalMs: Long = 30_000L) {
        val action = requestCalendarAction ?: return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastCalendarRequestMs < minIntervalMs) return
        action()
    }

    @Synchronized
    fun stop(reason: Link = Link.UNSET) {
        activeToken = null
        cachedArtworkKey = null
        cachedArtworkBytes = null
        disconnect()
        mutable.value = HomeState(link = reason)
    }

    @Synchronized
    fun setDlnaDiscovery(enabled: Boolean) {
        if (discoverDlnaHost == enabled) return
        discoverDlnaHost = enabled
        discoveryJob?.cancel()
        discoveryJob = null
        mutable.value = mutable.value.copy(dlnaDiscovery = null)
        if (enabled && mutable.value.link == Link.ONLINE) socket?.let(::discoverDlnaSource)
    }

    private fun discoverDlnaSource(webSocket: WebSocket) {
        if (!discoverDlnaHost) return
        discoveryJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val result = try {
                val network = request(JSONObject().put("type", "network"), webSocket)
                DlnaDiscovery(discoverDlnaAddress(network))
            } catch (e: HomeServiceException) {
                DlnaDiscovery(permissionDenied = e.code == "unauthorized")
            }
            synchronized(this@HomeClient) {
                if (socket === webSocket && discoveryJob === coroutineContext[Job]) {
                    mutable.value = mutable.value.copy(dlnaDiscovery = result)
                }
            }
        }
    }

    private fun disconnect() {
        discoveryJob?.cancel()
        discoveryJob = null
        announcements?.interrupt()
        refreshJob?.cancel()
        refreshJob = null
        requestCalendarAction = null
        timer?.cancel()
        timer = null
        socket?.cancel()
        socket = null
        requests.values.forEach { it.second.cancel() }
        requests.clear()
        val offline = HomeServiceException("offline", "Home Assistant is disconnected")
        val interrupted = pendingReplies.values.toList()
        pendingReplies.clear()
        interrupted.forEach { it.completeExceptionally(offline) }
    }

    @Synchronized
    fun updateAppearance(config: HomeConfig) {
        val current = mutable.value
        check(current.config?.endpoint == config.endpoint && current.config.ids == config.ids)
        mutable.value = current.copy(config = config)
    }

    @Synchronized
    fun start(config: HomeConfig, token: String) {
        disconnect()
        cachedArtworkKey = null
        cachedArtworkBytes = null
        activeToken = token
        backoff = retryMs
        mutable.value = HomeState(config, Link.CONNECTING)
        connect(config, token)
    }

    // The socket identity fences out late callbacks from previous settings or retries.
    private fun connect(config: HomeConfig, token: String) {
        sequence = 1
        val listener = object : WebSocketListener() {
            private var authenticated = false
            private var sentCredentials = false
            private var announcementId: Int? = null
            private var calendarRequestId: Int? = null
            private var forecastRequestId: Int? = null
            private var initialized = false

            private fun requestCalendar() {
                val calendarIds = config.calendarIds()
                if (calendarIds.isEmpty()) return
                lastCalendarRequestMs = System.currentTimeMillis()
                val now = clock()
                val start = now.toLocalDate().atStartOfDay(now.zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                val end = now.toLocalDate().plusDays(2).atStartOfDay(now.zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
                val reqId = ++sequence
                calendarRequestId = reqId
                val targetEntity: Any = if (calendarIds.size == 1) calendarIds[0] else JSONArray(calendarIds)
                send(JSONObject()
                    .put("id", reqId)
                    .put("type", "call_service")
                    .put("domain", "calendar")
                    .put("service", "get_events")
                    .put("service_data", JSONObject().put("start_date_time", start).put("end_date_time", end))
                    .put("target", JSONObject().put("entity_id", targetEntity))
                    .put("return_response", true))
            }

            private fun requestForecast() {
                val weatherId = config.ids[Slot.WEATHER] ?: return
                val reqId = ++sequence
                forecastRequestId = reqId
                send(JSONObject()
                    .put("id", reqId)
                    .put("type", "call_service")
                    .put("domain", "weather")
                    .put("service", "get_forecasts")
                    .put("service_data", JSONObject().put("type", "daily"))
                    .put("target", JSONObject().put("entity_id", weatherId))
                    .put("return_response", true))
            }

            private fun startPeriodicRefresh(webSocket: WebSocket) {
                if (config.calendarIds().isEmpty() && config.ids[Slot.WEATHER] == null) return
                refreshJob?.cancel()
                refreshJob = scope.launch {
                    var tick = 0
                    while (true) {
                        delay(calendarRefreshMs)
                        synchronized(this@HomeClient) {
                            if (socket !== webSocket || !authenticated) return@launch
                            requestCalendar()
                            if (++tick % 3 == 0) requestForecast()
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                synchronized(this@HomeClient) {
                    if (socket !== webSocket) return
                    try {
                        val message = JSONObject(text)
                        val id = message.optInt("id", -1)
                        when (message.getString("type")) {
                            "auth_required" -> if (!sentCredentials) {
                                sentCredentials = true
                                send(JSONObject().put("type", "auth").put("access_token", token))
                            }
                            "auth_invalid" -> reject(Link.AUTH_ERROR)
                            "auth_ok" -> if (sentCredentials && !authenticated) {
                                authenticated = true
                                send(JSONObject().put("id", 1).put("type", "subscribe_entities")
                                    .put("entity_ids", JSONArray(config.allEntityIds())))
                                if (announcements != null) {
                                    announcementId = ++sequence
                                    send(JSONObject().put("id", announcementId).put("type", "subscribe_events")
                                        .put("event_type", ANNOUNCE_EVENT))
                                }
                                requestCalendarAction = { if (socket === webSocket && authenticated) requestCalendar() }
                                requestCalendar()
                                requestForecast()
                                startPeriodicRefresh(webSocket)
                            }
                            "event" -> if (authenticated) {
                                when (id) {
                                    1 -> {
                                        val event = message.getJSONObject("event")
                                        val calendarIds = config.calendarIds()
                                        val calendarChanged = initialized && calendarIds.any { calId ->
                                            event.optJSONObject("c")?.has(calId) == true ||
                                                event.optJSONObject("a")?.has(calId) == true
                                        }
                                        mutable.value = mutable.value.merge(event)
                                        if (!initialized) discoverDlnaSource(webSocket)
                                        initialized = true
                                        timer?.cancel()
                                        timer = null
                                        backoff = retryMs
                                        if (calendarChanged) requestCalendar()
                                    }
                                    announcementId -> message.optJSONObject("event")?.let {
                                        announcements?.receive(it, factory, config.endpoint, token)
                                    }
                                }
                            }
                            "result" -> {
                                val ok = message.getBoolean("success")
                                when (id) {
                                    1 -> if (!ok) reject(Link.SUBSCRIPTION_ERROR)
                                    announcementId -> if (!ok) {
                                        android.util.Log.w("EchoMuse", "Home Assistant rejected echo_muse_announce subscription")
                                    }
                                    calendarRequestId -> {
                                        calendarRequestId = null
                                        val calendarIds = config.calendarIds()
                                        if (calendarIds.isNotEmpty()) {
                                            val result = if (ok) message.optJSONObject("result") else null
                                            mutable.value = mutable.value.copy(
                                                events = if (result != null) parseCalendarEvents(result, calendarIds) else mutable.value.events,
                                                eventsLoaded = true,
                                            )
                                        }
                                    }
                                    forecastRequestId -> {
                                        forecastRequestId = null
                                        val weatherId = config.ids[Slot.WEATHER]
                                        if (ok && weatherId != null) {
                                            val result = message.optJSONObject("result")
                                            if (result != null) {
                                                mutable.value = mutable.value.copy(
                                                    forecast = parseDailyForecast(result, weatherId),
                                                )
                                            }
                                        }
                                    }
                                    else -> {
                                        val deferred = pendingReplies.remove(id)
                                        if (deferred != null) {
                                            if (ok) {
                                                deferred.complete(message.optJSONObject("result") ?: JSONObject())
                                            } else {
                                                val err = message.optJSONObject("error")
                                                val code = err?.optString("code")?.ifBlank { "service_failed" } ?: "service_failed"
                                                val msg = err?.optString("message")?.ifBlank { "Home Assistant service call failed" }
                                                    ?: "Home Assistant service call failed"
                                                deferred.completeExceptionally(HomeServiceException(code, msg))
                                            }
                                        } else {
                                            complete(id, ok)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (_: JSONException) {
                        retry(webSocket)
                    }
                }
            }

            private fun send(message: JSONObject) {
                socket?.let { if (!it.send(message.toString())) retry(it) }
            }

            private fun reject(reason: Link) {
                disconnect()
                mutable.value = HomeState(mutable.value.config, reason)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket)
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                synchronized(this@HomeClient) {
                    if (socket !== webSocket) return
                    if (response?.code == 401 || response?.code == 403) reject(Link.AUTH_ERROR)
                    else retry(webSocket)
                }
            }

            fun retry(webSocket: WebSocket) {
                synchronized(this@HomeClient) {
                    if (socket !== webSocket) return
                    disconnect()
                    mutable.value = HomeState(mutable.value.config, Link.RETRY)
                    val wait = backoff
                    backoff = (backoff * 2).coerceAtMost(60_000)
                    timer = scope.launch {
                        delay(wait)
                        synchronized(this@HomeClient) {
                            if (timer === coroutineContext[Job]) connect(checkNotNull(mutable.value.config), token)
                        }
                    }
                }
            }
        }
        val opened = factory.newWebSocket(Request.Builder().url(config.endpoint).build(), listener)
        socket = opened
        timer = scope.launch {
            delay(20_000)
            synchronized(this@HomeClient) {
                if (timer === coroutineContext[Job]) listener.retry(opened)
            }
        }
    }

    @Synchronized
    fun switchLight(slot: Slot, displayed: HomeState) {
        val current = mutable.value
        val id = current.config?.ids?.get(slot) ?: return
        if (current.link != Link.ONLINE || current.config != displayed.config ||
            current.entities[id] != displayed.entities[id] || id in current.pending) return
        val message = current.entities[id]?.powerCommand(id) ?: return
        val request = ++sequence
        val timeout = scope.launch {
            delay(commandTimeoutMs)
            synchronized(this@HomeClient) {
                if (requests[request]?.second === coroutineContext[Job]) complete(request, false)
            }
        }
        requests[request] = id to timeout
        mutable.value = current.copy(pending = current.pending + id, failed = current.failed - id)
        if (socket?.send(message.put("id", request).toString()) != true) complete(request, false)
    }

    private fun complete(request: Int, ok: Boolean) {
        val (id, timeout) = requests.remove(request) ?: return
        timeout.cancel()
        val current = mutable.value
        mutable.value = current.copy(pending = current.pending - id,
            failed = if (ok) current.failed - id else current.failed + id)
    }

    fun configuredMediaPlayerId(): String? = state.value.config?.ids?.get(Slot.MEDIA_PLAYER)

    fun configuredMediaPlayer(): Entity? = configuredMediaPlayerId()?.let { state.value.entities[it] }

    private suspend fun request(payload: JSONObject, expectedSocket: WebSocket? = null): JSONObject {
        val deferred = CompletableDeferred<JSONObject>()
        val requestId: Int
        val ws: WebSocket
        synchronized(this) {
            ws = socket ?: throw HomeServiceException("offline", "Home Assistant is not connected")
            if (mutable.value.link != Link.ONLINE || (expectedSocket != null && ws !== expectedSocket)) {
                throw HomeServiceException("offline", "Home Assistant connection changed")
            }
            requestId = ++sequence
            pendingReplies[requestId] = deferred
        }
        try {
            if (!ws.send(payload.put("id", requestId).toString())) {
                throw HomeServiceException("offline", "Failed to send command to Home Assistant")
            }
            return withTimeout(commandTimeoutMs) { deferred.await() }
        } catch (e: TimeoutCancellationException) {
            throw HomeServiceException("timeout", "Home Assistant request timed out")
        } finally {
            // Request IDs start over on reconnect. A previous socket cannot own a new reply.
            synchronized(this) { pendingReplies.remove(requestId, deferred) }
        }
    }

    suspend fun callService(
        domain: String,
        service: String,
        serviceData: JSONObject? = null,
        targetEntityId: String? = null,
        returnResponse: Boolean = false,
        expectedSocket: WebSocket? = null,
    ): JSONObject {
        val payload = JSONObject()
            .put("type", "call_service")
            .put("domain", domain)
            .put("service", service)
        if (serviceData != null && serviceData.length() > 0) {
            payload.put("service_data", serviceData)
        }
        if (!targetEntityId.isNullOrBlank()) {
            payload.put("target", JSONObject().put("entity_id", targetEntityId))
        }
        if (returnResponse) payload.put("return_response", true)
        return request(payload, expectedSocket)
    }

    suspend fun playMusic(
        query: String,
        mediaType: String? = null,
        artist: String? = null,
        album: String? = null,
        enqueue: String? = null,
        radioMode: Boolean? = null,
    ): JSONObject {
        val playerId = configuredMediaPlayerId()
            ?: throw HomeServiceException("unconfigured", "Configure a media_player entity in Home Assistant settings first")
        clearCallAutoResume()
        val data = JSONObject().put("media_id", query)
        if (!mediaType.isNullOrBlank()) data.put("media_type", mediaType)
        if (!artist.isNullOrBlank()) data.put("artist", artist)
        if (!album.isNullOrBlank()) data.put("album", album)
        if (!enqueue.isNullOrBlank()) data.put("enqueue", enqueue)
        if (radioMode != null) data.put("radio_mode", radioMode)
        return callService("music_assistant", "play_media", serviceData = data, targetEntityId = playerId)
    }

    suspend fun searchMusic(
        query: String,
        mediaType: String? = null,
        artist: String? = null,
        album: String? = null,
        limit: Int = 5,
    ): JSONObject {
        val (playerId, connection) = synchronized(this) {
            val player = configuredMediaPlayerId()
                ?: throw HomeServiceException("unconfigured", "Configure a Music Assistant player first")
            player to (socket ?: throw HomeServiceException("offline", "Home Assistant is not connected"))
        }
        val entry = request(
            JSONObject().put("type", "config/entity_registry/get").put("entity_id", playerId),
            connection,
        )
        val entryId = entry.opt("config_entry_id") as? String
        if (entry.optString("platform") != "music_assistant" || entryId.isNullOrBlank()) {
            throw HomeServiceException("invalid_player", "Select a player provided by Music Assistant")
        }
        val data = JSONObject()
            .put("config_entry_id", entryId)
            .put("name", query)
            .put("limit", limit.coerceIn(1, 10))
        if (!mediaType.isNullOrBlank()) data.put("media_type", JSONArray().put(mediaType))
        if (!artist.isNullOrBlank()) data.put("artist", artist)
        if (!album.isNullOrBlank()) data.put("album", album)
        return callService("music_assistant", "search", serviceData = data,
            returnResponse = true, expectedSocket = connection)
    }

    suspend fun mediaControl(service: String, serviceData: JSONObject? = null): JSONObject {
        val playerId = configuredMediaPlayerId()
            ?: throw HomeServiceException("unconfigured", "Configure a media_player entity in Home Assistant settings first")
        if (service in setOf("media_play", "media_pause", "media_play_pause", "media_stop")) {
            clearCallAutoResume()
        }
        return callService("media_player", service, serviceData = serviceData, targetEntityId = playerId)
    }

    @Synchronized
    fun toggleMediaPlayPause() {
        val playerId = configuredMediaPlayerId() ?: return
        val entity = state.value.entities[playerId]
        val service = when {
            entity?.isPlaying == true -> "media_pause"
            entity?.isPaused == true -> "media_play"
            else -> "media_play_pause"
        }
        scope.launch {
            runCatching { callService("media_player", service, targetEntityId = playerId) }
        }
    }

    fun mediaNext() = skipTrack("media_next_track")

    fun mediaPrevious() = skipTrack("media_previous_track")

    @Synchronized
    private fun skipTrack(service: String) {
        val connection = socket ?: return
        val playerId = configuredMediaPlayerId() ?: return
        if (playerId !in state.value.entities) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                callService("media_player", service, targetEntityId = playerId, expectedSocket = connection)
            }
        }
    }

    @Synchronized
    fun mediaStop() {
        val playerId = configuredMediaPlayerId() ?: return
        scope.launch {
            runCatching { callService("media_player", "media_stop", targetEntityId = playerId) }
        }
    }

    fun setMediaVolume(level: Double) {
        val playerId = configuredMediaPlayerId() ?: return
        val clamped = level.coerceIn(0.0, 1.0)
        scope.launch {
            runCatching {
                callService(
                    "media_player",
                    "volume_set",
                    serviceData = JSONObject().put("volume_level", clamped),
                    targetEntityId = playerId,
                )
            }
        }
    }

    @Synchronized
    fun clearCallAutoResume() {
        pausedPlayerIdForCall = null
        pausedLocalDlnaForCall = false
    }

    fun pauseForVoiceCall(pauseLocalDlna: () -> Boolean) {
        val localPaused = runCatching { pauseLocalDlna() }.getOrDefault(false)
        val haPlayerId: String? = synchronized(this) {
            pausedLocalDlnaForCall = localPaused
            val id = configuredMediaPlayerId()
            val playing = id != null && mutable.value.link == Link.ONLINE && mutable.value.entities[id]?.isPlaying == true
            if (playing) {
                pausedPlayerIdForCall = id
                id
            } else {
                pausedPlayerIdForCall = null
                null
            }
        }
        if (haPlayerId != null) {
            scope.launch {
                runCatching { callService("media_player", "media_pause", targetEntityId = haPlayerId) }
            }
        }
    }

    fun resumeAfterVoiceCall(resumeLocalDlna: () -> Unit) {
        val (haPlayerId, localPaused) = synchronized(this) {
            val pair = pausedPlayerIdForCall to pausedLocalDlnaForCall
            pausedPlayerIdForCall = null
            pausedLocalDlnaForCall = false
            pair
        }
        if (haPlayerId != null) {
            scope.launch {
                runCatching { callService("media_player", "media_play", targetEntityId = haPlayerId) }
            }
        } else if (localPaused) {
            runCatching { resumeLocalDlna() }
        }
    }

    suspend fun fetchArtwork(entityPicture: String): ByteArray? = withContext(Dispatchers.IO) {
        val trimmed = entityPicture.trim()
        if (trimmed.isEmpty()) return@withContext null
        val (endpoint, token, cached) = synchronized(this@HomeClient) {
            Triple(
                mutable.value.config?.endpoint,
                activeToken,
                if (cachedArtworkKey == trimmed) cachedArtworkBytes else null,
            )
        }
        if (cached != null) return@withContext cached
        val baseUrl = endpoint?.removeSuffix("api/websocket")?.toHttpUrlOrNull() ?: return@withContext null
        val resolved = when {
            trimmed.startsWith("/api/media_player_proxy/") -> baseUrl.resolve(trimmed.drop(1))
            trimmed.startsWith("/") && !trimmed.startsWith("//") -> baseUrl.resolve(trimmed)
            trimmed.startsWith("https://") -> trimmed.toHttpUrlOrNull()
            else -> null
        } ?: return@withContext null
        val builder = Request.Builder().url(resolved)
        // Send the HA token only to the configured Home Assistant origin.
        val sameOrigin = resolved.scheme == baseUrl.scheme && resolved.host == baseUrl.host && resolved.port == baseUrl.port
        if (trimmed.startsWith("/") && !sameOrigin) return@withContext null
        if (token != null && sameOrigin) {
            builder.header("Authorization", "Bearer $token")
        }
        val request = builder.build()
        val limit = 2L * 1024 * 1024
        // The new cover may not be ready when the player first publishes the track.
        repeat(2) { attempt ->
            if (attempt > 0) delay(1_500)
            try {
                factory.newCall(request).execute().use { resp ->
                    if (resp.code == 404 || resp.code in 500..599) return@use
                    if (!resp.isSuccessful) return@withContext null
                    val body = resp.body ?: return@withContext null
                    if (body.contentType()?.type == "text" || body.contentLength() > limit ||
                        body.source().request(limit + 1)) return@withContext null
                    val bytes = body.bytes()
                    if (bytes.isEmpty()) return@use
                    synchronized(this@HomeClient) {
                        if (endpoint != mutable.value.config?.endpoint || token != activeToken) return@withContext null
                        cachedArtworkKey = trimmed
                        cachedArtworkBytes = bytes
                    }
                    return@withContext bytes
                }
            } catch (_: IOException) {
                // Retry once, unless the UI has already moved on to another track.
            }
        }
        null
    }
}
