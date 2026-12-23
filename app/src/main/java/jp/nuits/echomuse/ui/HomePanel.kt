package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import jp.nuits.echomuse.home.ButtonIcon
import jp.nuits.echomuse.home.Entity
import jp.nuits.echomuse.home.sensorReading
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import kotlin.math.abs

private val secondary = 0xFFB6C6DF.toInt()
private val amber = 0xFFFFD48B.toInt()
private val blue = 0xFF95CBFF.toInt()

private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
    addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
}

// Move each column as one view so the touch targets follow the artwork.
internal class HomePanel(context: Context, openSettings: () -> Unit) : FrameLayout(context) {
    val clockColumn = FrameLayout(context)
    val avatarColumn = FrameLayout(context)
    private val indicator = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    private val status = FrameLayout(context).apply {
        place(View(context).apply { background = indicator }, 21, 7, 14, 14)
        setOnClickListener { openSettings() }
    }
    private val sensors = Slot.entries.filter { it.sensor }.map { Sensor(context, it) }
    private val lights = Slot.entries.filterNot { it.sensor }.map { LightButton(context, it) }
    private var displayed: HomeState? = null

    init {
        place(clockColumn, 0, 0, 480, 480)
        // The portrait and both switches share a local center at x = 231.
        place(avatarColumn, 480, 0, 462, 480)
        sensors.forEachIndexed { i, sensor -> clockColumn.place(sensor, 15 + 150 * i, 236, 150, 78) }
        lights.forEachIndexed { i, light -> avatarColumn.place(light, 13 + 236 * i, 346, 200, 88) }
        avatarColumn.place(status, 402, 18, 56, 56)
    }

    fun positionStatus(progress: Float) {
        // Change corners while invisible so the dot never travels across the portrait.
        status.alpha = (abs(progress - 0.5f) * 4f).coerceAtMost(1f)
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
        lights.forEach { it.render(state) }
        displayed = state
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
    private val accent = if (slot == Slot.LIGHT) amber else mint
    private val shape = GradientDrawable().apply { cornerRadius = 36f }
    private var displayed: HomeState? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.8f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var icon = slot.defaultIcon
    private var path = icon.path()

    init {
        background = shape
        contentDescription = slot.title
        isEnabled = false
        setOnClickListener { displayed?.let { HomeAssistant.client.switchLight(slot, it) } }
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
        val color = when {
            failed -> 0xFFFF898E.toInt()
            ready -> accent
            else -> secondary
        }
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
            !ready -> 0.35f
            busy -> 0.6f
            else -> 1f
        }
        shape.setColor(if (on) color else Color.TRANSPARENT)
        shape.setStroke(2, color)
        paint.color = if (on) 0xFF102039.toInt() else color
        invalidate()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isSelected
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate((width - 42) / 2f, (height - 42) / 2f)
        canvas.drawPath(path, paint)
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
