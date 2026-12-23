package jp.nuits.echomuse.service

import android.content.Context
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.wakeword.WakeSensitivity
import org.json.JSONObject

// These preferences belong to the display, independent of Muse pairing and HA credentials.
data class DeviceSettings(
    val nightMode: Boolean = false,
    val video: Boolean = false,
    val wakeWord: Boolean = true,
    val sensitivity: WakeSensitivity = WakeSensitivity.DEFAULT,
    val layoutSwap: Boolean = true,
) {
    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("device_settings", Context.MODE_PRIVATE)

        fun load(context: Context): DeviceSettings {
            val prefs = preferences(context)
            val level = prefs.getString("sensitivity", null)
            return DeviceSettings(
                nightMode = prefs.getBoolean("night_mode", false),
                video = prefs.getBoolean("video", false),
                wakeWord = prefs.getBoolean("wake_word", true),
                sensitivity = WakeSensitivity.entries.find { it.name == level } ?: WakeSensitivity.DEFAULT,
                layoutSwap = prefs.getBoolean("layout_swap", true),
            )
        }
    }

    fun save(context: Context) {
        preferences(context).edit()
            .putBoolean("night_mode", nightMode)
            .putBoolean("video", video)
            .putBoolean("wake_word", wakeWord)
            .putString("sensitivity", sensitivity.name)
            .putBoolean("layout_swap", layoutSwap)
            .apply()
    }

    internal fun report(): JSONObject = JSONObject()
        .put("night_mode", nightMode)
        .put("layout_swap", layoutSwap)
        .put("call_mode", if (video) "video" else "audio")
        .put("wake_word_enabled", wakeWord)
        .put("sensitivity", sensitivity.name.lowercase())

    internal fun change(command: String, args: JSONObject): DeviceSettings {
        fun enabled() = args.opt("enabled") as? Boolean ?: invalidSetting("enabled must be boolean")
        return when (command) {
            "settings.set_night_mode" -> copy(nightMode = enabled())
            "settings.set_layout_swap" -> copy(layoutSwap = enabled())
            "settings.set_wake_word" -> copy(wakeWord = enabled())
            "settings.set_call_mode" -> copy(video = when (args.opt("mode")) {
                "video" -> true
                "audio" -> false
                else -> invalidSetting("mode must be audio or video")
            })
            "settings.set_sensitivity" -> copy(sensitivity = when (args.opt("level")) {
                "low" -> WakeSensitivity.LOW
                "default" -> WakeSensitivity.DEFAULT
                "high" -> WakeSensitivity.HIGH
                else -> invalidSetting("level must be low, default or high")
            })
            else -> throw CommandFailure("unsupported", "Unknown settings command")
        }
    }
}

internal fun invalidSetting(message: String): Nothing = throw CommandFailure("invalid_params", message)
