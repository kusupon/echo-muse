package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperTest {
    @get:Rule val folder = TemporaryFolder()

    private fun photo(color: Int) = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color)
    }

    @Test fun sixPhotosRotateOnTheBoundaryAndCatchUpAfterRestart() {
        val store = WallpaperStore(folder.root)
        val colors = listOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW, Color.CYAN, Color.MAGENTA)
        val original = store.snapshot()
        val files = colors.map { store.stage(photo(it)) }
        store.commit(original, files, 5, now = 1_000)
        val album = store.snapshot()
        assertEquals(1L, album.nextDelay(300_999))
        assertEquals(0, album.indexAt(300_999))
        assertEquals(1, album.indexAt(301_000))
        assertEquals(300_000L, album.nextDelay(301_000))
        repeat(7) { i ->
            store.refresh(album, 1_000L + 300_000L * i)
            assertEquals(colors[i % colors.size], store.current.value!!.getPixel(0, 0))
        }
        val restored = WallpaperStore(folder.root)
        assertEquals(album, restored.snapshot())
        restored.refresh(restored.snapshot(), 1_000L + 300_000L * 10)
        assertEquals(colors[4], restored.current.value!!.getPixel(0, 0))
        val changedAt = 1_000L + 300_000L * 10 + 15_000L
        restored.commit(restored.snapshot(), files, 1, now = changedAt)
        assertEquals(colors[4], restored.current.value!!.getPixel(0, 0))
        assertEquals(60_000L, restored.snapshot().nextDelay(changedAt))
        restored.refresh(restored.snapshot(), changedAt + 60_000L)
        assertEquals(colors[5], restored.current.value!!.getPixel(0, 0))
        restored.save(null)
        assertNull(restored.current.value)
        assertTrue(files.none { it.exists() })
    }

    @Test fun singleLegacyPhotoIsPreservedOnCancelAndInvalidEdits() {
        val legacy = File(folder.root, "wallpaper.png")
        legacy.outputStream().use { photo(Color.GREEN).compress(Bitmap.CompressFormat.PNG, 100, it) }
        val store = WallpaperStore(folder.root)
        val original = store.snapshot()
        assertEquals(listOf(legacy), original.files)
        assertNull(original.nextDelay(30_000L))
        val added = store.stage(photo(Color.RED))
        assertThrows(IllegalArgumentException::class.java) { store.commit(original, List(7) { added }, 5) }
        assertThrows(IllegalArgumentException::class.java) { store.commit(original, listOf(added), 0) }
        store.discard(listOf(added))
        assertFalse(added.exists())
        assertEquals(Color.GREEN, store.load()!!.getPixel(0, 0))
        assertTrue(legacy.exists())
        store.save(photo(Color.BLUE))
        assertThrows(IllegalStateException::class.java) { store.commit(original, emptyList(), 30) }
        assertEquals(Color.BLUE, store.current.value!!.getPixel(0, 0))
    }

    @Test fun portraitIsDownsampledAndCenterCroppedAndCanBeReset() {
        val file = folder.newFile("portrait.png")
        val source = Bitmap.createBitmap(1200, 2400, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.RED)
        Canvas(source).drawRect(0f, 890f, 1200f, 1510f, Paint().apply { color = Color.BLUE })
        file.outputStream().use { check(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val store = WallpaperStore(folder.root)
        val cropped = store.decode(ImageDecoder.createSource(file))
        assertEquals(1094, cropped.width)
        assertEquals(548, cropped.height)
        assertEquals(Color.BLUE, cropped.getPixel(0, 0))
        assertEquals(Color.BLUE, cropped.getPixel(1093, 547))
        store.save(cropped)
        val restored = WallpaperStore(folder.root).load()
        assertNotNull(restored)
        assertTrue(cropped.sameAs(restored))
        store.save(null)
        assertNull(store.load())
        assertTrue(file.isFile)
    }

    @Test fun invalidSelectionPreservesTheLastSavedPhoto() {
        val store = WallpaperStore(folder.root)
        val previous = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        previous.eraseColor(Color.GREEN)
        store.save(previous)
        val invalid = folder.newFile("bad.jpg").apply { writeText("invalid") }
        assertThrows(java.io.IOException::class.java) { store.decode(ImageDecoder.createSource(invalid)) }
        assertEquals(Color.GREEN, store.load()!!.getPixel(0, 0))
    }
}
