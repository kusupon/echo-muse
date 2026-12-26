package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import jp.nuits.echomuse.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class WallpaperSettings(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val dashboard: ImageView,
    private val suspended: ImageView,
    private val call: ImageView? = null,
) {
    companion object {
        const val PICK_IMAGE = 2002
    }

    private val store = WallpaperStore.shared(activity.filesDir)
    private val visible = MutableStateFlow(false)
    private var editor: Editor? = null

    fun setVisible(value: Boolean) {
        visible.value = value
    }

    private fun ImageView.display(bitmap: Bitmap?) {
        if (bitmap == null) setImageResource(R.drawable.lake) else setImageBitmap(bitmap)
    }

    fun restore() {
        scope.launch {
            store.current.collect { bitmap ->
                dashboard.display(bitmap)
                suspended.display(bitmap)
                call?.display(bitmap)
            }
        }
        scope.launch {
            withContext(Dispatchers.IO) { store.snapshot() }
            // Suspend while covered. Recompute from the saved clock on return, without replaying missed frames.
            combine(store.album, visible) { album, shown -> if (shown) album else null }
                .collectLatest { album ->
                    if (album == null) return@collectLatest
                    while (isActive) {
                        val now = System.currentTimeMillis()
                        withContext(Dispatchers.IO) { store.refresh(album, now) }
                        val wait = album.nextDelay(now) ?: break
                        delay((now + wait - System.currentTimeMillis()).coerceAtLeast(1))
                    }
                }
        }
    }

    fun dismiss() = editor?.dialog?.dismiss()

    fun preview(data: Intent) {
        val clip = data.clipData
        val uris = if (clip == null) listOfNotNull(data.data) else
            (0 until minOf(clip.itemCount, MAX_WALLPAPERS + 1)).mapNotNull { clip.getItemAt(it).uri }
        editor?.add(uris)
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    fun show() {
        if (editor != null) return
        val original = store.album.value ?: store.snapshot()
        editor = Editor(original).also { it.dialog.show() }
    }

    private inner class Editor(val original: WallpaperAlbum) {
        private val files = original.files.toMutableList()
        private val imported = mutableListOf<File>()
        private var minutes = original.minutes
        private var selected = original.indexAt(System.currentTimeMillis())
        private var loading: Job? = null
        private var previewJob: Job? = null
        private var saving: Job? = null
        private val count = activity.formLabel("", 18).apply { setTextColor(settingsSecondary) }
        private val reset = activity.roundButton(R.drawable.ic_restore, "標準に戻す") {
            activity.confirmDialog(
                title = "壁紙をリセット",
                message = "登録した壁紙をすべて外して、標準の湖の画像に戻しますか？",
                confirmLabel = "リセット",
            ) {
                files.clear()
                selected = 0
                reload()
            }
        }
        private val pick = activity.roundButton(R.drawable.ic_add_photo, "写真を選ぶ", ::pickPhotos)
        private val save = activity.roundButton(R.drawable.ic_check, "保存", ::saveChanges).apply {
            background = roundedBg(mint, 27f)
            icon(R.drawable.ic_check, 26, ink)
        }
        private val remove = ImageView(activity).apply {
            setImageResource(R.drawable.ic_close)
            scaleType = ImageView.ScaleType.CENTER
            // Keep a 48 px touch target around the small overlay on the selected thumbnail.
            background = InsetDrawable(roundedBg(0xDF09152D.toInt(), 16f), 8)
            setOnClickListener {
                files.removeAt(selected)
                selected = selected.coerceAtMost(files.lastIndex.coerceAtLeast(0))
                reload()
            }
        }
        private val body = FrameLayout(activity)
        private val image = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val interval = activity.intervalPicker(minutes) { minutes = it; controls() }
        private val toolbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(count, LinearLayout.LayoutParams(0, 54, 1f))
            addView(interval, 174, 54)
            for (action in listOf(reset, pick, save)) {
                addView(action, LinearLayout.LayoutParams(54, 54).apply { marginStart = 18 })
            }
        }
        private val thumbnails = List(MAX_WALLPAPERS) { index ->
            ImageView(activity).apply {
                setPadding(3, 3, 3, 3)
                cropToPadding = true
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "壁紙の${index + 1}枚目"
                setOnClickListener { selected = index; displaySelection() }
            }
        }
        val dialog = activity.settingsDialog("壁紙", body, toolbar)

        private fun place(view: View, x: Int, y: Int, width: Int, height: Int) {
            body.addView(view, FrameLayout.LayoutParams(width, height).apply { leftMargin = x; topMargin = y })
        }

        private fun pickPhotos() {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(intent, PICK_IMAGE)
            } catch (_: ActivityNotFoundException) {
                message("画像を選べるファイルアプリがありません。")
            }
        }

        init {
            place(image, 40, 18, 720, 360)
            thumbnails.forEachIndexed { i, thumb -> place(thumb, 800, 18 + 61 * i, 120, 55) }
            place(remove, 874, 16, 48, 48)
            dialog.setOnDismissListener {
                editor = null
                previewJob?.cancel()
                val pending = loading
                pending?.cancel()
                scope.launch(Dispatchers.IO) {
                    pending?.join()
                    saving?.join()
                    store.discard(imported)
                }
            }
            reload()
        }

        private fun View.available(value: Boolean) {
            isEnabled = value
            alpha = if (value) 1f else .4f
        }

        private fun controls() {
            val ready = saving == null && loading == null
            count.text = if (loading != null) "読み込み中…" else "${files.size} / $MAX_WALLPAPERS 枚"
            reset.available(ready && files.isNotEmpty())
            pick.contentDescription = if (files.isEmpty()) "写真を選ぶ" else "写真を追加"
            pick.available(ready && files.size < MAX_WALLPAPERS)
            image.translationX = if (files.isEmpty()) 80f else 0f
            remove.visibility = if (files.isEmpty()) View.GONE else View.VISIBLE
            remove.translationY = 61f * selected
            remove.contentDescription = "壁紙の${selected + 1}枚目を外す"
            remove.available(ready && files.isNotEmpty())
            save.available(ready && (files != original.files || minutes != original.minutes))
            interval.available(ready && files.size > 1)
            thumbnails.forEachIndexed { i, view ->
                view.isEnabled = ready && i < files.size
                view.visibility = if (i < files.size) View.VISIBLE else View.GONE
                view.isSelected = i == selected
                view.background = roundedBg(if (view.isSelected) mint else settingsRule, 6f)
            }
        }

        private fun displaySelection() {
            controls()
            previewJob?.cancel()
            val file = files.getOrNull(selected)
            if (file == null) {
                image.display(null)
                return
            }
            previewJob = scope.launch {
                val bitmap = withContext(Dispatchers.IO) { previewBitmap(file, 2) }
                image.display(bitmap)
            }
        }

        private fun previewBitmap(file: File, sample: Int) = BitmapFactory.decodeFile(
            file.path, BitmapFactory.Options().apply { inSampleSize = sample }
        )

        private fun reload() {
            displaySelection()
            val snapshot = files.toList()
            thumbnails.forEachIndexed { i, view ->
                view.setImageDrawable(null)
                val file = snapshot.getOrNull(i) ?: return@forEachIndexed
                scope.launch {
                    val thumb = withContext(Dispatchers.IO) { previewBitmap(file, 8) }
                    if (files.getOrNull(i) == file && dialog.isShowing) view.setImageBitmap(thumb)
                }
            }
        }

        fun add(uris: List<Uri>) {
            if (!dialog.isShowing || saving != null || loading != null || uris.isEmpty()) return
            if (files.size + uris.size > MAX_WALLPAPERS) return message("壁紙は6枚まで選べます。")
            loading = scope.launch {
                try {
                    val added = withContext(Dispatchers.IO) {
                        uris.map { uri ->
                            ensureActive()
                            val source = ImageDecoder.createSource(activity.contentResolver, uri)
                            store.stage(store.decode(source)).also { imported.add(it) }
                        }
                    }
                    selected = files.size
                    files.addAll(added)
                } catch (_: Exception) {
                    ensureActive()
                    message("画像を読み込めませんでした。別の画像を選んでください。")
                } finally {
                    loading = null
                    if (dialog.isShowing) reload()
                }
            }
            controls()
        }

        private fun saveChanges() {
            saving = scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.commit(original, files, minutes) }
                    dialog.dismiss()
                } catch (_: Exception) {
                    ensureActive()
                    if (store.album.value !== original) {
                        message("壁紙が変更されました。設定を開き直してください。")
                        dialog.dismiss()
                    } else {
                        saving = null
                        controls()
                        message("壁紙を保存できませんでした。")
                    }
                }
            }
            controls()
        }
    }
}

private fun Activity.intervalPicker(initial: Int, onChange: (Int) -> Unit): Spinner {
    val labels = wallpaperIntervals.map { if (it < 60) "${it}分" else "${it / 60}時間" }
    return Spinner(this, Spinner.MODE_DROPDOWN).apply {
        contentDescription = "壁紙の切り替え間隔"
        background = roundedBg(0x12FFFFFF, 27f, 0x2BFFFFFF, 1)
        setPopupBackgroundDrawable(roundedBg(0xFF202941.toInt(), 16f, 0x2BFFFFFF, 1))
        dropDownWidth = 174
        dropDownVerticalOffset = 60
        adapter = object : BaseAdapter() {
            override fun getCount() = labels.size
            override fun getItem(position: Int) = labels[position]
            override fun getItemId(position: Int) = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView as? TextView ?: label("", 19, true).apply {
                    minimumWidth = 174
                    setPadding(16, 0, 14, 0)
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_interval, 0, R.drawable.ic_expand, 0)
                }
                view.text = labels[position]
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = convertView as? TextView ?: label("", 19, true).apply {
                    layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48)
                }
                view.text = labels[position]
                view.setTextColor(if (position == selectedItemPosition) mint else android.graphics.Color.WHITE)
                return view
            }
        }
        setSelection(wallpaperIntervals.indexOf(initial), false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                onChange(wallpaperIntervals[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
    }
}
