package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import jp.nuits.echomuse.home.ButtonIcon
import jp.nuits.echomuse.home.Entity
import jp.nuits.echomuse.home.sensorReading
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import java.time.ZonedDateTime
import kotlin.math.abs

private val secondary = 0xFFB6C6DF.toInt()
private val amber = 0xFFFFD48B.toInt()
private val blue = 0xFF95CBFF.toInt()

internal fun darkControlBackground(radius: Float, playing: Boolean = false) =
    GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        if (playing) intArrayOf(0x8813233C.toInt(), 0x980A1426.toInt())
        else intArrayOf(0x780D1628, 0x8E080F1E.toInt()),
    ).apply { cornerRadius = radius }

private const val WIDGET_INSET = 30
private const val WIDGET_WIDTH = 444

// Align both upper widgets with the 284 px standby portrait.
internal fun FrameLayout.addWidgetFrame() = FrameLayout(context).also { frame ->
    frame.background = GradientDrawable().apply {
        cornerRadius = 26f
        setColor(Color.TRANSPARENT)
        setStroke(2, 0x38FFFFFF)
    }
    place(frame, WIDGET_INSET, WIDGET_INSET, WIDGET_WIDTH, 284)
}

private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
    addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
}

// Move each column as one view so the touch targets follow the artwork.
internal class HomePanel(
    context: Context,
    openHomeSettings: () -> Unit,
    openAppSettings: () -> Unit,
    clock: () -> ZonedDateTime = { ZonedDateTime.now() },
) : FrameLayout(context) {
    constructor(context: Context, openSettings: () -> Unit) : this(context, openSettings, openSettings)
    val clockColumn = FrameLayout(context)
    val clockControls = FrameLayout(context)
    val avatarColumn = FrameLayout(context)
    val clockPage = FrameLayout(context)
    private val leftPager = FrameLayout(context).apply { clipChildren = true; clipToPadding = true }
    private val leftTrack = FrameLayout(context)
    private val calendarPage = CalendarPage(context, openHomeSettings, openAppSettings, clock)
    private val musicPage = MusicPage(context, openHomeSettings, openAppSettings)
    private val rightBottomPager = FrameLayout(context).apply { clipChildren = true; clipToPadding = true }
    private val rightBottomTrack = FrameLayout(context)
    private val lightRow = FrameLayout(context)
    private val miniMusicPlayer = MiniMusicPlayer(context) { setPage(2, animate = true) }
    private val weatherCard = WeatherCard(context, openHomeSettings)
    private val volumeCard = VolumeCard(context, openHomeSettings)
    private val pageDots = PageDots(context)
    private var compactLights = false
    private val indicator = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val status = FrameLayout(context).apply {
        place(View(context).apply { background = indicator }, 21, 7, 14, 14)
        setOnClickListener { openHomeSettings() }
    }
    private val sensors = Slot.entries.filter { it.sensor }.map { Sensor(context, it) }
    private val lights = Slot.entries.filter { it.light }.map { LightButton(context, it) }
    private var displayed: HomeState? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var ignoreGesture = false
    private var dragStartProgress = 0f
    private var velocity: VelocityTracker? = null
    private var pageAnimator: ValueAnimator? = null
    var currentPage = 0
        private set
    private var pageProgress = 0f

    init {
        place(clockColumn, 0, 0, COLUMN_WIDTH, 480)
        // The portrait and both switches share a local center at x = 231.
        place(avatarColumn, 480, 0, 462, 480)

        leftTrack.place(clockPage, 0, 0, 480, LEFT_PAGE_HEIGHT)
        leftTrack.place(calendarPage, 0, LEFT_PAGE_HEIGHT, 480, LEFT_PAGE_HEIGHT)
        leftTrack.place(musicPage, 0, LEFT_PAGE_HEIGHT * 2, 480, LEFT_PAGE_HEIGHT)
        leftPager.place(leftTrack, 0, 0, 480, LEFT_PAGE_HEIGHT * PAGE_COUNT)
        clockColumn.place(leftPager, 0, 0, 480, LEFT_PAGE_HEIGHT)
        clockColumn.place(pageDots, (WIDGET_INSET - 8) / 2, 134, 8, 76)
        clockColumn.place(clockControls, 0, 346, COLUMN_WIDTH, RIGHT_BOTTOM_HEIGHT)

        sensors.forEachIndexed { i, sensor -> clockPage.place(sensor, 15 + 150 * i, 236, 150, 78) }

        lights.forEachIndexed { i, light -> lightRow.place(light, 226 * i, 0, 210, RIGHT_BOTTOM_HEIGHT) }
        miniMusicPlayer.visibility = View.GONE
        lightRow.place(miniMusicPlayer, 216, 0, 220, RIGHT_BOTTOM_HEIGHT)
        rightBottomTrack.place(lightRow, 0, 0, 436, RIGHT_BOTTOM_HEIGHT)
        rightBottomTrack.place(weatherCard, 0, RIGHT_BOTTOM_HEIGHT, 436, RIGHT_BOTTOM_HEIGHT)
        rightBottomTrack.place(volumeCard, 0, RIGHT_BOTTOM_HEIGHT * 2, 436, RIGHT_BOTTOM_HEIGHT)
        rightBottomPager.place(rightBottomTrack, 0, 0, 436, RIGHT_BOTTOM_HEIGHT * PAGE_COUNT)
        avatarColumn.place(rightBottomPager, 13, 346, 436, RIGHT_BOTTOM_HEIGHT)
        avatarColumn.place(status, 402, 18, 56, 56)
        positionForSwap(0f)
        applyPageProgress(0f)
    }

    fun updateClock(timeText: String) {
        calendarPage.updateClock(timeText)
        musicPage.updateClock(timeText)
    }

    fun setPage(index: Int, animate: Boolean = true) {
        val target = index.coerceIn(0, MAX_PAGE)
        val changed = currentPage != target
        currentPage = target
        if (changed && target == 1) HomeAssistant.client.refreshCalendarIfStale()
        pageAnimator?.cancel()
        val end = target.toFloat()
        if (!animate || pageProgress == end) {
            applyPageProgress(end)
            return
        }
        val start = pageProgress
        pageAnimator = ValueAnimator.ofFloat(start, end).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener { applyPageProgress(it.animatedValue as Float) }
            start()
        }
    }

    fun settlePage() {
        pageAnimator?.cancel()
        pageAnimator = null
        dragging = false
        recycleVelocity()
        applyPageProgress(currentPage.toFloat())
    }

    private fun applyPageProgress(progress: Float) {
        pageProgress = progress
        leftTrack.translationY = -LEFT_PAGE_HEIGHT * progress
        rightBottomTrack.translationY = -RIGHT_BOTTOM_HEIGHT * progress
        // The pager clips translated pages without changing their Android visibility.
        miniMusicPlayer.setMarqueeActive(progress == 0f)
        musicPage.setMarqueeActive(progress == 2f)
        volumeCard.setMarqueeActive(progress == 2f)
        pageDots.setProgress(progress.coerceIn(0f, MAX_PAGE.toFloat()))
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
                // Avoid fighting Android's bottom-edge transient navigation bar gesture.
                ignoreGesture = height > 0 && downY > height - 28f
                dragStartProgress = pageProgress
                recycleVelocity()
                if (!ignoreGesture) {
                    velocity = VelocityTracker.obtain().apply { addMovement(ev) }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (ignoreGesture) return false
                velocity?.addMovement(ev)
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (abs(dy) > touchSlop && abs(dy) > abs(dx) * 1.25f) {
                    dragging = true
                    pageAnimator?.cancel()
                    dragStartProgress = pageProgress
                    downY = ev.y
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                recycleVelocity()
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (ignoreGesture) return false
        velocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (!dragging && abs(dy) > touchSlop && abs(dy) > abs(event.x - downX) * 1.25f) {
                    dragging = true
                    pageAnimator?.cancel()
                    dragStartProgress = pageProgress
                    downY = event.y
                }
                if (dragging) {
                    val delta = -(event.y - downY) / LEFT_PAGE_HEIGHT.toFloat()
                    val raw = dragStartProgress + delta
                    val maxP = MAX_PAGE.toFloat()
                    val damped = when {
                        raw < 0f -> raw * 0.25f
                        raw > maxP -> maxP + (raw - maxP) * 0.25f
                        else -> raw
                    }
                    applyPageProgress(damped)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    val vy = velocity?.run {
                        computeCurrentVelocity(1000)
                        yVelocity
                    } ?: 0f
                    recycleVelocity()
                    val target = when {
                        vy < -350f -> (currentPage + 1).coerceAtMost(MAX_PAGE)
                        vy > 350f -> (currentPage - 1).coerceAtLeast(0)
                        pageProgress > currentPage + 0.22f -> (currentPage + 1).coerceAtMost(MAX_PAGE)
                        pageProgress < currentPage - 0.22f -> (currentPage - 1).coerceAtLeast(0)
                        else -> currentPage
                    }
                    setPage(target, animate = true)
                    return true
                }
                recycleVelocity()
            }
        }
        return super.onTouchEvent(event)
    }

    private fun recycleVelocity() {
        velocity?.recycle()
        velocity = null
    }

    fun positionForSwap(progress: Float) {
        // Keep the outer margin equal to the top margin on either side of the screen.
        val offset = (COLUMN_WIDTH - WIDGET_WIDTH - 2 * WIDGET_INSET) * progress
        calendarPage.translationX = offset
        musicPage.translationX = offset
        // Anchor the shared controls to the widget center, independently of page swipes.
        clockControls.translationX = WIDGET_INSET + WIDGET_WIDTH / 2f + offset - COLUMN_WIDTH / 2f
        // Change sides while invisible so neither indicator crosses the content.
        status.alpha = (abs(progress - 0.5f) * 4f).coerceAtMost(1f)
        pageDots.alpha = status.alpha
        pageDots.translationX = if (progress < 0.5f) 0f
            else (clockColumn.width - pageDots.right - pageDots.left).toFloat()
        status.translationX = if (progress < 0.5f) 0f
            else (avatarColumn.width - status.right - status.left).toFloat()
    }

    fun render(state: HomeState) {
        if (displayed == state) return
        if (displayed?.link != state.link) {
            status.contentDescription = "Home Assistant、${state.link.label}、設定を開く"
            indicator.setColor(when (state.link) {
                Link.ONLINE -> mint
                Link.CONNECTING, Link.RETRY -> amber
                Link.UNSET -> secondary
                else -> 0xFFFF898E.toInt()
            })
        }
        sensors.forEach { sensor ->
            val id = state.config?.ids?.get(sensor.slot)
            val unit = state.config?.units?.get(sensor.slot)
            if (displayed?.link != state.link || displayed?.config != state.config ||
                displayed?.entities?.get(id) != state.entities[id]) {
                sensor.render(id?.let(state.entities::get), id != null, state.link, unit)
            }
        }
        val hasMediaPlayer = state.config?.ids?.containsKey(Slot.MEDIA_PLAYER) == true
        if (compactLights != hasMediaPlayer) {
            compactLights = hasMediaPlayer
            lights.forEachIndexed { i, light ->
                val lp = light.layoutParams as FrameLayout.LayoutParams
                if (hasMediaPlayer) {
                    lp.width = 96
                    lp.leftMargin = 106 * i
                } else {
                    lp.width = 210
                    lp.leftMargin = 226 * i
                }
                light.requestLayout()
            }
            miniMusicPlayer.visibility = if (hasMediaPlayer) View.VISIBLE else View.GONE
        }
        lights.forEach { it.render(state) }
        miniMusicPlayer.render(state)
        calendarPage.render(state)
        weatherCard.render(state)
        musicPage.render(state)
        volumeCard.render(state)
        displayed = state
    }

    private companion object {
        const val COLUMN_WIDTH = 480
        const val PAGE_COUNT = 3
        const val MAX_PAGE = PAGE_COUNT - 1
        const val LEFT_PAGE_HEIGHT = 336
        const val RIGHT_BOTTOM_HEIGHT = 88
    }
}

private class PageDots(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f

    fun setProgress(value: Float) {
        if (progress == value) return
        progress = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val gap = 8f
        val heights = FloatArray(3) { i ->
            val dist = abs(progress - i).coerceAtMost(1f)
            16f - 10f * dist
        }
        val totalH = heights.sum() + gap * (heights.size - 1)
        var y = (height - totalH) / 2f
        for (i in heights.indices) {
            val dist = abs(progress - i)
            paint.color = if (dist < 0.5f) mint else 0x55FFFFFF
            canvas.drawRoundRect(cx - 2.5f, y, cx + 2.5f, y + heights[i], 3f, 3f, paint)
            y += heights[i] + gap
        }
    }
}

private class Sensor(context: Context, val slot: Slot) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val accent = when (slot) {
        Slot.TEMPERATURE -> amber
        Slot.HUMIDITY -> blue
        else -> mint
    }
    private var value = ""
    private var unit = ""
    private var size = 39f
    private var valueX = 0f
    private var unitX = 0f

    fun render(entity: Entity?, configured: Boolean, link: Link, requestedUnit: String?) {
        val reading = if (entity?.available == true) sensorReading(slot, entity, requestedUnit) else null
        val next = when {
            !configured || link != Link.ONLINE -> "—"
            entity == null -> "未検出"
            reading == null -> "取得不可"
            else -> reading.first.take(10)
        }
        val nextUnit = (reading?.second ?: requestedUnit ?: entity?.unit ?: slot.unit).take(6)
        if (value == next && unit == nextUnit) return
        value = next
        unit = nextUnit
        contentDescription = "${slot.title} $value $unit"
        paint.textSize = 20f
        val unitWidth = paint.measureText(unit)
        val space = (136f - unitWidth).coerceAtLeast(28f)
        size = if (reading != null) 39f else 22f
        paint.textSize = size
        val measured = paint.measureText(value)
        if (measured > space) size *= space / measured
        paint.textSize = size
        val valueWidth = paint.measureText(value)
        valueX = (150f - valueWidth - (if (unit.isEmpty()) 0f else 6f) - unitWidth) / 2
        unitX = valueX + valueWidth + 6f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = Color.WHITE
        paint.textSize = size
        canvas.drawText(value, valueX, 54f, paint)
        paint.color = accent
        paint.textSize = 20f
        canvas.drawText(unit, unitX, 53f, paint)
    }
}

private class LightButton(context: Context, private val slot: Slot) : View(context) {
    private val offBackground = darkControlBackground(26f)
    private val onBackground = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.WHITE, 0xFFFFF4D9.toInt()),
    ).apply {
        cornerRadius = 26f
        setStroke(1, 0xAAFFFFFF.toInt())
    }
    private var displayed: HomeState? = null
    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 3.1f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var icon = slot.defaultIcon
    private var path = icon.path()

    init {
        contentDescription = slot.title
        isEnabled = false
        setOnClickListener { displayed?.let { HomeAssistant.client.switchLight(slot, it) } }
        applyColors()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEnabled) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    animate().scaleX(1f).scaleY(1f).setDuration(140).start()
            }
        }
        return super.onTouchEvent(event)
    }

    fun render(state: HomeState) {
        val id = state.config?.ids?.get(slot)
        val entity = state.entities[id]
        val busy = id in state.pending
        val failed = id in state.failed
        val previous = displayed
        displayed = state
        if (previous != null && previous.config == state.config && previous.link == state.link &&
            previous.entities[id] == entity && (id in previous.pending) == busy &&
            (id in previous.failed) == failed) return

        val chosen = state.config?.icons?.get(slot) ?: slot.defaultIcon
        if (icon != chosen) {
            icon = chosen
            path = chosen.path()
        }
        val ready = state.link == Link.ONLINE && entity?.canSwitch == true
        val on = ready && entity?.on == true
        isEnabled = ready && !busy
        isSelected = on
        stateDescription = when {
            id == null -> "未設定"
            state.link != Link.ONLINE -> "未接続"
            !ready -> "取得不可"
            busy -> "操作中"
            failed -> "操作に失敗"
            on -> "点灯"
            else -> "消灯"
        }
        alpha = when {
            !ready -> 0.45f
            busy -> 0.72f
            else -> 1f
        }
        applyColors(ready, on, failed)
        invalidate()
    }

    private fun applyColors(ready: Boolean = false, on: Boolean = false, failed: Boolean = false) {
        background = if (on) onBackground else offBackground
        if (on) {
            badgePaint.color = if (failed) 0x33FF6B72 else amber
            iconPaint.color = if (failed) 0xFFAD2033.toInt() else 0xFF182942.toInt()
        } else {
            badgePaint.color = if (failed) 0x30FF6B72 else 0x14FFFFFF
            iconPaint.color = when {
                failed -> 0xFFFF6B72.toInt()
                ready -> 0xCCFFFFFF.toInt()
                else -> secondary
            }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isSelected
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx, cy, 27f, badgePaint)
        canvas.save()
        val scale = 0.78f
        canvas.translate(cx - 21f * scale, cy - 21f * scale)
        canvas.scale(scale, scale)
        canvas.drawPath(path, iconPaint)
        canvas.restore()
    }
}

internal fun ButtonIcon.path() = Path().apply {
    when (this@path) {
        ButtonIcon.BULB -> {
            moveTo(15f, 30f)
            cubicTo(15f, 25f, 8f, 24f, 8f, 16f)
            cubicTo(8f, -1f, 34f, -1f, 34f, 16f)
            cubicTo(34f, 24f, 27f, 25f, 27f, 30f)
            close()
            moveTo(16f, 35f)
            lineTo(26f, 35f)
            moveTo(19f, 39f)
            lineTo(23f, 39f)
        }
        ButtonIcon.MONITOR -> {
            moveTo(10f, 3f)
            lineTo(32f, 3f)
            addRoundRect(2f, 10f, 40f, 32f, 3f, 3f, Path.Direction.CW)
            moveTo(21f, 32f)
            lineTo(21f, 39f)
            moveTo(13f, 39f)
            lineTo(29f, 39f)
        }
        ButtonIcon.DESK -> {
            moveTo(6f, 38f); lineTo(27f, 38f)
            moveTo(13f, 38f); lineTo(5f, 19f); lineTo(19f, 7f); lineTo(24f, 11f)
            moveTo(16f, 20f); lineTo(23f, 11f); lineTo(31f, 11f)
            lineTo(39f, 20f); close()
            moveTo(27f, 26f); lineTo(27f, 30f)
        }
        ButtonIcon.CEILING -> {
            moveTo(21f, 3f); lineTo(21f, 11f)
            moveTo(4f, 26f); cubicTo(6f, 6f, 36f, 6f, 38f, 26f); close()
            moveTo(15f, 26f); cubicTo(15f, 36f, 27f, 36f, 27f, 26f)
        }
        ButtonIcon.PLUG -> {
            moveTo(13f, 4f); lineTo(13f, 14f)
            moveTo(29f, 4f); lineTo(29f, 14f)
            moveTo(7f, 14f); lineTo(35f, 14f); lineTo(35f, 19f)
            cubicTo(35f, 36f, 7f, 36f, 7f, 19f); close()
            moveTo(21f, 32f); lineTo(21f, 39f)
        }
        ButtonIcon.POWER -> {
            addArc(5f, 6f, 37f, 38f, -55f, 290f)
            moveTo(21f, 3f); lineTo(21f, 21f)
        }
    }
}
