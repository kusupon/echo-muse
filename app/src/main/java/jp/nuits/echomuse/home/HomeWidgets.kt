package jp.nuits.echomuse.home

import org.json.JSONObject
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal data class CalendarEvent(
    val summary: String,
    val start: String,
    val end: String,
    val location: String = "",
    val allDay: Boolean = false,
    val calendarId: String = "",
)

internal data class UpcomingEvent(
    val summary: String,
    val badge: String,
    val timeRange: String,
    val shortTime: String,
    val location: String = "",
    val urgent: Boolean = false,
    val ended: Boolean = false,
)

internal data class WeatherForecast(
    val high: Double? = null,
    val low: Double? = null,
    val precipitationProbability: Int? = null,
)

private val TIME_FMT = DateTimeFormatter.ofPattern("H:mm")
private val DATE_FMT = DateTimeFormatter.ofPattern("M/d")

internal fun parseCalendarEvents(result: JSONObject, entityId: String): List<CalendarEvent> =
    parseCalendarEvents(result, listOf(entityId))

internal fun parseCalendarEvents(result: JSONObject, entityIds: List<String>): List<CalendarEvent> {
    val response = result.optJSONObject("response") ?: return emptyList()
    val seen = HashSet<String>()
    return buildList {
        for (entityId in entityIds) {
            val events = response.optJSONObject(entityId)?.optJSONArray("events") ?: continue
            for (i in 0 until events.length()) {
                val item = events.optJSONObject(i) ?: continue
                val start = item.optString("start").trim()
                val end = item.optString("end").trim()
                val summary = item.optString("summary").trim().ifEmpty { "（無題）" }
                if (start.isEmpty()) continue
                val allDay = !start.contains('T')
                val key = "$summary|$start|$end|$allDay"
                if (!seen.add(key)) continue
                add(CalendarEvent(
                    summary = summary,
                    start = start,
                    end = end,
                    location = item.optString("location").trim(),
                    allDay = allDay,
                    calendarId = entityId,
                ))
            }
        }
    }
}

internal fun parseDailyForecast(result: JSONObject, entityId: String): WeatherForecast? {
    val response = result.optJSONObject("response") ?: return null
    val list = response.optJSONObject(entityId)?.optJSONArray("forecast") ?: return null
    if (list.length() == 0) return null
    val first = list.optJSONObject(0) ?: return null
    val high = (first.opt("temperature") as? Number)?.toDouble()
    val low = (first.opt("templow") as? Number)?.toDouble()
    val precip = (first.opt("precipitation_probability") as? Number)?.toDouble()?.roundToInt()
    if (high == null && low == null && precip == null) return null
    return WeatherForecast(high, low, precip)
}

internal fun selectUpcomingEvents(
    events: List<CalendarEvent>,
    now: ZonedDateTime,
    limit: Int = 3,
): List<UpcomingEvent> {
    val zone = now.zone
    val today = now.toLocalDate()
    val tomorrow = today.plusDays(1)

    data class Entry(
        val event: CalendarEvent,
        val sortTime: ZonedDateTime,
        val ongoing: Boolean,
        val ended: Boolean,
        val startLocal: ZonedDateTime?,
        val endLocal: ZonedDateTime?,
        val startDate: LocalDate,
        val endDate: LocalDate,
    )

    val active = events.mapNotNull { event ->
        if (event.allDay) {
            val startDate = parseDate(event.start) ?: return@mapNotNull null
            val rawEnd = parseDate(event.end) ?: startDate.plusDays(1)
            val endDate = if (rawEnd.isAfter(startDate)) rawEnd else startDate.plusDays(1)
            if (!endDate.isAfter(today)) return@mapNotNull null
            val displayDate = if (startDate.isBefore(today)) today else startDate
            val sortTime = displayDate.atStartOfDay(zone)
            Entry(event, sortTime, displayDate == today, false, null, null, displayDate, endDate)
        } else {
            val start = parseDateTime(event.start, zone) ?: return@mapNotNull null
            val end = parseDateTime(event.end, zone) ?: start.plusHours(1)
            val ended = !end.isAfter(now)
            // Keep today's finished events grayed out; drop earlier days.
            if (ended && end.toLocalDate().isBefore(today)) return@mapNotNull null
            val ongoing = !ended && !start.isAfter(now)
            Entry(event, start, ongoing, ended, start, end, start.toLocalDate(), end.toLocalDate())
        }
    }.sortedWith(
        compareBy<Entry>(
            // Active today timed -> today all-day -> today ended -> future days.
            {
                when {
                    it.ended -> 2
                    it.startDate.isAfter(today) -> 3
                    it.event.allDay -> 1
                    else -> 0
                }
            },
            { it.sortTime },
            { it.event.summary },
        ),
    )

    return active.take(limit).map { entry ->
        val ev = entry.event
        if (ev.allDay) {
            val dayLabel = when (entry.startDate) {
                today -> "今日"
                tomorrow -> "明日"
                else -> entry.startDate.format(DATE_FMT)
            }
            UpcomingEvent(
                summary = ev.summary,
                badge = dayLabel,
                timeRange = if (entry.startDate == today) "終日" else "$dayLabel · 終日",
                shortTime = if (entry.startDate == today) "終日" else dayLabel,
                location = ev.location,
                urgent = false,
                ended = false,
            )
        } else {
            val start = checkNotNull(entry.startLocal)
            val end = checkNotNull(entry.endLocal)
            val minutes = Duration.between(now, start).toMinutes()
            val badge = when {
                entry.ended -> "終了"
                entry.ongoing -> "進行中"
                minutes < 1 -> "まもなく"
                minutes < 60 -> "あと${minutes}分"
                start.toLocalDate() == today -> {
                    val hours = minutes / 60
                    val rem = minutes % 60
                    if (rem == 0L) "あと${hours}時間" else "あと${hours}時間${rem}分"
                }
                start.toLocalDate() == tomorrow -> "明日"
                else -> start.toLocalDate().format(DATE_FMT)
            }
            val startStr = start.format(TIME_FMT)
            val endStr = end.format(TIME_FMT)
            val prefix = when (start.toLocalDate()) {
                today -> ""
                tomorrow -> "明日 "
                else -> start.toLocalDate().format(DATE_FMT) + " "
            }
            val range = if (start.toLocalDate() == end.toLocalDate()) "$prefix$startStr – $endStr" else "$prefix$startStr"
            UpcomingEvent(
                summary = ev.summary,
                badge = badge,
                timeRange = range,
                shortTime = "$prefix$startStr",
                location = ev.location,
                urgent = !entry.ended && (entry.ongoing || minutes in 0..30),
                ended = entry.ended,
            )
        }
    }
}

private fun parseDate(text: String): LocalDate? =
    try { LocalDate.parse(text.take(10)) } catch (_: Exception) { null }

private fun parseDateTime(text: String, zone: ZoneId): ZonedDateTime? =
    try {
        OffsetDateTime.parse(text).atZoneSameInstant(zone)
    } catch (_: Exception) {
        try {
            LocalDateTime.parse(text).atZone(zone)
        } catch (_: Exception) {
            null
        }
    }

internal fun weatherLabel(condition: String): String = when (condition.lowercase()) {
    "sunny" -> "晴れ"
    "clear-night" -> "快晴"
    "partlycloudy" -> "晴れ時々曇り"
    "cloudy" -> "曇り"
    "rainy" -> "雨"
    "pouring" -> "大雨"
    "lightning" -> "雷"
    "lightning-rainy" -> "雷雨"
    "snowy" -> "雪"
    "snowy-rainy" -> "みぞれ"
    "fog" -> "霧"
    "windy", "windy-variant" -> "強風"
    "hail" -> "ひょう"
    "exceptional" -> "荒天"
    else -> condition.ifEmpty { "不明" }
}

internal fun formatTemp(value: Double): String {
    val rounded = (value * 10.0).roundToInt() / 10.0
    return if (rounded == rounded.toLong().toDouble()) rounded.toLong().toString() else rounded.toString()
}
