package com.filezy.app

import android.view.View
import android.view.animation.DecelerateInterpolator

/** Small shared animations. They follow the system's animator duration setting. */
object Motion {
    fun enter(v: View, dx: Float = 0f, dy: Float = 0f) {
        v.animate().cancel()
        v.alpha = 0f
        v.translationX = dx * v.resources.displayMetrics.density
        v.translationY = dy * v.resources.displayMetrics.density
        v.post {
            v.animate().alpha(1f).translationX(0f).translationY(0f)
                .setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }
}
