package com.filezy.app.video

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import com.filezy.app.photo.ColorParams

/** Live preview: the player draws into [onSurface], which is shown on [target] with the same renderer as export. */
class Preview(
    private val target: SurfaceTexture, private var viewWidth: Int, private var viewHeight: Int,
    private val videoWidth: Int, private val videoHeight: Int, onSurface: (Surface) -> Unit
) {
    private val thread = HandlerThread("video-preview").apply { start() }
    private val handler = Handler(thread.looper)
    private var egl: Egl? = null
    private var renderer: FrameRenderer? = null
    private var input: SurfaceTexture? = null
    private var surface: Surface? = null
    private val matrix = FloatArray(16)
    private var hasFrame = false
    private var canvasAspect = videoWidth.toFloat() / videoHeight
    private var fill = true

    @Volatile
    private var released = false

    init {
        handler.post {
            try {
                egl = Egl(target, false)
                val r = FrameRenderer()
                renderer = r
                val st = SurfaceTexture(r.videoTexture)
                input = st
                st.setOnFrameAvailableListener({
                    if (!released) {
                        st.updateTexImage()
                        st.getTransformMatrix(matrix)
                        hasFrame = true
                        draw()
                    }
                }, handler)
                val s = Surface(st)
                surface = s
                Handler(Looper.getMainLooper()).post { if (!released) onSurface(s) }
            } catch (e: Exception) {
                android.util.Log.e("Filezy", "video preview", e)
            }
        }
    }

    private fun change(block: (FrameRenderer) -> Unit) {
        handler.post {
            val r = renderer
            if (r != null && !released) {
                block(r)
                draw()
            }
        }
    }

    fun setColor(p: ColorParams) = change { it.setColor(p) }

    fun setShape(aspect: Float, crop: Boolean, text: Bitmap?) = change {
        canvasAspect = aspect
        fill = crop
        it.setText(text)
    }

    fun resize(width: Int, height: Int) = change {
        viewWidth = width
        viewHeight = height
    }

    private fun draw() {
        if (!hasFrame) return
        var w = viewWidth
        var h = (w / canvasAspect).toInt()
        if (h > viewHeight) {
            h = viewHeight
            w = (h * canvasAspect).toInt()
        }
        renderer?.draw(
            matrix, 0, videoWidth.toFloat() / videoHeight, canvasAspect, fill, videoWidth, videoHeight,
            (viewWidth - w) / 2, (viewHeight - h) / 2, w, h
        )
        egl?.swap()
    }

    fun release() {
        released = true
        handler.post {
            surface?.release()
            input?.release()
            renderer?.release()
            egl?.release()
            target.release()
            thread.quitSafely()
        }
    }
}
