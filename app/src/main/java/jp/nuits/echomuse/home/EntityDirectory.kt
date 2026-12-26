package jp.nuits.echomuse.home

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.Reader
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class EntityOption(
    val id: String,
    val name: String,
    val unit: String = "",
    val deviceClass: String = "",
) {
    fun matches(query: String) = name.contains(query, ignoreCase = true) || id.contains(query, ignoreCase = true)

    fun preferred(slot: Slot) = when (slot) {
        Slot.TEMPERATURE -> deviceClass == "temperature" || unit == "°C" || unit == "°F" || unit == "K"
        Slot.HUMIDITY -> deviceClass == "humidity"
        Slot.CO2 -> deviceClass == "carbon_dioxide" || id.contains("co2")
        Slot.CALENDAR -> id.startsWith("calendar.")
        Slot.WEATHER -> id.startsWith("weather.")
        Slot.MEDIA_PLAYER -> id.startsWith("media_player.")
        else -> id.startsWith("light.")
    }
}

internal class DirectoryError(val explanation: String) : IOException(explanation)

// One request for the editor, independent of the live subscription and any unsaved credentials.
internal suspend fun fetchEntities(client: OkHttpClient, endpoint: String, token: String): List<EntityOption> =
    suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(endpoint.removeSuffix("/websocket") + "/states")
            .header("Authorization", "Bearer $token").build()
        val call = client.newCall(request)
        call.timeout().timeout(20, TimeUnit.SECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                val options = try {
                    response.use {
                        if (it.code == 401 || it.code == 403) throw DirectoryError("トークンと閲覧権限を確認してください。")
                        if (!it.isSuccessful) throw DirectoryError("一覧を取得できませんでした。接続先を確認してください。")
                        readEntities(checkNotNull(it.body).charStream())
                    }
                } catch (e: Exception) {
                    continuation.resumeWithException(e)
                    return
                }
                continuation.resume(options)
            }
        })
    }

// Skip history, state and unrelated attributes instead of materializing the whole /api/states response.
internal fun readEntities(source: Reader): List<EntityOption> {
    val options = mutableListOf<EntityOption>()
    JsonReader(source).use { reader ->
        reader.beginArray()
        while (reader.hasNext()) {
            var id = ""
            var name = ""
            var unit = ""
            var deviceClass = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "entity_id" -> id = reader.nextString()
                    "attributes" -> {
                        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                            reader.skipValue()
                            continue
                        }
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val field = reader.nextName()
                            if (reader.peek() != JsonToken.STRING) {
                                reader.skipValue()
                                continue
                            }
                            when (field) {
                                "friendly_name" -> name = reader.nextString().take(120)
                                "unit_of_measurement" -> unit = reader.nextString().take(12)
                                "device_class" -> deviceClass = reader.nextString()
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (Slot.entries.any { it.accepts(id) }) {
                options.add(EntityOption(id, name.ifBlank { id }, unit, deviceClass))
            }
        }
        reader.endArray()
    }
    return options.sortedBy { it.name }
}
