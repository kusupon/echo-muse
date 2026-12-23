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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WallpaperTest {
    @get:Rule val folder = TemporaryFolder()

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
