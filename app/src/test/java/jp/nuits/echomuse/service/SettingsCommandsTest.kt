package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.Color
import jp.nuits.echomuse.home.ButtonIcon
import jp.nuits.echomuse.home.HomeConfig
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.ui.WallpaperStore
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.wakeword.WakeSensitivity
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsCommandsTest {
    @get:Rule val folder = TemporaryFolder()
    private val context get() = RuntimeEnvironment.getApplication()
    private val store by lazy { WallpaperStore(folder.root) }
    private var settings = DeviceSettings()
    private var paired = true
    private var download: (String) -> ByteArray = { error("Unexpected file request") }
    private val commands = SettingsCommands(
        checkOwner = { if (!paired) throw CommandFailure("unpaired", "lost pairing") },
        report = { settings.report() },
        edit = { change ->
            change(settings).also {
                if (it != settings) it.save(context)
                settings = it
            }
        },
        wallpaper = { store },
        download = { download(it) },
    )

    private fun call(name: String, vararg args: Pair<String, Any>) = runBlocking {
        commands.execute(name, JSONObject(mapOf(*args)))
    }

    @Test fun commandsSetAbsoluteValuesAndRestoreAllPreferencesAfterReload() {
        assertEquals(DeviceSettings(), DeviceSettings.load(context))
        assertTrue(DeviceSettings.load(context).layoutSwap)
        repeat(2) {
            call("settings.set_night_mode", "enabled" to true)
            call("settings.set_layout_swap", "enabled" to false)
            call("settings.set_dlna_renderer", "enabled" to false)
            call("settings.set_call_mode", "mode" to "video")
            call("settings.set_wake_word", "enabled" to false)
            call("settings.set_sensitivity", "level" to "high")
        }
        settings = DeviceSettings.load(context)
        assertEquals(DeviceSettings(true, ConversationMode.VIDEO, false, WakeSensitivity.HIGH, layoutSwap = false, dlnaRenderer = false), settings)
        val reply = call("settings.get")
        assertTrue(reply.getBoolean("night_mode"))
        assertFalse(reply.getBoolean("layout_swap"))
        assertFalse(reply.getBoolean("dlna_renderer"))
        assertFalse(reply.getBoolean("wake_word_enabled"))
        assertEquals("high", reply.getString("sensitivity"))
        assertEquals("video", reply.getString("call_mode"))
        assertEquals("default", reply.getString("wallpaper"))
        assertEquals(0, reply.getInt("wallpaper_count"))
        assertEquals(30, reply.getInt("interval_minutes"))
        assertEquals(9, reply.length())
        call("settings.set_sensitivity", "level" to "default")
        assertEquals(WakeSensitivity.DEFAULT, DeviceSettings.load(context).sensitivity)
    }

    @Test fun localDlnaHostSurvivesRemoteChangesAndRestart() {
        assertTrue(DeviceSettings.load(context).discoverDlnaHost)
        settings = DeviceSettings.load(context).copy(dlnaHttpHost = "192.168.1.55")
        assertFalse(settings.discoverDlnaHost)
        settings.save(context)
        settings = DeviceSettings.load(context)
        call("settings.set_dlna_renderer", "enabled" to false)
        assertEquals("192.168.1.55", DeviceSettings.load(context).dlnaHttpHost)
        assertFalse(call("settings.get").toString().contains("192.168.1.55"))
        settings.copy(dlnaHttpHost = null).save(context)
        val automatic = DeviceSettings.load(context)
        assertNull(automatic.dlnaHttpHost)
        assertFalse(automatic.discoverDlnaHost)
        assertTrue(automatic.copy(dlnaRenderer = true).discoverDlnaHost)
    }

    @Test fun preservesLegacyVideoAfterRestart() {
        val prefs = context.getSharedPreferences("device_settings", android.content.Context.MODE_PRIVATE)
        prefs.edit().putBoolean("video", true).apply()
        settings = DeviceSettings.load(context)
        assertEquals(ConversationMode.VIDEO, settings.mode)
        call("settings.set_call_mode", "mode" to "audio")
        assertEquals(ConversationMode.AUDIO, DeviceSettings.load(context).mode)
    }

    @Test fun rejectsUnauthorizedAndInvalidChanges() {
        for ((name, params) in listOf(
            "settings.set_sensitivity" to ("level" to "max"),
            "settings.set_night_mode" to ("enabled" to "true"),
            "settings.set_layout_swap" to ("enabled" to "false"),
            "settings.set_call_mode" to ("mode" to "auto"),
            "settings.set_wake_word" to ("enabled" to 1)
        )) assertEquals("invalid_params", assertThrows(CommandFailure::class.java) { call(name, params) }.code)
        paired = false
        commands.commands().forEach {
            assertEquals("unpaired", assertThrows(CommandFailure::class.java) { call(it.name) }.code)
        }
        assertEquals(DeviceSettings(), settings)
    }

    @Test fun dashboardReportsOnlySlotSettingsAndSupportsAutoHiddenAndCustomUnits() {
        val initial = HomeConfig("https://private.example.org/api/websocket",
            mapOf(Slot.TEMPERATURE to "sensor.room"))
        fun HomeConfig.change(field: String, slot: String, value: String) =
            changeDisplay("dashboard.set_$field", JSONObject().put("slot", slot)
                .put(if (field == "entity") "entity_id" else field, value))
        val result = initial.change("entity", "monitor_light", "switch.desk")
            .change("icon", "monitor_light", "desk")
            .change("unit", "temperature", "°F")
        assertEquals(initial.endpoint, result.endpoint)
        assertEquals(ButtonIcon.DESK, result.icons[Slot.MONITOR_LIGHT])
        assertEquals("°F", result.units[Slot.TEMPERATURE])
        assertEquals(result, HomeConfig.fromJson(result.toJson()))
        val report = dashboardReport(result)
        assertFalse(report.toString().contains("private.example.org"))
        assertEquals("switch.desk", report.getJSONObject("monitor_light").getString("entity_id"))
        assertEquals("desk", report.getJSONObject("monitor_light").getString("icon"))
        assertEquals("", result.change("unit", "temperature", "hidden").units[Slot.TEMPERATURE])
        assertEquals("度", result.change("unit", "temperature", "度").units[Slot.TEMPERATURE])
        assertNull(result.change("unit", "temperature", "auto").units[Slot.TEMPERATURE])
        assertFalse(result.change("entity", "monitor_light", "").ids.containsKey(Slot.MONITOR_LIGHT))
        assertFalse(dashboardReport(null).getBoolean("configured"))
        assertThrows(CommandFailure::class.java) { initial.change("entity", "temperature", "") }
        assertThrows(CommandFailure::class.java) { initial.change("entity", "light", "lock.door") }
        assertThrows(CommandFailure::class.java) { initial.change("icon", "co2", "desk") }
        assertThrows(CommandFailure::class.java) { initial.change("unit", "co2", "°F") }
        assertThrows(CommandFailure::class.java) { initial.change("unit", "temperature", "1234567") }
        assertThrows(CommandFailure::class.java) { initial.change("entity", "endpoint", "sensor.test") }
    }

    @Test fun slideshowDownloadsInOrderAndFailedImportsLeaveTheAlbumUntouched() {
        val bitmap = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        val requested = mutableListOf<String>()
        download = { path ->
            requested.add(path)
            bitmap.eraseColor(if (path.endsWith("a.png")) Color.BLUE else Color.GREEN)
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }
        val paths = JSONArray(listOf("workspace/a.png", "workspace/b.png"))
        val output = call("wallpaper.set_slideshow", "paths" to paths, "interval_minutes" to 15)
        assertEquals("slideshow", output.getString("wallpaper"))
        assertEquals(2, output.getInt("wallpaper_count"))
        assertEquals(listOf("/fs/raw/workspace/a.png", "/fs/raw/workspace/b.png"), requested)
        val album = store.snapshot()
        assertEquals(15, album.minutes)
        assertEquals(Color.BLUE, store.current.value!!.getPixel(0, 0))
        store.refresh(album, album.start + 900_000L)
        assertEquals(Color.GREEN, store.current.value!!.getPixel(0, 0))
        call("wallpaper.set_interval", "interval_minutes" to 60)
        val saved = store.snapshot()
        assertEquals(album.files, saved.files)
        assertEquals(60, call("settings.get").getInt("interval_minutes"))
        assertThrows(CommandFailure::class.java) { call("wallpaper.set_interval", "interval_minutes" to -1) }
        assertThrows(CommandFailure::class.java) {
            call("wallpaper.set_slideshow", "paths" to JSONArray(List(7) { "workspace/a.png" }))
        }
        assertEquals(2, requested.size)
        val valid = download
        download = { if (it.endsWith("b.png")) byteArrayOf(1) else valid(it) }
        assertThrows(CommandFailure::class.java) { call("wallpaper.set_slideshow", "paths" to paths) }
        assertSame(saved, store.snapshot())
        assertEquals(2, saved.files.first().parentFile!!.listFiles()!!.size)
        call("wallpaper.reset")
        assertEquals(0, call("settings.get").getInt("wallpaper_count"))
    }

    @Test fun wallpaperIsValidatedSavedAndResetWithoutExposingFiles() {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        for (path in listOf("https://example.org/a.png", "workspace/../a.png", "workspace/%2e%2e/a.png", "a.jpg")) {
            assertThrows(CommandFailure::class.java) { call("wallpaper.set", "path" to path) }
        }
        download = { path ->
            assertEquals("/fs/raw/workspace/my%20photo.png", path)
            bytes
        }
        fun pick() = call("wallpaper.set", "path" to "workspace/my photo.png")
        assertEquals("custom", pick().getString("wallpaper"))
        assertEquals(Color.BLUE, store.current.value!!.getPixel(0, 0))
        val reloaded = WallpaperStore(folder.root)
        reloaded.restoreOnce()
        assertEquals(Color.BLUE, reloaded.current.value!!.getPixel(0, 0))
        download = { byteArrayOf(1, 2, 3) }
        assertThrows(CommandFailure::class.java) { pick() }
        download = { ByteArray(1_048_577) }
        assertThrows(CommandFailure::class.java) { pick() }
        download = { paired = false; bytes }
        assertEquals("unpaired", assertThrows(CommandFailure::class.java) { pick() }.code)
        paired = true
        assertEquals("custom", call("settings.get").getString("wallpaper"))
        call("wallpaper.reset")
        assertNull(store.current.value)
        assertNull(store.load())
    }
}
