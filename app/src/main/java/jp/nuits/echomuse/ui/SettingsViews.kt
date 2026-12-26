package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.TextView

internal val settingsBackground = 0xFF11172E.toInt()
internal val settingsSecondary = 0xFFB4C1DF.toInt()
internal const val settingsRule = 0x21FFFFFF
internal const val settingsTop = 28
internal val mint = 0xFF9AF4E3.toInt()
internal val ink = 0xFF072E36.toInt()

internal fun Context.label(value: String, size: Int, bold: Boolean = false) = TextView(this).apply {
    text = value
    setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
    setTextColor(Color.WHITE)
    gravity = Gravity.CENTER
    includeFontPadding = false
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

internal fun Context.settingsTitle(value: String) = label(value, 30, true).apply {
    gravity = Gravity.TOP or Gravity.START
    // Align the visible glyphs with the button edges, including fallback Japanese fonts.
    val bounds = Rect()
    paint.getTextBounds(value, 0, value.length, bounds)
    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        translationY = -(baseline + bounds.top).toFloat()
    }
}

internal fun TextView.icon(id: Int, size: Int, color: Int = Color.WHITE) {
    val image = context.getDrawable(id)!!.mutate()
    image.setTint(color)
    image.setBounds(0, 0, size, size)
    compoundDrawablePadding = 10
    setCompoundDrawables(image, null, null, null)
}

internal fun Context.roundButton(id: Int, description: String, action: () -> Unit) = label("", 1).apply {
    background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
    icon(id, 26)
    setPadding(14, 0, 14, 0)
    contentDescription = description
    setOnClickListener { action() }
}

internal fun roundedBg(
    fillColor: Int,
    radiusPx: Float,
    strokeColor: Int = 0,
    strokeWidthPx: Int = 0,
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = radiusPx
    setColor(fillColor)
    if (strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
}

internal fun Context.choice(value: String, selected: Boolean = false) = label(value, 19, true).apply {
    maxLines = 1
    selectOption(selected)
}

internal fun TextView.selectOption(selected: Boolean) {
    if (tag == selected) return
    tag = selected
    isSelected = selected
    setTextColor(if (selected) ink else Color.WHITE)
    background = if (selected) roundedBg(mint, 24f) else roundedBg(0x12FFFFFF, 24f, 0x2BFFFFFF, 1)
}

internal fun Activity.confirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
): AlertDialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
    .setTitle(title)
    .setMessage(message)
    .setNegativeButton("キャンセル", null)
    .setPositiveButton(confirmLabel) { _, _ -> onConfirm() }
    .create().also { dialog ->
        // Call show() first so AlertDialog finishes requestFeature() before touching insetsController.
        dialog.show()
        dialog.window?.applyImmersiveFullscreen()
    }
