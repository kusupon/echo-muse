package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.util.AtomicFile
import android.widget.ImageView
import android.widget.Toast
import jp.nuits.echomuse.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

internal class WallpaperStore(directory: File) {
    companion object {
        // Includes the margins needed for the dashboard's horizontal drift.
        const val WIDTH = 1094
        const val HEIGHT = 548
    }

    private val file = AtomicFile(File(directory, "wallpaper.png"))

    fun load(): Bitmap? = if (file.baseFile.isFile) decode(ImageDecoder.createSource(file.baseFile)) else null

    fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            // Downsample before cropping, including portrait photos with EXIF rotation.
            val scale = minOf(1.0, maxOf(WIDTH.toDouble() / w, HEIGHT.toDouble() / h))
            val scaledW = (w * scale).roundToInt()
            val scaledH = (h * scale).roundToInt()
            require(scaledW.toLong() * scaledH <= 4_000_000)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(scaledW, scaledH)
            val cropW = minOf(scaledW, (scaledH * WIDTH.toDouble() / HEIGHT).roundToInt())
            val cropH = minOf(scaledH, (scaledW * HEIGHT.toDouble() / WIDTH).roundToInt().coerceAtLeast(1))
            val x = (scaledW - cropW) / 2
            val y = (scaledH - cropH) / 2
            decoder.crop = Rect(x, y, x + cropW, y + cropH)
        }

    fun save(bitmap: Bitmap?) {
        if (bitmap == null) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        val stream = file.startWrite()
        try {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}

internal class WallpaperSettings(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val dashboard: ImageView,
    private val suspended: ImageView,
) {
    companion object {
        const val PICK_IMAGE = 2002
    }

    private val store = WallpaperStore(activity.filesDir)
    private var current: Bitmap? = null
    private var dialog: AlertDialog? = null
    private var selected: ((Uri) -> Unit)? = null
    private var update: Job? = null

    private fun ImageView.display(bitmap: Bitmap?) {
        if (bitmap == null) setImageResource(R.drawable.lake) else setImageBitmap(bitmap)
    }

    private fun applyImage(bitmap: Bitmap?) {
        current = bitmap
        dashboard.display(bitmap)
        suspended.display(bitmap)
    }

    fun restore() {
        update = scope.launch {
            try {
                withContext(Dispatchers.IO) { store.load() }?.let(::applyImage)
            } catch (_: Exception) {
                ensureActive()
                // Both screens already have the bundled lake image.
                message("保存した壁紙を読み込めませんでした。")
            }
        }
    }

    fun dismiss() = dialog?.dismiss()

    fun preview(uri: Uri) {
        if (dialog?.isShowing == true) selected?.invoke(uri)
    }

    private fun message(text: String) = Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

    fun show() = with(activity) {
        if (dialog != null || update?.isActive == true) return@with
        var candidate = current
        var loading: Job? = null
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(40, 18, 40, 24)
            display(candidate)
        }
        val reset = choice("標準に戻す")
        val pick = choice("写真を選ぶ")
        val save = choice("保存", true)
        val sheet = settingsDialog("壁紙", image, null, reset, pick, save)
        fun buttons(busy: Boolean) {
            reset.isEnabled = !busy && candidate != null
            pick.isEnabled = !busy
            save.isEnabled = !busy && candidate !== current
            for (button in listOf(reset, pick, save)) button.alpha = if (button.isEnabled) 1f else .4f
        }
        fun present(bitmap: Bitmap?) {
            candidate = bitmap
            image.display(bitmap)
            buttons(false)
        }
        buttons(false)
        reset.setOnClickListener { present(null) }
        pick.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            try {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, PICK_IMAGE)
            } catch (_: ActivityNotFoundException) {
                message("画像を選べるファイルアプリがありません。")
            }
        }
        selected = { uri ->
            buttons(true)
            loading = scope.launch {
                try {
                    present(withContext(Dispatchers.IO) {
                        store.decode(ImageDecoder.createSource(contentResolver, uri))
                    })
                } catch (_: Exception) {
                    ensureActive()
                    buttons(false)
                    message("画像を読み込めませんでした。別の画像を選んでください。")
                }
            }
        }
        save.setOnClickListener {
            val next = candidate
            buttons(true)
            update = scope.launch {
                try {
                    withContext(Dispatchers.IO) { store.save(next) }
                    applyImage(next)
                    sheet.dismiss()
                } catch (_: Exception) {
                    ensureActive()
                    buttons(false)
                    message("壁紙を保存できませんでした。")
                }
            }
        }
        sheet.setOnDismissListener {
            loading?.cancel()
            selected = null
            dialog = null
        }
        dialog = sheet
        sheet.show()
    }
}
