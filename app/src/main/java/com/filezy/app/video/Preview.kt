package com.filezy.app.video

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Surface
import com.filezy.app.photo.ColorParams
import java.util.concurrent.atomic.AtomicReference

/**
 * Live preview with the same renderer as export, shown on [target]. [onSurface] gives two inputs: one for the normal
 * player and one for the fast player. The one that sent the newest frame is shown.
 */
class Preview(
    private val target: SurfaceTexture, private var viewWidth: Int, private var viewHeight: Int,
    private val videoWidth: Int, private val videoHeight: Int, onSurface: (normal: Surface, fast: Surface) -> Unit
) {
    private val thread = HandlerThread("video-preview").apply { start() }
    private val handler = Handler(thread.looper)
    private var egl: Egl? = null
    private var renderer: FrameRenderer? = null
    private var input: SurfaceTexture? = null
    private var surface: Surface? = null
    private var fastInput: SurfaceTexture? = null
    private var fastSurface: Surface? = null
    private var shownTexture = 0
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
                val st = listen(r.videoTexture)
                input = st
                val fst = listen(r.fastTexture)
                fastInput = fst
                val normal = Surface(st)
                surface = normal
                val fast = Surface(fst)
                fastSurface = fast
                Handler(Looper.getMainLooper()).post { if (!released) onSurface(normal, fast) }
            } catch (e: Exception) {
                android.util.Log.e("Filezy", "video preview", e)
            }
        }
    }

    /** An input that shows its frames as they arrive. Call on the GL thread. */
    private fun listen(texture: Int): SurfaceTexture {
        val st = SurfaceTexture(texture)
        st.setOnFrameAvailableListener({
            safely {
                st.updateTexImage()
                st.getTransformMatrix(matrix)
                shownTexture = texture
                hasFrame = true
                draw()
            }
        }, handler)
        return st
    }

    /** Work on the GL thread; a GL error is logged and never closes the app. */
    private fun safely(block: () -> Unit) {
        if (released) return
        try {
            block()
        } catch (e: Exception) {
            android.util.Log.e("Filezy", "video preview", e)
        }
    }

    // Sliders and finger moves send many values: only the newest waiting one is drawn.
    private class Shape(val aspect: Float, val crop: Boolean, val text: Bitmap?)

    private val nextColor = AtomicReference<ColorParams?>()
    private val nextShape = AtomicReference<Shape?>()
    private val update = Runnable {
        safely {
            val r = renderer ?: return@safely
            nextColor.getAndSet(null)?.let { r.setColor(it) }
            nextShape.getAndSet(null)?.let {
                canvasAspect = it.aspect
                fill = it.crop
                r.setText(it.text)
            }
            draw()
        }
    }

    private fun changed() {
        handler.removeCallbacks(update)
        handler.post(update)
    }

    fun setColor(p: ColorParams) {
        nextColor.set(p)
        changed()
    }

    fun setShape(aspect: Float, crop: Boolean, text: Bitmap?) {
        nextShape.set(Shape(aspect, crop, text))
        changed()
    }

    fun resize(width: Int, height: Int) {
        handler.post {
            safely {
                viewWidth = width
                viewHeight = height
                draw()
            }
        }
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
            (viewWidth - w) / 2, (viewHeight - h) / 2, w, h, shownTexture
        )
        egl?.swap()
    }

    fun release() {
        released = true
        handler.post {
            surface?.release()
            input?.release()
            fastSurface?.release()
            fastInput?.release()
            renderer?.release()
            egl?.release()
            target.release()
            thread.quitSafely()
        }
    }
}
