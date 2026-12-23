package jp.nuits.echomuse.home

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val ANNOUNCE_EVENT = "echo_muse_announce"
private val engineId = Regex("tts\\.[a-z0-9_]+")
private val proxyPath = Regex("/api/tts_proxy/[a-zA-Z0-9_-]+(?:\\.[a-zA-Z0-9_-]+)*")

// Notifications never enter HomeState, persistent storage or the Muse conversation.
internal class HomeAnnouncements(
    private val inCall: () -> Boolean,
    private val play: suspend (ByteArray) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(4)
    private val speaker = Mutex()

    @Synchronized
    fun interrupt() = scope.coroutineContext.cancelChildren()

    @Synchronized
    fun receive(event: JSONObject, client: OkHttpClient, endpoint: String, token: String) {
        if (inCall() || event.optString("event_type") != ANNOUNCE_EVENT) return
        val data = event.optJSONObject("data") ?: return
        val text = (data.opt("message") as? String)?.trim()?.take(300) ?: return
        val engine = data.optString("engine_id")
        if (text.isEmpty() || !engineId.matches(engine) || !slots.tryAcquire()) return
        scope.launch {
            try {
                // Drop stale messages instead of playing a backlog after a burst.
                withTimeoutOrNull(45_000) {
                    speaker.withLock {
                        if (inCall()) return@withLock
                        val audio = synthesize(client, endpoint, token, engine, text)
                        currentCoroutineContext().ensureActive()
                        if (!inCall()) play(audio)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never log the notification text, credentials or generated audio URL.
                android.util.Log.w("EchoMuse", "Home Assistant announcement failed: ${e.javaClass.simpleName}")
            }
        }.invokeOnCompletion { slots.release() }
    }

    private suspend fun synthesize(
        client: OkHttpClient, endpoint: String, token: String, engine: String, text: String,
    ): ByteArray {
        val base = endpoint.removeSuffix("/api/websocket")
        val body = JSONObject().put("engine_id", engine).put("message", text)
            .put("language", "ja").put("cache", false)
        val request = Request.Builder().url("$base/api/tts_get_url")
            .header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val result = JSONObject(client.fetch(request, 8192).decodeToString())
        // Ignore the absolute URL. Only request the generated audio on the configured HA server.
        val path = result.getString("path")
        require(proxyPath.matches(path))
        return client.fetch(Request.Builder().url(base + path).build(), 1024 * 1024)
    }
}

private suspend fun OkHttpClient.fetch(request: Request, maxBytes: Int): ByteArray =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val bytes = try {
                    response.use {
                        check(it.isSuccessful)
                        val source = checkNotNull(it.body).source()
                        check(!source.request(maxBytes + 1L))
                        source.readByteArray()
                    }
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                    return
                }
                continuation.resume(bytes)
            }
        })
    }
