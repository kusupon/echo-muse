package jp.nuits.echomuse.home

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

private val entityId = Regex("[a-z_]+\\.[a-z0-9_]+")

internal enum class ButtonIcon(val title: String) {
    BULB("電球"), MONITOR("モニター"), DESK("デスクライト"),
    CEILING("天井照明"), PLUG("コンセント"), POWER("電源")
}

internal enum class Slot(val title: String, val domain: String, val unit: String = "") {
    TEMPERATURE("室温", "sensor", "°C"),
    HUMIDITY("湿度", "sensor", "%"),
    CO2("CO₂濃度", "sensor", "ppm"),
    LIGHT("照明", "light"),
    MONITOR_LIGHT("モニターライト", "light"),
    CALENDAR("カレンダー", "calendar"),
    WEATHER("天気", "weather"),
    MEDIA_PLAYER("音楽プレイヤー", "media_player");

    val sensor get() = domain == "sensor"
    val light get() = domain == "light"
    val calendar get() = domain == "calendar"
    val weather get() = domain == "weather"
    val mediaPlayer get() = domain == "media_player"
    val defaultIcon get() = if (this == MONITOR_LIGHT) ButtonIcon.MONITOR else ButtonIcon.BULB

    fun accepts(id: String): Boolean {
        if (calendar) {
            val parts = splitCalendarIds(id)
            return parts.isNotEmpty() && parts.all { single ->
                single.substringBefore('.') == domain && entityId.matches(single)
            }
        }
        val prefix = id.substringBefore('.')
        return (prefix == domain || (light && prefix == "switch")) &&
            entityId.matches(id)
    }
}

internal fun splitCalendarIds(raw: String?): List<String> =
    raw.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

internal data class HomeConfig(
    val endpoint: String,
    val ids: Map<Slot, String>,
    val icons: Map<Slot, ButtonIcon> = emptyMap(),
    // Missing means automatic. An empty string hides the unit.
    val units: Map<Slot, String> = emptyMap(),
) {
    init {
        require(ids.isNotEmpty()) { "エンティティを1件以上選んでください" }
        ids.forEach { (slot, id) ->
            require(slot.accepts(id)) { "${slot.title}のエンティティIDを確認してください" }
        }
    }

    fun calendarIds(): List<String> = splitCalendarIds(ids[Slot.CALENDAR])

    fun allEntityIds(): List<String> = buildList {
        ids.forEach { (slot, value) ->
            if (slot.calendar) addAll(splitCalendarIds(value))
            else add(value)
        }
    }.distinct()

    fun toJson(): JSONObject = JSONObject().apply {
        put("url", endpoint)
        ids.forEach { (slot, id) -> put(slot.name, id) }
        put("icons", JSONObject().apply { icons.forEach { (slot, icon) -> put(slot.name, icon.name) } })
        put("units", JSONObject().apply { units.forEach { (slot, unit) -> put(slot.name, unit) } })
    }

    companion object {
        fun fromJson(json: JSONObject): HomeConfig {
            val ids = Slot.entries.associateWith { json.optString(it.name) }
            val icons = json.optJSONObject("icons")
            val units = json.optJSONObject("units")
            val buttons = Slot.entries.filter { it.light }.mapNotNull { slot ->
                val name = icons?.optString(slot.name)
                ButtonIcon.entries.find { it.name == name }?.let { slot to it }
            }.toMap()
            val labels = Slot.entries.filter { it.sensor }.mapNotNull { slot ->
                if (units != null && units.has(slot.name)) slot to units.getString(slot.name) else null
            }.toMap()
            return parse(json.getString("url"), ids).copy(icons = buttons, units = labels)
        }

        fun endpoint(address: String): String {
            val url = address.trim().replaceFirst(Regex("^wss://"), "https://").toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null) { "接続先には HTTPS または WSS のURLを入力してください" }
            val path = url.encodedPath.trimEnd('/').removeSuffix("/api/websocket")
            return url.newBuilder().encodedPath("${path}/api/websocket").build().toString()
        }

        fun parse(address: String, ids: Map<Slot, String>): HomeConfig {
            val normalized = ids.mapValues { (slot, value) ->
                if (slot.calendar) splitCalendarIds(value).joinToString(",") else value.trim()
            }.filterValues { it.isNotEmpty() }
            return HomeConfig(endpoint(address), normalized)
        }
    }
}

internal enum class Link(val label: String) {
    UNSET("接続先を設定"), CONNECTING("接続中"), ONLINE("接続済み"), RETRY("再接続中"),
    AUTH_ERROR("認証エラー"), SUBSCRIPTION_ERROR("購読エラー"), STORE_ERROR("設定を再登録してください")
}

internal data class HomeState(
    val config: HomeConfig? = null,
    val link: Link = Link.UNSET,
    val entities: Map<String, Entity> = emptyMap(),
    val pending: Set<String> = emptySet(),
    val failed: Set<String> = emptySet(),
    val events: List<CalendarEvent> = emptyList(),
    val eventsLoaded: Boolean = false,
    val forecast: WeatherForecast? = null,
    val dlnaDiscovery: DlnaDiscovery? = null,
)

internal data class Entity(
    val state: String,
    val unit: String? = null,
    val temperature: Double? = null,
    val temperatureUnit: String? = null,
    val friendlyName: String? = null,
    val mediaTitle: String? = null,
    val mediaArtist: String? = null,
    val mediaAlbum: String? = null,
    val entityPicture: String? = null,
    val entityPictureLocal: String? = null,
    val volumeLevel: Double? = null,
    val isVolumeMuted: Boolean = false,
) {
    val available get() = state.isNotEmpty() && state != "unknown" && state != "unavailable"
    val on get() = state == "on"
    val canSwitch get() = on || state == "off"
    val isPlaying get() = state == "playing"
    val isPaused get() = state == "paused"

    fun artworkUrl(playerId: String): String? {
        entityPictureLocal?.let { return it }
        val picture = entityPicture?.takeIf { it.isNotBlank() } ?: return null
        // Some integrations publish only a direct, cleartext Music Assistant URL.
        return if (picture.startsWith("http://", ignoreCase = true)) {
            "/api/media_player_proxy/$playerId?cache=${picture.hashCode()}"
        } else picture
    }

    fun powerCommand(entityId: String): JSONObject? {
        val domain = entityId.substringBefore('.')
        if (!canSwitch || (domain != "light" && domain != "switch")) return null
        return JSONObject().put("type", "call_service").put("domain", domain)
            .put("service", if (on) "turn_off" else "turn_on")
            .put("target", JSONObject().put("entity_id", entityId))
    }
}

// Authenticate with the existing HA session. Keep the cover revision, never the picture token.
private fun localArtworkPath(id: String, path: String): String? {
    val proxy = "/api/media_player_proxy/$id"
    if (path.substringBefore('?') != proxy) return null
    val revision = path.substringAfter('?', "").split('&').firstOrNull { it.startsWith("cache=") }
    return if (revision == null) proxy else "$proxy?$revision"
}

// subscribe_entities sends complete additions, sparse attribute patches, and removals.
internal fun HomeState.merge(event: JSONObject): HomeState {
    val next = entities.toMutableMap()
    val removed = event.optJSONArray("r")
    if (removed != null) for (i in 0 until removed.length()) next.remove(removed.getString(i))
    for (id in config?.allEntityIds().orEmpty()) {
        val full = event.optJSONObject("a")?.optJSONObject(id)
        val patch = event.optJSONObject("c")?.optJSONObject(id)
        if (full == null && patch == null) continue
        val update = full ?: patch?.optJSONObject("+")
        val old = if (full == null) next[id] else null
        val attributes = update?.optJSONObject("a")
        val deleted = patch?.optJSONObject("-")?.optJSONArray("a")
        fun isDeleted(name: String): Boolean {
            if (deleted == null) return false
            for (i in 0 until deleted.length()) if (deleted.getString(i) == name) return true
            return false
        }
        fun mergeString(name: String, prev: String?, maxLen: Int = Int.MAX_VALUE): String? {
            var value = prev
            if (attributes != null && attributes.has(name)) {
                value = if (attributes.isNull(name)) null else attributes.optString(name).take(maxLen)
            }
            if (isDeleted(name)) value = null
            return value
        }
        fun mergeDouble(name: String, prev: Double?): Double? {
            var value = prev
            if (attributes != null && attributes.has(name)) {
                value = if (attributes.isNull(name)) null else (attributes.opt(name) as? Number)?.toDouble()
            }
            if (isDeleted(name)) value = null
            return value
        }
        fun mergeBoolean(name: String, prev: Boolean): Boolean {
            var value = prev
            if (attributes != null && attributes.has(name)) {
                value = if (attributes.isNull(name)) false else attributes.optBoolean(name, false)
            }
            if (isDeleted(name)) value = false
            return value
        }

        val unit = mergeString("unit_of_measurement", old?.unit)
        val temperature = mergeDouble("temperature", old?.temperature)
        val temperatureUnit = mergeString("temperature_unit", old?.temperatureUnit)
        val friendlyName = mergeString("friendly_name", old?.friendlyName, 40)
        val mediaTitle = mergeString("media_title", old?.mediaTitle, 120)
        val mediaArtist = mergeString("media_artist", old?.mediaArtist, 120)
        val mediaAlbum = mergeString("media_album_name", old?.mediaAlbum, 120)
        val entityPicture = mergeString("entity_picture", old?.entityPicture, 512)
        val entityPictureLocal = mergeString("entity_picture_local", old?.entityPictureLocal, 1024)
            ?.let { localArtworkPath(id, it) }
        val volumeLevel = mergeDouble("volume_level", old?.volumeLevel)
        val isVolumeMuted = mergeBoolean("is_volume_muted", old?.isVolumeMuted ?: false)

        val previous = old?.state ?: "unknown"
        next[id] = Entity(
            state = update?.optString("s", previous) ?: previous,
            unit = unit,
            temperature = temperature,
            temperatureUnit = temperatureUnit,
            friendlyName = friendlyName,
            mediaTitle = mediaTitle,
            mediaArtist = mediaArtist,
            mediaAlbum = mediaAlbum,
            entityPicture = entityPicture,
            entityPictureLocal = entityPictureLocal,
            volumeLevel = volumeLevel,
            isVolumeMuted = isVolumeMuted,
        )
    }
    return copy(link = Link.ONLINE, entities = next)
}
