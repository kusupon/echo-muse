package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import jp.nuits.echomuse.home.ButtonIcon
import jp.nuits.echomuse.home.EntityOption
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.home.unitChoices

internal fun EditText.onEdit(change: () -> Unit) {
    addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = change()
        override fun afterTextChanged(s: Editable?) = Unit
    })
}

private fun Context.column() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    setPadding(40, 8, 40, 0)
}

internal fun Activity.entityPicker(
    slot: Slot, options: List<EntityOption>, selected: String, choose: (String) -> Unit,
): AlertDialog {
    val candidates = options.filter { slot.accepts(it.id) }
        .sortedByDescending { if (it.id == selected) 2 else if (it.preferred(slot)) 1 else 0 }
    var results = candidates
    val search = EditText(this).apply {
        hint = "機器名またはエンティティIDで検索"
        styleInput()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val body = column().apply { isFocusableInTouchMode = true }
    val empty = formLabel("該当する機器がありません。", 19)
    val adapter = object : BaseAdapter() {
        override fun getCount() = results.size
        override fun getItem(position: Int) = results[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? LinearLayout ?: LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 7, 0, 7)
                minimumHeight = 56
                addView(context.formLabel("", 19).apply { maxLines = 1 }, -1, 30)
                addView(context.formLabel("", 15).apply {
                    maxLines = 1
                    setTextColor(settingsSecondary)
                }, -1, 24)
            }
            val option = getItem(position)
            val title = row.getChildAt(0) as TextView
            val unit = if (option.unit.isEmpty()) "" else "    ${option.unit}"
            title.text = "${option.name}$unit"
            title.setTextColor(if (option.id == selected) mint else Color.WHITE)
            val identifier = row.getChildAt(1) as TextView
            identifier.text = option.id
            identifier.visibility = if (option.name == option.id) View.GONE else View.VISIBLE
            return row
        }
    }
    val list = ListView(this).apply {
        this.adapter = adapter
        emptyView = empty
        divider = ColorDrawable(settingsRule)
        dividerHeight = 1
    }
    body.addView(search, -1, 56)
    body.addView(View(this).apply { setBackgroundColor(settingsRule) }, -1, 1)
    body.addView(empty, -1, 56)
    body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    val reset = choice("選択を解除").apply { visibility = if (selected.isBlank()) View.GONE else View.VISIBLE }
    val dialog = settingsDialog("${slot.title}のエンティティを選択", body, null, reset)
    reset.setOnClickListener { choose(""); dialog.dismiss() }
    search.onEdit {
        val query = search.text.toString().trim()
        results = if (query.isEmpty()) candidates else candidates.filter { it.matches(query) }
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }
    list.setOnItemClickListener { _, _, position, _ ->
        choose(results[position].id)
        dialog.dismiss()
    }
    return dialog
}

internal fun Activity.multiEntityPicker(
    slot: Slot, options: List<EntityOption>, selected: List<String>, choose: (List<String>) -> Unit,
): AlertDialog {
    val chosen = linkedSetOf<String>().apply { addAll(selected) }
    val candidates = options.filter { slot.accepts(it.id) }
        .sortedByDescending { if (it.id in chosen) 2 else if (it.preferred(slot)) 1 else 0 }
    var results = candidates
    val search = EditText(this).apply {
        hint = "カレンダー名またはエンティティIDで検索"
        styleInput()
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }
    val body = column().apply { isFocusableInTouchMode = true }
    val empty = formLabel("該当するカレンダーがありません。", 19)
    val adapter = object : BaseAdapter() {
        override fun getCount() = results.size
        override fun getItem(position: Int) = results[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = convertView as? LinearLayout ?: LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 7, 0, 7)
                minimumHeight = 56
                addView(context.formLabel("", 19).apply { maxLines = 1 }, -1, 30)
                addView(context.formLabel("", 15).apply {
                    maxLines = 1
                    setTextColor(settingsSecondary)
                }, -1, 24)
            }
            val option = getItem(position)
            val active = option.id in chosen
            val title = row.getChildAt(0) as TextView
            title.text = (if (active) "✓  " else "○  ") + option.name
            title.setTextColor(if (active) mint else Color.WHITE)
            val identifier = row.getChildAt(1) as TextView
            identifier.text = option.id
            identifier.visibility = if (option.name == option.id) View.GONE else View.VISIBLE
            return row
        }
    }
    val list = ListView(this).apply {
        this.adapter = adapter
        emptyView = empty
        divider = ColorDrawable(settingsRule)
        dividerHeight = 1
    }
    body.addView(search, -1, 56)
    body.addView(View(this).apply { setBackgroundColor(settingsRule) }, -1, 1)
    body.addView(empty, -1, 56)
    body.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
    val reset = choice("すべて解除")
    val apply = choice("決定", true)
    fun updateButtons() {
        reset.visibility = if (chosen.isEmpty()) View.GONE else View.VISIBLE
        apply.text = if (chosen.isEmpty()) "決定" else "決定（${chosen.size}）"
    }
    updateButtons()
    val dialog = settingsDialog("${slot.title}を選択（複数可）", body, null, reset, apply)
    reset.setOnClickListener {
        chosen.clear()
        updateButtons()
        adapter.notifyDataSetChanged()
    }
    apply.setOnClickListener {
        choose(chosen.toList())
        dialog.dismiss()
    }
    search.onEdit {
        val query = search.text.toString().trim()
        results = if (query.isEmpty()) candidates else candidates.filter { it.matches(query) }
        adapter.notifyDataSetChanged()
        list.setSelection(0)
    }
    list.setOnItemClickListener { _, _, position, _ ->
        val id = results[position].id
        if (!chosen.add(id)) chosen.remove(id)
        updateButtons()
        adapter.notifyDataSetChanged()
    }
    return dialog
}

internal fun Activity.iconPicker(slot: Slot, selected: ButtonIcon, choose: (ButtonIcon) -> Unit): AlertDialog {
    val body = column()
    val dialog = settingsDialog("${slot.title}のアイコン", ScrollView(this).apply { addView(body) })
    for (group in ButtonIcon.entries.chunked(3)) {
        val row = LinearLayout(this)
        for (icon in group) {
            val symbol = icon.path()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (icon == selected) ink else Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 2.8f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val cell = object : TextView(this) {
                override fun onDraw(canvas: Canvas) {
                    super.onDraw(canvas)
                    canvas.save()
                    canvas.translate((width - 42) / 2f, 32f)
                    canvas.drawPath(symbol, paint)
                    canvas.restore()
                }
            }.apply {
                selectOption(icon == selected)
                text = icon.title
                typeface = Typeface.DEFAULT_BOLD
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
                gravity = Gravity.CENTER
                setPadding(0, 60, 0, 0)
                setOnClickListener { choose(icon); dialog.dismiss() }
            }
            row.addView(cell, LinearLayout.LayoutParams(0, 156, 1f).apply { setMargins(7, 10, 7, 10) })
        }
        body.addView(row)
    }
    return dialog
}

internal fun Activity.unitPicker(slot: Slot, selected: String?, choose: (String?) -> Unit): AlertDialog {
    val body = column()
    val dialog = settingsDialog("${slot.title}の表示単位", ScrollView(this).apply { addView(body) })
    val options = listOf(null, "") + slot.unitChoices
    body.addView(formLabel("表示単位"), -1, 60)
    val row = LinearLayout(this)
    for (unit in options) {
        val button = choice(unit?.ifEmpty { "非表示" } ?: "自動", unit == selected)
        button.setOnClickListener { choose(unit); dialog.dismiss() }
        row.addView(button, LinearLayout.LayoutParams(0, 48, 1f).apply { if (row.childCount > 0) marginStart = 14 })
    }
    body.addView(row)
    body.addView(formLabel("自動では機器の単位を使います。対応する単位を選ぶと数値も換算します。", 17).apply { setTextColor(settingsSecondary) }, -1, 64)
    body.addView(View(this).apply { setBackgroundColor(settingsRule) }, -1, 1)
    body.addView(formLabel("独自の表記"), -1, 60)
    val custom = EditText(this).apply {
        styleInput()
        hint = "独自の表記を6文字以内で入力"
        filters = arrayOf(InputFilter.LengthFilter(6))
        if (selected !in options) setText(selected)
    }
    val customRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    customRow.addView(custom, LinearLayout.LayoutParams(0, 60, 1f))
    val apply = choice("この表記を使う")
    apply.setOnClickListener {
        val label = custom.text.toString().trim()
        if (label.isNotEmpty()) {
            choose(label)
            dialog.dismiss()
        } else custom.error = "表記を入力してください"
    }
    customRow.addView(apply, 182, 48)
    body.addView(customRow)
    body.addView(formLabel("上の選択肢にない表記は数値を変えずに表示します。", 17).apply { setTextColor(settingsSecondary) }, -1, 48)
    return dialog
}
