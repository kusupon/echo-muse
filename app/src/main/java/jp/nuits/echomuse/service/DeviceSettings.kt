package jp.nuits.echomuse.service

import android.content.Context
import jp.nuits.echomuse.audio.normalizeDlnaHost
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.wakeword.WakeSensitivity
import org.json.JSONObject

enum class ConversationMode(val key: String, val label: String) {
    AUDIO("audio", "音声通話"),
    VIDEO("video", "映像通話"),
}

// These preferences belong to the display, independent of Muse pairing and HA credentials.
data class DeviceSettings(
    val nightMode: Boolean = false,
    val mode: ConversationMode = ConversationMode.AUDIO,
    val wakeWord: Boolean = true,
    val sensitivity: WakeSensitivity = WakeSensitivity.DEFAULT,
    val layoutSwap: Boolean = true,
    val dlnaRenderer: Boolean = true,
    // Only a manual override is persisted. A discovered IP belongs to one HA connection.
    val dlnaHttpHost: String? = null,
) {
    internal val discoverDlnaHost get() = dlnaRenderer && dlnaHttpHost == null

    companion object {
        private fun preferences(context: Context) =
            context.getSharedPreferences("device_settings", Context.MODE_PRIVATE)

        fun load(context: Context): DeviceSettings {
            val prefs = preferences(context)
            val level = prefs.getString("sensitivity", null)
            val savedMode = prefs.getString("call_mode", null)
            return DeviceSettings(
                nightMode = prefs.getBoolean("night_mode", false),
                mode = ConversationMode.entries.find { it.key == savedMode }
                    ?: if (prefs.getBoolean("video", false)) ConversationMode.VIDEO else ConversationMode.AUDIO,
                wakeWord = prefs.getBoolean("wake_word", true),
                sensitivity = WakeSensitivity.entries.find { it.name == level } ?: WakeSensitivity.DEFAULT,
                layoutSwap = prefs.getBoolean("layout_swap", true),
                dlnaRenderer = prefs.getBoolean("dlna_renderer", true),
                dlnaHttpHost = prefs.getString("dlna_http_host", null)?.let(::normalizeDlnaHost),
            )
        }
    }

    fun save(context: Context) {
        preferences(context).edit()
            .putBoolean("night_mode", nightMode)
            .putString("call_mode", mode.key)
            .putBoolean("video", mode == ConversationMode.VIDEO)
            .putBoolean("wake_word", wakeWord)
            .putString("sensitivity", sensitivity.name)
            .putBoolean("layout_swap", layoutSwap)
            .putBoolean("dlna_renderer", dlnaRenderer)
            .putString("dlna_http_host", dlnaHttpHost)
            .apply()
    }

    internal fun report(): JSONObject = JSONObject()
        .put("night_mode", nightMode)
        .put("layout_swap", layoutSwap)
        .put("dlna_renderer", dlnaRenderer)
        .put("call_mode", mode.key)
        .put("wake_word_enabled", wakeWord)
        .put("sensitivity", sensitivity.name.lowercase())

    internal fun change(command: String, args: JSONObject): DeviceSettings {
        fun enabled() = args.opt("enabled") as? Boolean ?: invalidSetting("enabled must be boolean")
        return when (command) {
            "settings.set_night_mode" -> copy(nightMode = enabled())
            "settings.set_layout_swap" -> copy(layoutSwap = enabled())
            "settings.set_dlna_renderer" -> copy(dlnaRenderer = enabled())
            "settings.set_wake_word" -> copy(wakeWord = enabled())
            "settings.set_call_mode" -> copy(mode = ConversationMode.entries.find { it.key == args.opt("mode") }
                ?: invalidSetting("mode must be audio or video"))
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
