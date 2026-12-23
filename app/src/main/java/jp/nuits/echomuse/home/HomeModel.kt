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
    MONITOR_LIGHT("モニターライト", "light");

    val sensor get() = domain == "sensor"
    val defaultIcon get() = if (this == MONITOR_LIGHT) ButtonIcon.MONITOR else ButtonIcon.BULB

    fun accepts(id: String): Boolean {
        val prefix = id.substringBefore('.')
        return (prefix == domain || (!sensor && prefix == "switch")) &&
            entityId.matches(id)
    }
}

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
            val buttons = Slot.entries.filterNot { it.sensor }.mapNotNull { slot ->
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
            return HomeConfig(endpoint(address), ids.mapValues { it.value.trim() }.filterValues { it.isNotEmpty() })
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
)

internal data class Entity(val state: String, val unit: String? = null) {
    val available get() = state.isNotEmpty() && state != "unknown" && state != "unavailable"
    val on get() = state == "on"
    val canSwitch get() = on || state == "off"

    fun powerCommand(entityId: String): JSONObject? {
        val domain = entityId.substringBefore('.')
        if (!canSwitch || (domain != "light" && domain != "switch")) return null
        return JSONObject().put("type", "call_service").put("domain", domain)
            .put("service", if (on) "turn_off" else "turn_on")
            .put("target", JSONObject().put("entity_id", entityId))
    }
}

// subscribe_entities sends complete additions, sparse attribute patches, and removals.
internal fun HomeState.merge(event: JSONObject): HomeState {
    val next = entities.toMutableMap()
    val removed = event.optJSONArray("r")
    if (removed != null) for (i in 0 until removed.length()) next.remove(removed.getString(i))
    for (id in config?.ids?.values.orEmpty()) {
        val full = event.optJSONObject("a")?.optJSONObject(id)
        val patch = event.optJSONObject("c")?.optJSONObject(id)
        if (full == null && patch == null) continue
        val update = full ?: patch?.optJSONObject("+")
        val old = if (full == null) next[id] else null
        val attributes = update?.optJSONObject("a")
        val field = "unit_of_measurement"
        var unit = old?.unit
        if (attributes != null && attributes.has(field)) {
            unit = if (attributes.isNull(field)) null else attributes.optString(field)
        }
        val deleted = patch?.optJSONObject("-")?.optJSONArray("a")
        if (deleted != null) for (i in 0 until deleted.length()) {
            if (deleted.getString(i) == field) unit = null
        }
        val previous = old?.state ?: "unknown"
        next[id] = Entity(update?.optString("s", previous) ?: previous, unit)
    }
    return copy(link = Link.ONLINE, entities = next)
}
