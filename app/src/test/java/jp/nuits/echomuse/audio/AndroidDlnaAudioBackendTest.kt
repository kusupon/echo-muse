package jp.nuits.echomuse.audio

import android.media.MediaPlayer
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class AndroidDlnaAudioBackendTest {
    @Test fun explicitPauseDuringPreparationIsRespectedUntilResume() {
        val backend = AndroidDlnaAudioBackend(RuntimeEnvironment.getApplication())
        val uri = "https://example.invalid/test.flac"
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(uri), ShadowMediaPlayer.MediaInfo(2_000, 0))
        val states = mutableListOf<DlnaTransportState>()
        backend.onStateChanged = { states.add(it) }
        try {
            backend.play(checkNotNull(DlnaStream.from(uri, "homeassistant.local")))
            assertTrue(backend.pause())
            shadowOf(Looper.getMainLooper()).idle()
            val player = ReflectionHelpers.getField<MediaPlayer>(backend, "player")
            assertFalse(player.isPlaying)
            assertEquals(listOf(DlnaTransportState.TRANSITIONING, DlnaTransportState.PAUSED_PLAYBACK), states)
            assertTrue(backend.resume())
            assertTrue(player.isPlaying)
            assertEquals(DlnaTransportState.PLAYING, backend.state)
        } finally {
            backend.release()
        }
    }
}
