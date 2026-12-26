package jp.nuits.echomuse.ui

import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

internal class StandbyMotion(
    private val panel: HomePanel,
    private val lake: View,
    private val shade: View,
    private val night: () -> Boolean,
) : Runnable {
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    private var held = false
    private var swapEnabled = true
    private var swapped = false
    val isSwapped get() = swapped
    private var drift = 0
    private val shifts = listOf(4f to -3f, -3f to 4f, 3f to 3f, -4f to -4f)
    private var nextShift = 0L
    private var nextWalk = 0L
    private val shift = ValueAnimator.ofFloat(0f, 1f).apply { duration = 2_000L }
    private val walk = ValueAnimator.ofFloat(0f, 1f)

    init {
        positionColumns(0f, 0f, 0f)
    }

    private fun positionColumns(progress: Float, lift: Float, hop: Float) {
        lake.translationX = 55f - 110f * progress
        shade.alpha = progress
        val scale = 1f - .55f * lift
        panel.clockColumn.move(panel.clockColumn.width * progress, -118f * lift, scale, -3f * hop)
        panel.avatarColumn.move(-panel.avatarColumn.width * progress, 118f * lift + 6f * hop, scale, 3f * hop)
        panel.positionForSwap(progress)
    }

    private fun walkDeadline(now: Long) =
        if (swapEnabled) now + Random.nextLong(300_000L, 600_001L) else Long.MAX_VALUE

    fun setSwapEnabled(enabled: Boolean) {
        if (swapEnabled == enabled) return
        swapEnabled = enabled
        if (!enabled) {
            walk.cancel()
            swapped = false
            positionColumns(0f, 0f, 0f)
        }
        if (active) {
            nextWalk = walkDeadline(SystemClock.uptimeMillis())
            handler.removeCallbacks(this)
            if (!held) schedule()
        }
    }

    fun setActive(enabled: Boolean) {
        if (active == enabled) return
        active = enabled
        if (enabled) {
            val now = SystemClock.uptimeMillis()
            nextShift = now + 30_000L
            nextWalk = walkDeadline(now)
            schedule()
        } else {
            handler.removeCallbacks(this)
            held = false
            // A call or dialog must never leave partially crossed columns on return.
            if (shift.isStarted) shift.end()
            if (walk.isStarted) walk.end()
        }
    }

    fun touch(down: Boolean) {
        if (!active || held == down) return
        held = down
        if (down) {
            handler.removeCallbacks(this)
            shift.pause()
            walk.pause()
        } else {
            shift.resume()
            walk.resume()
            schedule()
        }
    }

    // Only wake at the next deadline, independently of clock and Home Assistant updates.
    private fun schedule() {
        handler.postAtTime(this, minOf(nextShift, nextWalk))
    }

    override fun run() {
        val now = SystemClock.uptimeMillis()
        if (now >= nextShift) {
            nextShift = now + 30_000L
            val (x, y) = shifts[drift]
            drift = (drift + 1) % shifts.size
            val fromX = panel.translationX
            val fromY = panel.translationY
            shift.removeAllUpdateListeners()
            shift.addUpdateListener {
                panel.translationX = fromX + (x - fromX) * it.animatedFraction
                panel.translationY = fromY + (y - fromY) * it.animatedFraction
            }
            shift.start()
        }
        if (now >= nextWalk) {
            nextWalk = walkDeadline(now)
            swapped = !swapped
            val dim = night()
            walk.duration = if (dim) 4_200L else 3_200L
            walk.removeAllUpdateListeners()
            walk.addUpdateListener {
                val t = it.animatedFraction
                val x = if (swapped) t else 1f - t
                // Pass above and below one another, clear of the screen edges.
                val lift = (minOf(t, 1f - t) * 4f).coerceAtMost(1f)
                val hop = if (dim) 0f else sin(t * PI * 6).toFloat() * lift
                positionColumns(x, lift, hop)
            }
            walk.start()
        }
        schedule()
    }

    private fun View.move(x: Float, y: Float, scale: Float, angle: Float) {
        translationX = x
        translationY = y
        scaleX = scale
        scaleY = scale
        rotation = angle
    }
}
