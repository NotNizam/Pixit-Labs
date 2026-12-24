package com.pixitse.launcher

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/** Drawer position: 0 is closed, 1 is fully open. */
class DrawerMotion(private val view: View, private val onClosed: () -> Unit) {
    var progress = 0f
        private set
    var dragging = false
        private set
    private var animator: ValueAnimator? = null
    private var anchorY = 0f
    private var anchorProgress = 0f

    val running get() = animator?.isRunning == true
    fun range() = view.height * 0.6f

    fun begin(y: Float) {
        animator?.cancel()
        dragging = true
        anchorY = y
        anchorProgress = progress
    }

    fun drag(y: Float) {
        progress = (anchorProgress + (anchorY - y) / range().coerceAtLeast(1f)).coerceIn(0f, 1f)
        view.invalidate()
    }

    /** velocityY is in pixels per second; negative means upwards. */
    fun release(velocityY: Float) {
        dragging = false
        val fling = 700f * view.resources.displayMetrics.density / 2f
        val open = if (abs(velocityY) > fling) velocityY < 0f else progress > 0.4f
        animateTo(if (open) 1f else 0f)
    }

    fun animateTo(target: Float) {
        animator?.cancel()
        dragging = false
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = (120f + 220f * abs(target - progress)).toLong()
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                progress = it.animatedValue as Float
                if (progress == 0f && target == 0f) onClosed()
                view.invalidate()
            }
            start()
        }
    }

    fun reset() {
        animator?.cancel()
        dragging = false
        progress = 0f
    }
}
