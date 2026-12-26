package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.home.UpcomingEvent
import jp.nuits.echomuse.home.formatTemp
import jp.nuits.echomuse.home.selectUpcomingEvents
import jp.nuits.echomuse.home.weatherLabel
import java.time.ZonedDateTime
import kotlin.math.cos
import kotlin.math.sin

private val pageSecondary = 0xFFD0DCF0.toInt()
private val pageAmber = 0xFFFFD48B.toInt()
private val pageBlue = 0xFF95CBFF.toInt()
private val endedTitle = 0xFFAAB8CE.toInt()
private val endedMeta = 0xFF8C9BB2.toInt()
private val endedBar = 0xFF6B7C96.toInt()
private val darkGlass = 0x720B1324.toInt()

private fun TextView.softShadow() {
    setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
}

private fun FrameLayout.placeChild(view: View, x: Int, y: Int, w: Int, h: Int) {
    addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
}

// Plan C: Highlight the next upcoming event with no redundant title header, followed by 2 upcoming rows.
internal class CalendarPage(
    context: Context,
    openHomeSettings: () -> Unit,
    openAppSettings: () -> Unit,
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
) : FrameLayout(context) {
    private val frame = addWidgetFrame()
    private val headerLabel = TextView(context).apply {
        text = "予定"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
        setTextColor(0xCCFFFFFF.toInt())
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        softShadow()
    }
    private val miniClockView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
        setTextColor(0xCCFFFFFF.toInt())
        includeFontPadding = false
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        softShadow()
        setOnClickListener { openAppSettings() }
    }
    private val primaryBar = GradientDrawable().apply {
        cornerRadius = 2.5f
        setColor(mint)
    }
    private val primaryTitle = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 27f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        softShadow()
    }
    private val primaryMeta = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        softShadow()
    }
    private val primaryCard = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val bar = View(context).apply { background = primaryBar }
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(primaryTitle, LinearLayout.LayoutParams(-1, -2))
            addView(primaryMeta, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        }
        addView(bar, LinearLayout.LayoutParams(5, 58).apply { marginEnd = 16 })
        addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
    }
    private val secondaryRows = List(4) { index -> SecondaryRow(context, if (index == 0) pageBlue else pageSecondary) }
    private var lastState: HomeState? = null
    private var lastMinuteKey: String = ""
    private var unconfigured = true

    init {
        frame.placeChild(headerLabel, 24, 18, 120, 28)
        frame.placeChild(miniClockView, 150, 18, 270, 28)
        frame.placeChild(primaryCard, 22, 52, 400, 88)
        secondaryRows.forEachIndexed { index, row ->
            frame.placeChild(row, 22, 154 + index * 58, 400, 52)
        }
        primaryCard.setOnClickListener { if (unconfigured) openHomeSettings() }
        renderEmpty("カレンダーを設定", "タップして Home Assistant を設定", configurable = true)
    }

    fun updateClock(timeText: String) {
        if (miniClockView.text.toString() != timeText) {
            miniClockView.text = timeText
            miniClockView.contentDescription = "$timeText、設定を開く"
        }
        if (lastMinuteKey != timeText) {
            lastMinuteKey = timeText
            lastState?.let { render(it, force = true) }
        }
    }

    fun render(state: HomeState, force: Boolean = false) {
        if (!force && lastState?.link == state.link &&
            lastState?.config?.ids?.get(Slot.CALENDAR) == state.config?.ids?.get(Slot.CALENDAR) &&
            lastState?.events == state.events && lastState?.eventsLoaded == state.eventsLoaded) {
            return
        }
        lastState = state
        val calendarIds = state.config?.calendarIds().orEmpty()
        if (calendarIds.isEmpty()) {
            renderEmpty("カレンダーを設定", "タップして Home Assistant を設定", configurable = true)
            return
        }
        if (state.link != Link.ONLINE) {
            val subtitle = if (calendarIds.size == 1) calendarIds[0] else "${calendarIds.size}件のカレンダー"
            renderEmpty(state.link.label, subtitle, configurable = false)
            return
        }
        if (!state.eventsLoaded) {
            renderEmpty("予定を読み込み中…", "", configurable = false)
            return
        }
        val upcoming = selectUpcomingEvents(state.events, clock(), limit = 4)
        if (upcoming.isEmpty()) {
            renderEmpty("予定はありません", "今日・明日の予定は見つかりませんでした", configurable = false)
            return
        }
        unconfigured = false
        val first = upcoming[0]
        if (first.ended) {
            // All remaining items have ended: list them uniformly without magnifying the first one.
            primaryCard.visibility = View.GONE
            secondaryRows.forEachIndexed { index, row ->
                val item = upcoming.getOrNull(index)
                if (item == null) {
                    row.visibility = View.GONE
                } else {
                    row.visibility = View.VISIBLE
                    (row.layoutParams as LayoutParams).topMargin = 54 + index * 54
                    row.requestLayout()
                    row.bind(item)
                }
            }
            return
        }

        primaryCard.visibility = View.VISIBLE
        primaryBar.setColor(if (first.urgent) pageAmber else mint)
        primaryTitle.text = first.summary
        primaryTitle.setTextColor(Color.WHITE)
        val meta = if (first.location.isEmpty()) first.timeRange else "${first.timeRange}  ·  ${first.location}"
        primaryMeta.text = meta
        primaryMeta.visibility = if (meta.isEmpty()) View.GONE else View.VISIBLE
        primaryMeta.setTextColor(pageSecondary)
        primaryCard.contentDescription = "${first.summary}、$meta"

        secondaryRows.forEachIndexed { index, row ->
            val item = if (index < 2) upcoming.getOrNull(index + 1) else null
            if (item == null) {
                row.visibility = View.GONE
            } else {
                row.visibility = View.VISIBLE
                (row.layoutParams as LayoutParams).topMargin = 154 + index * 58
                row.requestLayout()
                row.bind(item)
            }
        }
    }

    private fun renderEmpty(title: String, subtitle: String, configurable: Boolean) {
        unconfigured = configurable
        primaryCard.visibility = View.VISIBLE
        primaryBar.setColor(0x55FFFFFF)
        primaryTitle.text = title
        primaryTitle.setTextColor(Color.WHITE)
        primaryMeta.text = subtitle
        primaryMeta.setTextColor(pageSecondary)
        primaryMeta.visibility = if (subtitle.isEmpty()) View.GONE else View.VISIBLE
        primaryCard.contentDescription = if (subtitle.isEmpty()) title else "$title、$subtitle"
        secondaryRows.forEach { it.visibility = View.GONE }
    }

    private class SecondaryRow(context: Context, private val accent: Int) : LinearLayout(context) {
        private val barDrawable = GradientDrawable().apply {
            setColor(accent)
            cornerRadius = 2f
        }
        private val timeView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
            setTextColor(pageSecondary)
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            maxLines = 1
            softShadow()
        }
        private val summaryView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            softShadow()
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val bar = View(context).apply { background = barDrawable }
            addView(bar, LayoutParams(4, 28).apply { marginEnd = 14 })
            addView(timeView, LayoutParams(-2, -2).apply { marginEnd = 14 })
            addView(summaryView, LayoutParams(0, -2, 1f))
            visibility = View.GONE
        }

        fun bind(event: UpcomingEvent) {
            timeView.text = event.shortTime
            summaryView.text = event.summary
            val muted = event.ended
            barDrawable.setColor(if (muted) endedBar else accent)
            timeView.setTextColor(if (muted) endedMeta else pageSecondary)
            summaryView.setTextColor(if (muted) endedTitle else Color.WHITE)
            contentDescription = if (muted) "終了、${event.shortTime}、${event.summary}"
                else "${event.shortTime}、${event.summary}"
        }
    }
}

// Weather widget matching the borderless frosted 436 x 88 tile under Muse's avatar.
internal class WeatherCard(context: Context, openHomeSettings: () -> Unit) : FrameLayout(context) {
    private val pill = GradientDrawable().apply {
        cornerRadius = 26f
        setColor(darkGlass)
    }
    private val iconBadge = FrameLayout(context).apply {
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x22FFFFFF)
        }
    }
    private val iconView = WeatherIconView(context)
    private val conditionView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val detailView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
        setTextColor(pageSecondary)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val tempView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 30f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        maxLines = 1
    }
    private var lastState: HomeState? = null
    private var unconfigured = true

    init {
        background = pill
        iconBadge.placeChild(iconView, 2, 2, 48, 48)
        placeChild(iconBadge, 16, 18, 52, 52)
        val center = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(conditionView, LinearLayout.LayoutParams(-1, -2))
            addView(detailView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 3 })
        }
        placeChild(center, 80, 12, 222, 64)
        placeChild(tempView, 304, 14, 114, 60)
        setOnClickListener { if (unconfigured) openHomeSettings() }
        renderUnconfigured()
    }

    fun render(state: HomeState) {
        val id = state.config?.ids?.get(Slot.WEATHER)
        if (lastState?.link == state.link &&
            lastState?.config?.ids?.get(Slot.WEATHER) == id &&
            lastState?.entities?.get(id) == state.entities[id] &&
            lastState?.forecast == state.forecast) {
            return
        }
        lastState = state
        if (id == null) {
            renderUnconfigured()
            return
        }
        unconfigured = false
        val entity = state.entities[id]
        if (state.link != Link.ONLINE || entity == null || !entity.available) {
            iconView.setCondition("")
            conditionView.text = if (state.link != Link.ONLINE) state.link.label else "天気を取得不可"
            detailView.visibility = View.GONE
            tempView.text = "—"
            contentDescription = conditionView.text
            return
        }
        val label = weatherLabel(entity.state)
        iconView.setCondition(entity.state)
        conditionView.text = label
        val unit = entity.temperatureUnit?.ifEmpty { "°C" } ?: "°C"
        tempView.text = entity.temperature?.let { "${formatTemp(it)}$unit" } ?: "—"
        val forecast = state.forecast
        val parts = buildList {
            if (forecast?.high != null && forecast.low != null) {
                add("${formatTemp(forecast.high)}° / ${formatTemp(forecast.low)}°")
            } else if (forecast?.high != null) {
                add("最高 ${formatTemp(forecast.high)}°")
            }
            if (forecast?.precipitationProbability != null) {
                add("降水 ${forecast.precipitationProbability}%")
            }
        }
        val detail = parts.joinToString("  ·  ")
        detailView.text = detail
        detailView.visibility = if (detail.isEmpty()) View.GONE else View.VISIBLE
        contentDescription = buildString {
            append("天気、")
            append(label)
            if (tempView.text != "—") append("、${tempView.text}")
            if (detail.isNotEmpty()) append("、$detail")
        }
    }

    private fun renderUnconfigured() {
        unconfigured = true
        iconView.setCondition("sunny")
        conditionView.text = "天気を設定"
        detailView.text = "Home Assistant で天気を選択"
        detailView.visibility = View.VISIBLE
        tempView.text = ""
        contentDescription = "天気を設定、タップして Home Assistant を開く"
    }
}

private class WeatherIconView(context: Context) : View(context) {
    private var condition = ""
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val cloudPath = Path().apply {
        moveTo(12f, 32f)
        lineTo(35f, 32f)
        cubicTo(42f, 32f, 43f, 22f, 36f, 20f)
        cubicTo(35f, 12f, 22f, 10f, 18f, 18f)
        cubicTo(10f, 18f, 6f, 32f, 12f, 32f)
        close()
    }

    fun setCondition(next: String) {
        val normalized = next.lowercase()
        if (condition == normalized) return
        condition = normalized
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        when (condition) {
            "sunny" -> drawSun(canvas, 24f, 24f, 8.5f, 15.5f)
            "clear-night" -> {
                stroke.color = pageAmber
                val moon = Path().apply {
                    addArc(11f, 10f, 37f, 36f, -45f, 250f)
                    cubicTo(20f, 28f, 18f, 16f, 33f, 14f)
                }
                canvas.drawPath(moon, stroke)
            }
            "partlycloudy" -> {
                drawSun(canvas, 17f, 16f, 5.5f, 10.5f)
                stroke.color = Color.WHITE
                canvas.drawPath(cloudPath, stroke)
            }
            "rainy", "pouring", "hail" -> {
                stroke.color = pageBlue
                canvas.save()
                canvas.translate(0f, -4f)
                canvas.drawPath(cloudPath, stroke)
                canvas.restore()
                canvas.drawLine(17f, 33f, 14f, 41f, stroke)
                canvas.drawLine(25f, 33f, 22f, 41f, stroke)
                canvas.drawLine(33f, 33f, 30f, 41f, stroke)
            }
            "lightning", "lightning-rainy" -> {
                stroke.color = pageBlue
                canvas.save()
                canvas.translate(0f, -4f)
                canvas.drawPath(cloudPath, stroke)
                canvas.restore()
                stroke.color = pageAmber
                val bolt = Path().apply {
                    moveTo(26f, 29f); lineTo(20f, 37f); lineTo(25f, 37f); lineTo(21f, 44f)
                }
                canvas.drawPath(bolt, stroke)
            }
            "snowy", "snowy-rainy" -> {
                stroke.color = Color.WHITE
                canvas.save()
                canvas.translate(0f, -4f)
                canvas.drawPath(cloudPath, stroke)
                canvas.restore()
                stroke.color = pageBlue
                canvas.drawCircle(16f, 37f, 1.5f, stroke)
                canvas.drawCircle(24f, 39f, 1.5f, stroke)
                canvas.drawCircle(32f, 37f, 1.5f, stroke)
            }
            "fog" -> {
                stroke.color = pageSecondary
                canvas.drawLine(10f, 18f, 38f, 18f, stroke)
                canvas.drawLine(7f, 25f, 35f, 25f, stroke)
                canvas.drawLine(12f, 32f, 40f, 32f, stroke)
            }
            "windy", "windy-variant" -> {
                stroke.color = mint
                val wind = Path().apply {
                    moveTo(8f, 20f); lineTo(32f, 20f); cubicTo(38f, 20f, 38f, 12f, 32f, 12f)
                    moveTo(6f, 27f); lineTo(38f, 27f); cubicTo(43f, 27f, 43f, 35f, 36f, 35f)
                    moveTo(12f, 34f); lineTo(26f, 34f)
                }
                canvas.drawPath(wind, stroke)
            }
            else -> {
                stroke.color = Color.WHITE
                canvas.drawPath(cloudPath, stroke)
            }
        }
    }

    private fun drawSun(canvas: Canvas, cx: Float, cy: Float, radius: Float, rayOuter: Float) {
        stroke.color = pageAmber
        canvas.drawCircle(cx, cy, radius, stroke)
        val inner = radius + 3.5f
        for (i in 0 until 8) {
            val angle = i * Math.PI / 4.0
            val dx = cos(angle).toFloat()
            val dy = sin(angle).toFloat()
            canvas.drawLine(cx + dx * inner, cy + dy * inner, cx + dx * rayOuter, cy + dy * rayOuter, stroke)
        }
    }
}
