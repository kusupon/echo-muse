package jp.nuits.echomuse.service

import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeClient
import jp.nuits.echomuse.home.HomeServiceException
import jp.nuits.echomuse.home.Link
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

internal class MusicCommands(
    private val checkOwner: () -> Unit,
    private val client: HomeClient = HomeAssistant.client,
) {
    fun commands(): List<Command> {
        fun text(description: String) = Parameter(JsonType.STRING, description)
        val mediaType = "media_type" to text("Optional type: track, album, artist, playlist or radio.")
        val artist = "artist" to text("Optional artist name to narrow the search.")
        val album = "album" to text("Optional album name to narrow the search.")
        return listOf(
            Command(
                name = "music.play",
                description = "Play music (e.g. Apple Music) via Home Assistant Music Assistant on the configured Echo Show / media_player.",
                required = mapOf("query" to text("Song, artist, album, playlist name, or Music Assistant URI.")),
                optional = mapOf(
                    mediaType,
                    artist,
                    album,
                    "enqueue" to text("Optional queue mode: play, replace, next or add."),
                    "radio_mode" to Parameter(JsonType.BOOLEAN, "Optional: true to continue with similar tracks."),
                ),
            ) { args -> execute("music.play", args) },
            Command(
                name = "music.search",
                description = "Search Music Assistant (including Apple Music) and return matching tracks, albums, artists or playlists with URIs.",
                required = mapOf("query" to text("Search query string.")),
                optional = mapOf(
                    mediaType,
                    artist,
                    album,
                    "limit" to Parameter(JsonType.INTEGER, "Max results per category (1-10, default 5)."),
                ),
            ) { args -> execute("music.search", args) },
            Command("music.pause", "Pause playback on the configured Home Assistant media_player.") { args ->
                execute("music.pause", args)
            },
            Command("music.resume", "Resume playback on the configured Home Assistant media_player.") { args ->
                execute("music.resume", args)
            },
            Command("music.next", "Skip to the next track on the configured Home Assistant media_player.") { args ->
                execute("music.next", args)
            },
            Command("music.previous", "Return to the previous track on the configured Home Assistant media_player.") { args ->
                execute("music.previous", args)
            },
            Command("music.stop", "Stop playback on the configured Home Assistant media_player.") { args ->
                execute("music.stop", args)
            },
            Command("music.now_playing", "Get current playback state, track, artist, album and volume from the configured Home Assistant media_player.") { args ->
                execute("music.now_playing", args)
            },
        )
    }

    internal suspend fun execute(name: String, args: JSONObject): JSONObject {
        checkOwner()
        return try {
            when (name) {
                "music.play" -> handlePlay(args)
                "music.search" -> handleSearch(args)
                "music.pause" -> handleTransport("media_pause", "pause")
                "music.resume" -> handleTransport("media_play", "resume")
                "music.next" -> handleTransport("media_next_track", "next")
                "music.previous" -> handleTransport("media_previous_track", "previous")
                "music.stop" -> handleTransport("media_stop", "stop")
                "music.now_playing" -> handleNowPlaying()
                else -> throw CommandFailure("unsupported", "Unknown music command: $name")
            }
        } catch (e: HomeServiceException) {
            throw CommandFailure(e.code, e.message)
        }
    }

    private suspend fun handlePlay(args: JSONObject): JSONObject {
        val query = (args.opt("query") as? String)?.trim().orEmpty()
        if (query.isEmpty()) invalidSetting("query must be a non-empty string")
        val mediaType = optionalEnum(args, "media_type", ALLOWED_MEDIA_TYPES)
        val enqueue = optionalEnum(args, "enqueue", ALLOWED_ENQUEUE)
        val artist = optionalString(args, "artist")
        val album = optionalString(args, "album")
        val radioMode = if (args.has("radio_mode") && !args.isNull("radio_mode")) {
            args.opt("radio_mode") as? Boolean ?: invalidSetting("radio_mode must be boolean")
        } else {
            null
        }
        client.playMusic(query, mediaType, artist, album, enqueue, radioMode)
        val playerId = client.configuredMediaPlayerId().orEmpty()
        return JSONObject()
            .put("status", "playing")
            .put("player_entity_id", playerId)
            .put("query", query)
            .apply {
                if (mediaType != null) put("media_type", mediaType)
                if (enqueue != null) put("enqueue", enqueue)
            }
    }

    private suspend fun handleSearch(args: JSONObject): JSONObject {
        val query = (args.opt("query") as? String)?.trim().orEmpty()
        if (query.isEmpty()) invalidSetting("query must be a non-empty string")
        val mediaType = optionalEnum(args, "media_type", ALLOWED_MEDIA_TYPES)
        val artist = optionalString(args, "artist")
        val album = optionalString(args, "album")
        val limit = if (args.has("limit") && !args.isNull("limit")) {
            val raw = (args.opt("limit") as? Number)?.toDouble()
                ?: invalidSetting("limit must be an integer from 1 to 10")
            if (raw % 1.0 != 0.0 || raw < 1.0 || raw > 10.0) {
                invalidSetting("limit must be an integer from 1 to 10")
            }
            raw.toInt()
        } else {
            5
        }
        val rawResult = client.searchMusic(query, mediaType, artist, album, limit)
        val body = rawResult.optJSONObject("response") ?: rawResult
        val compact = JSONObject().put("query", query)
        for (category in listOf("tracks", "albums", "artists", "playlists", "radio")) {
            val arr = body.optJSONArray(category) ?: continue
            val items = JSONArray()
            val count = minOf(arr.length(), limit)
            for (i in 0 until count) {
                val obj = arr.optJSONObject(i) ?: continue
                val entry = JSONObject()
                    .put("name", obj.optString("name"))
                    .put("uri", obj.optString("uri"))
                val artists = obj.optJSONArray("artists")
                if (artists != null && artists.length() > 0) {
                    val names = (0 until artists.length()).mapNotNull { idx ->
                        artists.optJSONObject(idx)?.optString("name")?.takeIf { it.isNotBlank() }
                    }
                    if (names.isNotEmpty()) entry.put("artist", names.joinToString(", "))
                }
                obj.optJSONObject("album")?.optString("name")?.takeIf { it.isNotBlank() }?.let {
                    entry.put("album", it)
                }
                items.put(entry)
            }
            if (items.length() > 0) compact.put(category, items)
        }
        return compact
    }

    private suspend fun handleTransport(service: String, actionLabel: String): JSONObject {
        client.mediaControl(service)
        return JSONObject()
            .put("player_entity_id", client.configuredMediaPlayerId().orEmpty())
            .put("action", actionLabel)
            .put("result", "sent")
    }

    private fun handleNowPlaying(): JSONObject {
        val state = client.state.value
        val playerId = client.configuredMediaPlayerId()
        if (playerId == null) {
            return JSONObject().put("configured", false)
        }
        val entity = state.entities[playerId]
        return JSONObject()
            .put("configured", true)
            .put("online", state.link == Link.ONLINE)
            .put("player_entity_id", playerId)
            .put("state", entity?.state ?: "unknown")
            .put("friendly_name", entity?.friendlyName ?: "")
            .put("title", entity?.mediaTitle ?: "")
            .put("artist", entity?.mediaArtist ?: "")
            .put("album", entity?.mediaAlbum ?: "")
            .put("muted", entity?.isVolumeMuted ?: false)
            .apply {
                entity?.volumeLevel?.let { put("volume_percent", (it * 100.0).roundToInt().coerceIn(0, 100)) }
            }
    }

    private fun optionalString(args: JSONObject, key: String): String? {
        if (!args.has(key) || args.isNull(key)) return null
        val value = args.opt(key) as? String ?: invalidSetting("$key must be a string")
        return value.trim().ifEmpty { null }
    }

    private fun optionalEnum(args: JSONObject, key: String, allowed: Set<String>): String? {
        val value = optionalString(args, key)?.lowercase() ?: return null
        if (value !in allowed) invalidSetting("$key must be one of: ${allowed.joinToString(", ")}")
        return value
    }

    companion object {
        private val ALLOWED_MEDIA_TYPES = setOf("track", "album", "artist", "playlist", "radio")
        private val ALLOWED_ENQUEUE = setOf("play", "replace", "next", "add")
    }
}
