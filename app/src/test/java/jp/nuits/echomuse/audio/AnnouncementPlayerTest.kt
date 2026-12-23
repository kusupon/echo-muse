package jp.nuits.echomuse.audio

import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowMediaPlayer.State
import org.robolectric.shadows.util.DataSource
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class AnnouncementPlayerTest {
    @Test fun releasesPlayerOnInterruptionAndNormalCompletion() {
        lateinit var player: ShadowMediaPlayer
        ShadowMediaPlayer.setCreateListener { _, shadow -> player = shadow }
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource("MediaDataSource"),
            ShadowMediaPlayer.MediaInfo(1_000, 50))
        val main = shadowOf(Looper.getMainLooper())
        fun start() = CoroutineScope(Dispatchers.Main.immediate).launch {
            playAnnouncement(byteArrayOf(1, 2, 3))
        }
        val pending = start()
        assertEquals(State.PREPARING, player.state)
        pending.cancel()
        main.idleFor(Duration.ofMillis(100))
        assertEquals(State.END, player.state)

        val playing = start()
        main.idleFor(Duration.ofMillis(100))
        assertEquals(State.STARTED, player.state)
        playing.cancel()
        main.idle()
        assertEquals(State.END, player.state)

        val complete = start()
        main.idleFor(Duration.ofSeconds(2))
        assertTrue(complete.isCompleted && !complete.isCancelled)
        assertEquals(State.END, player.state)
    }
}
