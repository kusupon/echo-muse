package jp.nuits.echomuse.service

import android.graphics.ImageDecoder
import jp.nuits.echomuse.home.ButtonIcon
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeConfig
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.home.splitCalendarIds
import jp.nuits.echomuse.home.unitChoices
import jp.nuits.echomuse.ui.MAX_WALLPAPERS
import jp.nuits.echomuse.ui.WallpaperAlbum
import jp.nuits.echomuse.ui.WallpaperStore
import jp.nuits.echomuse.ui.wallpaperIntervals
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

internal class SettingsCommands(
    private val checkOwner: () -> Unit,
    private val report: () -> JSONObject,
    private val edit: ((DeviceSettings) -> DeviceSettings) -> DeviceSettings,
    private val wallpaper: () -> WallpaperStore,
    private val download: suspend (String) -> ByteArray,
) {
    private val wallpaperLock = Mutex()

    fun commands(): List<Command> {
        fun command(name: String, description: String, vararg parameters: Pair<String, Parameter>) =
            Command(name, description, required = mapOf(*parameters)) { args -> execute(name, args) }
        fun text(description: String) = Parameter(JsonType.STRING, description)
        val enabled = "enabled" to Parameter(JsonType.BOOLEAN, "True for on, false for off.")
        val interval = "interval_minutes" to Parameter(JsonType.INTEGER, "Minutes: ${wallpaperIntervals.joinToString()}.")
        val slot = "slot" to text("temperature, humidity, co2, light, monitor_light, calendar, weather or media_player.")
        return listOf(
            command("settings.get", "Read media volume, screen brightness, night mode, layout swapping, DLNA speaker receiver, next call mode, Hey Muse settings and wallpaper type."),
            command("settings.set_night_mode", "Dim the screen outside calls.", enabled),
            command("settings.set_layout_swap", "Automatically swap the standby clock and avatar every 5-10 minutes. Off keeps the clock on the left. Small pixel shifts remain active.", enabled),
            command("settings.set_dlna_renderer", "Enable or disable the built-in Echo Show DLNA speaker receiver for Music Assistant.", enabled),
            command("settings.set_call_mode", "Select the mode for the next conversation.",
                "mode" to text("audio for realtime voice, or video.")),
            command("settings.set_wake_word", "Enable or disable hands-free Hey Muse. Tap to talk still works.", enabled),
            command("settings.set_sensitivity", "Set Hey Muse detection sensitivity when listening next.",
                "level" to text("low, default or high.")),
            command("wallpaper.set", "Set standby wallpaper from a local image in this Muse VM workspace, up to 1 MiB.",
                "path" to text("Path such as workspace/sunset.jpg. JPEG, PNG or WebP.")),
            Command("wallpaper.set_slideshow", "Replace all wallpapers with 2 to 6 ordered still images in workspace/, each up to 1 MiB.",
                required = mapOf("paths" to Parameter(JsonType.ARRAY, "Array of JPEG, PNG or WebP paths on this VM.")),
                optional = mapOf(interval), timeoutMs = 150_000L,
            ) { args -> execute("wallpaper.set_slideshow", args) },
            command("wallpaper.set_interval", "Change the wallpaper rotation interval without replacing images.", interval),
            command("wallpaper.reset", "Clear all wallpapers and restore the built-in lake."),
            command("dashboard.get", "Read dashboard entity IDs, sensor display units and light button icons."),
            command("dashboard.set_entity", "Assign a Home Assistant entity to a display slot. Does not operate it.",
                slot, "entity_id" to text("Full sensor.*, light.*, switch.*, weather.*, media_player.*, or comma-separated calendar.* IDs. Empty clears a slot.")),
            command("dashboard.set_icon", "Change a light or monitor_light button icon.",
                slot, "icon" to text("bulb, monitor, desk, ceiling, plug or power.")),
            command("dashboard.set_unit", "Change a sensor display unit. Presets convert values, custom labels do not.",
                slot, "unit" to text("auto, hidden, °C, °F, K, %, ‰, ppm, ppb or a custom label up to 6 characters.")),
        )
    }

    internal suspend fun execute(name: String, args: JSONObject): JSONObject {
        checkOwner()
        return when (name) {
            "settings.get" -> report().withWallpaper(wallpaper().snapshot())
            "settings.set_night_mode", "settings.set_call_mode", "settings.set_wake_word",
            "settings.set_sensitivity", "settings.set_layout_swap", "settings.set_dlna_renderer" -> edit { it.change(name, args) }.report()
            "wallpaper.set", "wallpaper.reset", "wallpaper.set_slideshow", "wallpaper.set_interval" ->
                wallpaperLock.withLock { withContext(Dispatchers.IO) { updateWallpaper(name, args) } }
            "dashboard.get" -> dashboardReport(HomeAssistant.client.state.value.config)
            "dashboard.set_entity", "dashboard.set_unit", "dashboard.set_icon" -> {
                val config = try {
                    HomeAssistant.updateDashboard(checkOwner) { it.changeDisplay(name, args) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: CommandFailure) {
                    throw e
                } catch (_: Exception) {
                    throw CommandFailure("unavailable", "Check the saved Home Assistant settings on the display")
                }
                dashboardReport(config)
            }
            else -> throw CommandFailure("unsupported", "Unknown settings command")
        }
    }
    private fun JSONObject.withWallpaper(album: WallpaperAlbum) =
        put("wallpaper", when (album.files.size) {
            0 -> "default"
            1 -> "custom"
            else -> "slideshow"
        }).put("wallpaper_count", album.files.size).put("interval_minutes", album.minutes)

    private suspend fun updateWallpaper(name: String, args: JSONObject): JSONObject {
        val store = wallpaper()
        val before = store.snapshot()
        val minutes = when {
            name == "wallpaper.set_interval" || (name == "wallpaper.set_slideshow" && args.has("interval_minutes")) ->
                wallpaperIntervals.find { it.toDouble() == (args.opt("interval_minutes") as? Number)?.toDouble() }
                    ?: invalidSetting("Unsupported interval")
            else -> before.minutes
        }
        val paths = when (name) {
            "wallpaper.set" -> listOf(wallpaperPath(args.string("path")))
            "wallpaper.set_slideshow" -> {
                val list = args.optJSONArray("paths") ?: invalidSetting("Supply image paths")
                if (list.length() !in 2..MAX_WALLPAPERS) invalidSetting("Choose 2 to 6 images")
                List(list.length()) { wallpaperPath(list.opt(it) as? String ?: invalidSetting("Invalid path")) }
            }
            else -> emptyList()
        }
        val imported = mutableListOf<File>()
        try {
            for (path in paths) {
                checkOwner()
                val bytes = download(path)
                if (bytes.size !in 1..1_048_576) invalidSetting("Provide a non-empty image up to 1 MiB")
                val image = try {
                    store.decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), fromMuse = true)
                } catch (_: Exception) {
                    invalidSetting("Provide a valid JPEG, PNG or WebP photo")
                }
                imported.add(store.stage(image))
            }
            currentCoroutineContext().ensureActive()
            checkOwner()
            val files = if (name == "wallpaper.set_interval") before.files else imported
            store.commit(before, files, minutes)
            return JSONObject().withWallpaper(store.snapshot())
        } finally {
            store.discard(imported)
        }
    }

}

private fun JSONObject.string(key: String) =
    opt(key) as? String ?: invalidSetting("$key must be a string")

internal fun wallpaperPath(input: String): String {
    val path = input.removePrefix("/")
    if (path.toByteArray().size > 255 || !path.startsWith("workspace/") ||
        path.any { it.isISOControl() || it in "\\%?#" } ||
        path.split('/').any { it.isBlank() || it == "." || it == ".." } ||
        path.substringAfterLast('.').lowercase() !in setOf("jpg", "jpeg", "webp", "png")
    ) invalidSetting("Use an image path under workspace/")
    return "/fs/raw/" + android.net.Uri.encode(path, "/")
}

// Never serialize HomeConfig.toJson() into a Link response: it includes the HA endpoint.
internal fun dashboardReport(config: HomeConfig?): JSONObject {
    val reply = JSONObject().put("configured", config != null)
    if (config == null) return reply
    for (slot in Slot.entries) {
        val item = JSONObject().put("entity_id", config.ids[slot].orEmpty())
        if (slot.sensor) item.put("unit", config.units[slot]?.ifEmpty { "hidden" } ?: "auto")
        else if (slot.light) item.put("icon", (config.icons[slot] ?: slot.defaultIcon).name.lowercase())
        reply.put(slot.name.lowercase(), item)
    }
    return reply
}

internal fun HomeConfig.changeDisplay(name: String, args: JSONObject): HomeConfig {
    val key = args.string("slot")
    val slot = Slot.entries.find { it.name.lowercase() == key } ?: invalidSetting("Unknown dashboard slot")
    return when (name) {
        "dashboard.set_entity" -> {
            val raw = args.string("entity_id").trim()
            val id = if (slot.calendar) splitCalendarIds(raw).joinToString(",") else raw
            if (raw.isNotEmpty() && (id.length > 512 || !slot.accepts(id))) invalidSetting("Invalid entity for $key")
            val next = if (id.isEmpty()) ids - slot else ids + (slot to id)
            if (next.isEmpty()) invalidSetting("Keep at least one entity")
            copy(ids = next)
        }
        "dashboard.set_icon" -> {
            if (!slot.light) invalidSetting("Only light buttons have icons")
            val value = args.string("icon")
            val icon = ButtonIcon.entries.find { it.name.lowercase() == value } ?: invalidSetting("Unknown icon")
            copy(icons = icons + (slot to icon))
        }
        "dashboard.set_unit" -> {
            if (!slot.sensor) invalidSetting("Only sensors have units")
            val unit = args.string("unit").trim()
            if (unit == "auto") return copy(units = units - slot)
            if (unit.isEmpty() || unit.length > 6 || unit.any { it.isISOControl() } ||
                (unit !in slot.unitChoices && Slot.entries.any { unit in it.unitChoices })
            ) invalidSetting("Invalid unit for $key")
            copy(units = units + (slot to if (unit == "hidden") "" else unit))
        }
        else -> throw CommandFailure("unsupported", "Unknown dashboard command")
    }
}
