package jp.nuits.echomuse.ui

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import jp.nuits.echomuse.home.HomeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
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
    private var settingsOpened = 0

    @Before fun setup() {
        ShadowChoreographer.setPaused(true)
        panel = HomePanel(RuntimeEnvironment.getApplication()) { settingsOpened++ }
        panel.render(HomeState())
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

    private fun awaitWalk(elapsed: Long = 0) {
        val clock = panel.clockColumn
        val start = clock.translationX
        advance(299_999 - elapsed)
        assertEquals(start, clock.translationX)
        repeat(3050) {
            advance(100)
            if (clock.translationX != start) return
        }
        error("Columns did not start moving within ten minutes")
    }

    @Test fun disablingSwapsRestoresNormalLayoutAndKeepsPixelShifts() {
        fun assertNormal() {
            assertEquals(0f, panel.clockColumn.x)
            assertEquals(480f, panel.avatarColumn.x)
            assertEquals(1f, panel.avatarColumn.scaleX)
            assertEquals(0f, panel.clockColumn.translationY, 0f)
            assertEquals(55f, lake.translationX)
            assertEquals(0f, shade.alpha)
        }
        night = true
        awaitWalk()
        advance(4_300)
        assertEquals(480f, panel.clockColumn.x)
        motion.setActive(false)
        motion.setSwapEnabled(false)
        assertNormal()
        motion.setActive(true)
        val before = panel.translationX
        advance(32_100)
        assertTrue(before != panel.translationX)
        advance(580_000)
        assertNormal()
        motion.setSwapEnabled(true)
        awaitWalk()
        advance(1_500)
        assertTrue(panel.clockColumn.scaleX < 1f)
        motion.touch(true)
        motion.setSwapEnabled(false)
        motion.touch(false)
        advance(5_000)
        assertNormal()
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun columnsCrossInBothDirectionsAndNightWalkIsSlower() {
        // The click callbacks from touch events are posted to the attached window.
        Robolectric.buildActivity(Activity::class.java).setup().get()
            .setContentView(panel, ViewGroup.LayoutParams(960, 480))
        advance(100)
        assertTrue(panel.isAttachedToWindow)
        val clock = panel.clockColumn
        val avatar = panel.avatarColumn
        fun descendants(root: ViewGroup): List<View> = buildList {
            for (i in 0 until root.childCount) {
                val child = root.getChildAt(i)
                add(child)
                if (child is ViewGroup) addAll(descendants(child))
            }
        }
        fun leftInAvatar(view: View): Int {
            var x = view.left
            var parent = view.parent
            while (parent is View && parent !== avatar) {
                x += parent.left
                parent = parent.parent
            }
            return x
        }
        val controls = descendants(avatar)
        val light = controls.single { it.contentDescription == "照明" }
        val monitor = controls.single { it.contentDescription == "モニターライト" }
        val status = controls.single { it.contentDescription?.toString()?.startsWith("Home Assistant") == true }
        val outerMargin = panel.width - (avatar.x + leftInAvatar(monitor) + monitor.width)
        assertEquals(31f, outerMargin)
        fun checkStatusAt(x: Float) {
            assertEquals(x, avatar.x + status.x + status.width / 2)
            assertEquals(1f, status.alpha)
            val before = settingsOpened
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0, 0, action, x, 32f, 0)
                assertTrue(panel.dispatchTouchEvent(event))
                event.recycle()
            }
            advance(100)
            assertEquals(before + 1, settingsOpened)
        }
        checkStatusAt(910f)
        assertEquals(55f, lake.translationX)
        assertEquals(0f, shade.alpha)
        awaitWalk(elapsed = 200)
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
        assertEquals(outerMargin, avatar.x + leftInAvatar(light))
        checkStatusAt(50f)
        assertEquals(1f, clock.scaleX)
        night = true
        awaitWalk(elapsed = 4_200)
        advance(3_300)
        assertTrue(clock.x > 0f && clock.x < 480f)
        motion.setActive(false)
        assertEquals(55f, lake.translationX)
        assertEquals(0f, shade.alpha)
        assertEquals(0f, clock.x)
        assertEquals(480f, avatar.x)
        checkStatusAt(910f)
        assertEquals(1f, avatar.scaleY)
        assertEquals(0f, clock.translationY, 0f)
    }
}
