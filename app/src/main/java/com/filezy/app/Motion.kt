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

    /** Search bar opens as a circle growing from the search icon, without leaving the screen. */
    fun reveal(v: View) {
        v.alpha = 0f
        v.post {
            if (!v.isAttachedToWindow) { v.alpha = 1f; return@post }
            v.alpha = 1f
            val r = 24f * v.resources.displayMetrics.density
            android.view.ViewAnimationUtils.createCircularReveal(v, (v.width - r).toInt(), v.height / 2, r, v.width.toFloat())
                .setDuration(300).start()
        }
    }

    fun pop(v: View) {
        v.scaleX = 0.82f
        v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(280)
            .setInterpolator(android.view.animation.OvershootInterpolator(2.5f)).start()
    }

    /** Bars slide up each time they appear. */
    fun watch(vararg views: View) {
        for (v in views) {
            var was = v.visibility == View.VISIBLE
            v.viewTreeObserver.addOnGlobalLayoutListener {
                val now = v.visibility == View.VISIBLE
                if (now && !was) enter(v, dy = 40f)
                was = now
            }
        }
    }
}
