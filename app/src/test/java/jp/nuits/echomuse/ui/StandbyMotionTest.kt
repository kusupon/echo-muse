package jp.nuits.echomuse.ui

import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], manifest = Config.NONE)
class StandbyMotionTest {
    private lateinit var panel: HomePanel
    private lateinit var motion: StandbyMotion
    private lateinit var lake: View
    private lateinit var shade: View
    private var night = false

    @Before fun setup() {
        ShadowChoreographer.setPaused(true)
        panel = HomePanel(RuntimeEnvironment.getApplication()) {}
        panel.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 960, 480)
        lake = View(panel.context)
        shade = View(panel.context)
        motion = StandbyMotion(panel, lake, shade) { night }
        motion.setActive(true)
    }

    private fun advance(ms: Long) {
        // A paused Choreographer needs a clock tick for each animation frame.
        val looper = shadowOf(Looper.getMainLooper())
        repeat((ms / 50).toInt()) { looper.idleFor(Duration.ofMillis(50)) }
        looper.idleFor(Duration.ofMillis(ms % 50))
    }

    @Test fun shiftWaitsForReleaseAndStopsWhenHidden() {
        advance(29_999)
        assertEquals(0f, panel.translationX)
        motion.touch(true)
        advance(5_000)
        assertEquals(0f, panel.translationX)
        motion.touch(false)
        advance(1_000)
        val x = panel.translationX
        assertTrue("shift x=$x", x > 0f && x < 4f)
        motion.touch(true)
        advance(3_000)
        assertEquals(x, panel.translationX)
        motion.touch(false)
        advance(2_100)
        assertEquals(4f, panel.translationX)
        assertEquals(-3f, panel.translationY)
        advance(30_000)
        assertEquals(-3f, panel.translationX)
        assertEquals(4f, panel.translationY)
        motion.setActive(false)
        advance(610_000)
        assertEquals(-3f, panel.translationX)
        assertEquals(0f, panel.clockColumn.translationX)
    }

    @Test fun columnsCrossInBothDirectionsAndNightWalkIsSlower() {
        val clock = panel.clockColumn
        val avatar = panel.avatarColumn
        fun awaitWalk(elapsed: Long = 0) {
            val start = clock.translationX
            advance(299_999 - elapsed)
            assertEquals(start, clock.translationX)
            for (i in 0..3050) {
                advance(100)
                if (clock.translationX != start) return
            }
            error("Columns did not start moving within ten minutes")
        }
        assertEquals(55f, lake.translationX)
        assertEquals(0f, shade.alpha)
        awaitWalk()
        advance(1_500)
        assertTrue(shade.alpha in 0.3f..0.7f)
        assertEquals(55f - 110f * shade.alpha, lake.translationX, 0.01f)
        motion.touch(true)
        val heldX = lake.translationX
        advance(500)
        assertEquals(heldX, lake.translationX)
        motion.touch(false)
        assertTrue(clock.y + clock.height * (1 + clock.scaleY) / 2 <
            avatar.y + avatar.height * (1 - avatar.scaleY) / 2)
        advance(1_800)
        assertEquals(-55f, lake.translationX)
        assertEquals(1f, shade.alpha)
        assertEquals(480f, clock.x)
        assertEquals(0f, avatar.x)
        assertEquals(1f, clock.scaleX)
        night = true
        awaitWalk(elapsed = 4_100)
        advance(3_300)
        assertTrue(clock.x > 0f && clock.x < 480f)
        motion.setActive(false)
        assertEquals(55f, lake.translationX)
        assertEquals(0f, shade.alpha)
        assertEquals(0f, clock.x)
        assertEquals(480f, avatar.x)
        assertEquals(1f, avatar.scaleY)
        assertEquals(0f, clock.translationY, 0f)
    }
}
