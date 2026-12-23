package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.util.AtomicFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal const val MAX_WALLPAPERS = 6
internal val wallpaperIntervals = listOf(1, 5, 15, 30, 60, 360, 720, 1440)

internal data class WallpaperAlbum(
    val files: List<File> = emptyList(),
    val minutes: Int = 30,
    val start: Long = 0L,
) {
    init {
        require(files.size <= MAX_WALLPAPERS && minutes in wallpaperIntervals)
    }

    private val intervalMs get() = minutes * 60_000L

    fun indexAt(now: Long): Int = if (files.size < 2) 0 else
        ((now - start).coerceAtLeast(0) / intervalMs % files.size).toInt()

    fun nextDelay(now: Long): Long? = if (files.size < 2) null else
        intervalMs - (now - start).coerceAtLeast(0) % intervalMs
}

internal class WallpaperStore(private val directory: File) {
    companion object {
        // Includes the margins needed for the dashboard's horizontal drift.
        const val WIDTH = 1094
        const val HEIGHT = 548

        private var instance: WallpaperStore? = null

        @Synchronized
        fun shared(directory: File): WallpaperStore =
            instance?.takeIf { it.directory == directory }
                ?: WallpaperStore(directory).also { instance = it }
    }

    private val manifest = AtomicFile(File(directory, "wallpapers.json"))
    private val legacy = File(directory, "wallpaper.png")
    private val photos = File(directory, "wallpapers")
    private val saved = MutableStateFlow<WallpaperAlbum?>(null)
    val album = saved.asStateFlow()
    private var displayed: File? = null
    private val image = MutableStateFlow<Bitmap?>(null)
    val current = image.asStateFlow()

    // The previous version stored one PNG directly in filesDir. Keep it until a successful edit.
    @Synchronized
    fun snapshot(): WallpaperAlbum {
        saved.value?.let { return it }
        val previous = WallpaperAlbum(listOfNotNull(legacy.takeIf { it.isFile }))
        val result = if (!manifest.baseFile.exists()) previous else try {
            val data = JSONObject(manifest.readFully().decodeToString())
            val names = data.getJSONArray("files")
            require(names.length() <= MAX_WALLPAPERS)
            val files = List(names.length()) { index ->
                val name = names.getString(index)
                require(name == legacy.name || name.matches(Regex("photo--?[0-9]+[.]png")))
                if (name == legacy.name) legacy else File(photos, name)
            }
            WallpaperAlbum(files, data.getInt("minutes"), data.getLong("start"))
        } catch (_: Exception) {
            // Leave files intact when metadata is unreadable.
            saved.value = previous
            return previous
        }
        // Remove unfinished imports after a process restart.
        photos.listFiles()?.filter { it !in result.files && it.name.startsWith("photo-") }?.forEach { it.delete() }
        saved.value = result
        return result
    }

    fun restoreOnce() = refresh(snapshot(), System.currentTimeMillis())

    @Synchronized
    fun refresh(expected: WallpaperAlbum, now: Long) {
        if (saved.value !== expected) return
        val index = expected.indexAt(now)
        for (offset in expected.files.indices) {
            val file = expected.files[(index + offset) % expected.files.size]
            if (file == displayed) return
            val bitmap = try {
                decode(ImageDecoder.createSource(file))
            } catch (_: IOException) {
                continue
            }
            displayed = file
            image.value = bitmap
            return
        }
        displayed = null
        image.value = null
    }

    fun load(): Bitmap? {
        restoreOnce()
        return current.value
    }

    fun decode(source: ImageDecoder.Source, fromMuse: Boolean = false): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            if (fromMuse) {
                require(info.mimeType in setOf("image/jpeg", "image/png", "image/webp") && !info.isAnimated)
                require(w.toLong() * h <= 24_000_000)
            }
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

    // Write one complete, scaled photo at a time. No change is visible until commit.
    fun stage(bitmap: Bitmap): File {
        snapshot()
        check(photos.isDirectory || photos.mkdirs() || photos.isDirectory)
        val file = File.createTempFile("photo-", ".png", photos)
        try {
            file.outputStream().use { stream ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                stream.fd.sync()
            }
            return file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    @Synchronized
    fun discard(files: Collection<File>) {
        val keep = snapshot().files
        for (file in files) if (file.parentFile == photos && file !in keep) file.delete()
    }

    @Synchronized
    fun commit(original: WallpaperAlbum, files: List<File>, minutes: Int, now: Long = System.currentTimeMillis()) {
        check(snapshot() === original) { "Wallpaper changed while editing" }
        // Changing only the interval should give the current image a fresh interval.
        val index = if (files == original.files) original.indexAt(now) else 0
        val next = WallpaperAlbum(files.toList(), minutes, now - index * minutes * 60_000L)
        require(files.all { it == legacy || it.parentFile == photos })
        // Validate the visible image before changing the manifest. Other images were decoded during import.
        val visible = files.getOrNull(index)
        val nextImage = if (visible == displayed) image.value else visible?.let { decode(ImageDecoder.createSource(it)) }
        val data = JSONObject().put("minutes", minutes).put("start", now)
            .put("files", JSONArray(files.map { it.name }))
        val stream = manifest.startWrite()
        try {
            stream.write(data.toString().encodeToByteArray())
            manifest.finishWrite(stream)
        } catch (e: Exception) {
            manifest.failWrite(stream)
            throw e
        }
        displayed = visible
        image.value = nextImage
        saved.value = next
        for (file in original.files) if (file !in files) file.delete()
    }

    fun save(bitmap: Bitmap?) {
        val original = snapshot()
        val files = listOfNotNull(bitmap?.let(::stage))
        try {
            commit(original, files, original.minutes)
        } finally {
            discard(files)
        }
    }
}
