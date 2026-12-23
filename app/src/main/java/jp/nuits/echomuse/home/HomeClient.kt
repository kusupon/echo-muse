package jp.nuits.echomuse.home

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal class HomeClient(
    private val retryMs: Long = 1_000,
    private val commandTimeoutMs: Long = 10_000,
    private val announcements: HomeAnnouncements? = null,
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
    private var timer: Job? = null
    private var backoff = retryMs
    private var sequence = 1
    private val requests = mutableMapOf<Int, Pair<String, Job>>()

    @Synchronized
    fun stop(reason: Link = Link.UNSET) {
        disconnect()
        mutable.value = HomeState(link = reason)
    }

    private fun disconnect() {
        announcements?.interrupt()
        timer?.cancel()
        timer = null
        socket?.cancel()
        socket = null
        requests.values.forEach { it.second.cancel() }
        requests.clear()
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
                                    .put("entity_ids", JSONArray(config.ids.values.distinct())))
                                if (announcements != null) {
                                    announcementId = ++sequence
                                    send(JSONObject().put("id", announcementId).put("type", "subscribe_events")
                                        .put("event_type", ANNOUNCE_EVENT))
                                }
                            }
                            "event" -> if (authenticated) {
                                when (id) {
                                    1 -> {
                                        mutable.value = mutable.value.merge(message.getJSONObject("event"))
                                        timer?.cancel()
                                        timer = null
                                        backoff = retryMs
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
                                    else -> complete(id, ok)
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
}
