package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.home.DirectoryError
import jp.nuits.echomuse.home.EntityOption
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeConfig
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.home.splitCalendarIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal fun Context.formLabel(value: String, size: Int = 22) = label(value, size).apply {
    gravity = Gravity.START or Gravity.CENTER_VERTICAL
}

internal fun EditText.styleInput() {
    isSingleLine = true
    setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
    setTextColor(Color.WHITE)
    setHintTextColor(settingsSecondary)
    includeFontPadding = false
    imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    backgroundTintList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
        intArrayOf(mint, Color.TRANSPARENT),
    )
    setPadding(0, 0, 0, 0)
}

// Match the settings overlay's 40 px margins and 54 px title / close button.
internal fun Activity.settingsDialog(
    title: String, content: View, message: View? = null, vararg actions: TextView,
): AlertDialog {
    val header = LinearLayout(this).apply {
        gravity = Gravity.TOP
        isBaselineAligned = false
        clipToPadding = false
        setPadding(40, settingsTop, 40, 0)
        addView(settingsTitle(title), -2, 54)
        addView(message ?: View(context), LinearLayout.LayoutParams(0, 54, 1f).apply { marginStart = 20 })
        for (action in actions) {
            action.setPadding(24, 0, 24, 0)
            addView(action, LinearLayout.LayoutParams(-2, 48).apply { marginStart = 14 })
        }
    }
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true
        addView(header, MATCH_PARENT, 82)
        addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
    val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_NoActionBar).setView(body).create()
    val close = roundButton(R.drawable.ic_close, "閉じる") { dialog.cancel() }
    header.addView(close, LinearLayout.LayoutParams(54, 54).apply { marginStart = 28 })
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(settingsBackground))
        addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        decorView.viewTreeObserver.addOnWindowFocusChangeListener { focused ->
            if (focused) applyImmersiveFullscreen()
        }
        // Android 11 needs the decor view first. Queue the request before show() to avoid a flash.
        applyImmersiveFullscreen()
        // Decor inflation reads the theme's default animation, so override it afterward.
        setWindowAnimations(0)
        setDecorFitsSystemWindows(false)
        setLayout(MATCH_PARENT, MATCH_PARENT)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        requireViewById<View>(android.R.id.content).setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, 0, 0, insets.getInsets(WindowInsets.Type.ime()).bottom)
            insets
        }
    }
    return dialog
}

internal fun Activity.homeSettings(
    load: suspend (String, String) -> List<EntityOption> = HomeAssistant::listEntities,
    closed: () -> Unit,
): AlertDialog {
    val snapshot = HomeAssistant.client.state.value
    val current = snapshot.config
    val icons = current?.icons.orEmpty().toMutableMap()
    val units = current?.units.orEmpty().toMutableMap()
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var loading: Job? = null
    var options: List<EntityOption>? = null
    var picker: AlertDialog? = null
    val form = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(40, 0, 40, 0)
        dividerDrawable = GradientDrawable().apply {
            setColor(settingsRule)
            setSize(1, 1)
        }
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    }
    val scroll = ScrollView(this).apply { addView(form) }
    val rowHeight = 55
    fun row(title: String): LinearLayout {
        val line = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            isBaselineAligned = false
            addView(formLabel(title), 176, MATCH_PARENT)
        }
        form.addView(line, MATCH_PARENT, rowHeight)
        return line
    }
    fun input(line: LinearLayout, title: String, initial: String?, example: String, secret: Boolean = false): EditText {
        val field = EditText(this).apply {
            styleInput()
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            hint = example
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_URI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
            contentDescription = title
            setText(initial)
        }
        line.addView(field, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        return field
    }

    val url = input(row("接続先"), "接続先", current?.endpoint?.removeSuffix("/api/websocket"), "https://ha.example.org")
    val tokenRow = row("長期トークン")
    val token = input(tokenRow, "長期トークン", null,
        if (current == null) "アクセストークンを入力" else "変更しない場合は空欄", true)
    val message = formLabel(when (snapshot.link) {
        Link.AUTH_ERROR -> "トークンと閲覧権限を確認してください。"
        Link.SUBSCRIPTION_ERROR -> "状態を購読できません。IDと権限を確認してください。"
        Link.STORE_ERROR -> "設定を読み込めません。もう一度登録してください。"
        else -> ""
    }, 16).apply { setTextColor(settingsSecondary) }
    val refresh = choice("一覧を取得")
    tokenRow.addView(refresh, LinearLayout.LayoutParams(178, 48).apply { marginStart = 14 })
    val save = choice("保存", true)
    val clear = choice("設定を消去")
    val dialog = settingsDialog("Home Assistant", scroll, message, clear, save)
    dialog.setOnDismissListener {
        scope.cancel()
        picker?.dismiss()
        options = null
        closed()
    }

    fun showPicker(child: AlertDialog) {
        if (!dialog.isShowing) return
        picker = child
        child.setOnDismissListener { if (picker === child) picker = null }
        child.show()
    }

    fun invalidateDirectory() {
        loading?.cancel()
        options = null
        refresh.text = "一覧を取得"
        message.text = ""
    }
    url.onEdit(::invalidateDirectory)
    token.onEdit(::invalidateDirectory)

    fun fetch(then: (List<EntityOption>) -> Unit) {
        val address = url.text.toString().trim()
        val endpoint = try {
            HomeConfig.endpoint(address)
        } catch (e: IllegalArgumentException) {
            message.text = e.message
            url.requestFocus()
            return
        }
        val secret = token.text.toString().trim()
        if (secret.isEmpty() && endpoint != current?.endpoint) {
            message.text = "この接続先のトークンを入力してください。"
            token.requestFocus()
            return
        }
        if (loading?.isActive == true) return
        options = null
        message.text = "機器の一覧を取得しています…"
        loading = scope.launch {
            val result = try {
                load(address, secret)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.text = (e as? DirectoryError)?.explanation ?: "取得できません。接続先や通信状態を確認してください。"
                return@launch
            }
            if (!dialog.isShowing) return@launch
            options = result
            refresh.text = "一覧を更新"
            message.text = if (result.isEmpty()) "選択できる機器がありません。" else ""
            then(result)
        }
    }
    refresh.setOnClickListener { fetch {} }
    val fields = Slot.entries.associateWith { slot ->
        val line = row(slot.title)
        val field = input(line, slot.title, current?.ids?.get(slot), "未設定")
        val select = choice("選択").apply {
            contentDescription = "${slot.title}のエンティティを選択"
            setOnClickListener {
                fun open(items: List<EntityOption>) {
                    if (slot.calendar) {
                        val currentIds = splitCalendarIds(field.text.toString())
                        showPicker(multiEntityPicker(slot, items, currentIds) { chosen ->
                            field.setText(chosen.joinToString(","))
                        })
                    } else {
                        showPicker(entityPicker(slot, items, field.text.toString().trim()) { field.setText(it) })
                    }
                }
                options?.let(::open) ?: fetch(::open)
            }
        }
        line.addView(select, LinearLayout.LayoutParams(92, 48).apply { marginStart = 14 })
        if (slot.sensor || slot.light) {
            fun display(): String = if (slot.sensor) {
                "単位  " + (units[slot]?.ifEmpty { "非表示" } ?: "自動")
            } else {
                (icons[slot] ?: slot.defaultIcon).title + "  ›"
            }
            val style = choice(display()).apply {
                contentDescription = slot.title + if (slot.sensor) "の単位を変更" else "のアイコンを変更"
                setOnClickListener {
                    if (slot.sensor) {
                        showPicker(unitPicker(slot, units[slot]) { unit ->
                            if (unit == null) units.remove(slot) else units[slot] = unit
                            text = display()
                        })
                    } else {
                        showPicker(iconPicker(slot, icons[slot] ?: slot.defaultIcon) { icon ->
                            icons[slot] = icon
                            text = display()
                        })
                    }
                }
            }
            line.addView(style, LinearLayout.LayoutParams(178, 48).apply { marginStart = 14 })
        } else {
            // Keep the Select button aligned with sensor and light rows.
            line.addView(View(this), LinearLayout.LayoutParams(178, 1).apply { marginStart = 14 })
        }
        field
    }

    fun submit(config: HomeConfig?, secret: String) {
        loading?.cancel()
        save.isEnabled = false
        clear.isEnabled = false
        HomeAssistant.save(config, secret, current) { ok ->
            if (ok) dialog.dismiss() else {
                message.text = if (HomeAssistant.client.state.value.config != current)
                    "設定が変わりました。開き直してください。"
                else "保存できませんでした。トークンを再入力してください。"
                save.isEnabled = true
                clear.isEnabled = true
            }
        }
    }
    clear.setOnClickListener {
        confirmDialog(
            title = "設定を消去",
            message = "Home Assistant の接続先とトークンを消去して接続を切りますか？",
            confirmLabel = "消去",
        ) {
            submit(null, "")
        }
    }
    save.setOnClickListener {
        val config = try {
            HomeConfig.parse(url.text.toString(), fields.mapValues { it.value.text.toString() })
                .copy(icons = icons.toMap(), units = units.toMap())
        } catch (e: IllegalArgumentException) {
            message.text = e.message
            return@setOnClickListener
        }
        val secret = token.text.toString().trim()
        if (secret.isEmpty() && current?.endpoint != config.endpoint) {
            message.text = "新しい接続先のアクセストークンを入力してください。"
            token.requestFocus()
            return@setOnClickListener
        }
        submit(config, secret)
    }
    return dialog
}
