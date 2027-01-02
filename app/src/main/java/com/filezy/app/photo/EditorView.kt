package com.filezy.app.photo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The picture in the editor with the controls of the current tool: crop frame, distort corners, free edit or drawing.
 * One finger uses the tool; two fingers zoom and move the view (in free edit they zoom, turn and move the picture).
 */
class EditorView(context: Context) : View(context) {

    enum class Mode { VIEW, CROP, DISTORT, FREE, DRAW }

    /** What a finger does in draw mode. [shape] is null for select and eraser. */
    enum class DrawTool(val shape: ShapeType?) {
        SELECT(null), PEN(ShapeType.PEN), MARKER(ShapeType.MARKER), LINE(ShapeType.LINE), ARROW(ShapeType.ARROW),
        DOUBLE_ARROW(ShapeType.DOUBLE_ARROW), RECT(ShapeType.RECT), OVAL(ShapeType.OVAL), TRIANGLE(ShapeType.TRIANGLE),
        STAR(ShapeType.STAR), TEXT(ShapeType.TEXT), PIXELATE(ShapeType.PIXELATE), ERASER(null)
    }

    private enum class Drag {
        NONE, PAN, CROP, CORNER, EDGE, FREE_MOVE, FREE_RESIZE, NEW_SHAPE, MOVE_SHAPE, RESIZE, END, ROTATE, ERASE
    }

    companion object {
        /** Smallest and largest width or height in free edit, compared with the picture. */
        const val MIN_STRETCH = 0.1f
        const val MAX_STRETCH = 3f
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    var bitmap: Bitmap? = null
        private set

    var mode = Mode.VIEW
        private set

    // ---- view position: screen = origin + picture * scale
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    // ---- crop (picture pixels)
    var cropBox = Box(0f, 0f, 1f, 1f)
        private set
    private var cropRatio = 0f
    private var cropHandle = CropHandle.MOVE

    // ---- distort: corners TL, TR, BR, BL in parts of the width and height
    private var quad = identityQuad()
    private var dragIndex = 0

    // ---- free edit
    private var moveX = 0f
    private var moveY = 0f
    var freeAngle = 0f
        private set
    var stretchX = 1f
        private set
    var stretchY = 1f
        private set
    var freeBackground = 0
        private set
    private var freeHandle = CropHandle.MOVE

    /** A finger changed the angle or size in free edit: the sliders follow. */
    var onFreeChanged: (() -> Unit)? = null

    /** Straighten preview: the picture is shown turned, without waiting for a new bitmap. */
    var tilt = 0f
        set(value) {
            field = value
            invalidate()
        }

    /** Shows a dot as big as the brush in the middle, while the size or colour is being chosen. */
    var showBrush = false
        set(value) {
            field = value
            invalidate()
        }

    // ---- drawing
    var shapes: List<Shape> = emptyList()
        private set
    private var selected = -1
    private val undoStack = ArrayList<List<Shape>>()
    private val redoStack = ArrayList<List<Shape>>()
    var drawTool = DrawTool.PEN
        set(value) {
            field = value
            if (value != DrawTool.SELECT && value.shape != selectedShape()?.type) selected = -1
            invalidate()
            onDrawChanged?.invoke()
        }
    var drawColor = Color.rgb(229, 72, 12)
    var drawWidth = 0.008f
    var drawFilled = false
    var onDrawChanged: (() -> Unit)? = null

    /** The text tool was tapped on an empty place (picture units). */
    var onTextRequest: ((Float, Float) -> Unit)? = null

    /** True while a finger rests on the picture in view mode: show the picture as it was before. */
    var onCompare: ((Boolean) -> Unit)? = null
    private var comparing = false
    private val startCompare = Runnable {
        comparing = true
        onCompare?.invoke(true)
    }

    private var drag = Drag.NONE
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var gestureBefore: List<Shape> = emptyList()
    private val stroke = ArrayList<Float>()
    private var twoFinger = false
    private var spanBefore = 0f
    private var turnBefore = 0f
    private var midX = 0f
    private var midY = 0f
    private var lastTap = 0L

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    // ---------------------------------------------------------------- state

    fun setImage(bm: Bitmap?) {
        val old = bitmap
        bitmap = bm
        if (bm == null) return
        // the quick preview while a slider moves is the same picture, only smaller: keep the zoom for it
        if (old == null || abs(old.width.toFloat() / old.height - bm.width.toFloat() / bm.height) > 0.02f) resetView()
        invalidate()
    }

    fun setMode(m: Mode) {
        mode = m
        drag = Drag.NONE
        resetView()
        val bm = bitmap
        if (bm != null) {
            cropRatio = 0f
            cropBox = Box(0f, 0f, bm.width.toFloat(), bm.height.toFloat())
        }
        resetQuad()
        resetFree()
        tilt = 0f
        showBrush = false
        shapes = emptyList()
        selected = -1
        undoStack.clear()
        redoStack.clear()
        if (m == Mode.DRAW) drawTool = DrawTool.PEN
        invalidate()
    }

    fun resetView() {
        zoom = 1f
        panX = 0f
        panY = 0f
        invalidate()
    }

    /** 0 = any shape. */
    fun setCropRatio(ratio: Float) {
        val bm = bitmap ?: return
        cropRatio = ratio
        cropBox = if (ratio > 0f) {
            Geometry.centredCrop(bm.width.toFloat(), bm.height.toFloat(), ratio)
        } else {
            Box(0f, 0f, bm.width.toFloat(), bm.height.toFloat())
        }
        invalidate()
    }

    /** The crop as parts of the picture, or null when the whole picture is still selected. */
    fun cropResult(): Box? {
        val bm = bitmap ?: return null
        val b = cropBox
        if (b.l < 0.5f && b.t < 0.5f && b.r > bm.width - 0.5f && b.b > bm.height - 0.5f) return null
        return Box(b.l / bm.width, b.t / bm.height, b.r / bm.width, b.b / bm.height)
    }

    private fun identityQuad() = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)

    fun resetQuad() {
        quad = identityQuad()
        invalidate()
    }

    fun distortResult(): FloatArray? = if (quad.contentEquals(identityQuad())) null else quad.copyOf()

    fun resetFree() {
        moveX = 0f
        moveY = 0f
        freeAngle = 0f
        stretchX = 1f
        stretchY = 1f
        invalidate()
    }

    fun setFree(angle: Float = freeAngle, sx: Float = stretchX, sy: Float = stretchY, background: Int = freeBackground) {
        freeAngle = angle
        stretchX = sx
        stretchY = sy
        freeBackground = background
        invalidate()
    }

    private fun freeCorners(): FloatArray {
        val bm = bitmap ?: return identityQuad()
        return Geometry.freeQuad(bm.width.toFloat(), bm.height.toFloat(), moveX, moveY, 1f, freeAngle, stretchX, stretchY)
    }

    /** Free edit corners as parts of the picture, or null when nothing was moved. */
    fun freeResult(): FloatArray? {
        val bm = bitmap ?: return null
        if (moveX == 0f && moveY == 0f && freeAngle == 0f && stretchX == 1f && stretchY == 1f) return null
        val c = freeCorners()
        return FloatArray(8) { c[it] / if (it % 2 == 0) bm.width else bm.height }
    }

    // ---------------------------------------------------------------- drawing edits

    fun selectedShape(): Shape? = shapes.getOrNull(selected)

    val canUndoDraw: Boolean get() = undoStack.isNotEmpty()
    val canRedoDraw: Boolean get() = redoStack.isNotEmpty()

    private fun commit(before: List<Shape>) {
        if (before.size == shapes.size && before.indices.all { before[it] === shapes[it] }) return
        undoStack.add(before)
        if (undoStack.size > 100) undoStack.removeAt(0)
        redoStack.clear()
        onDrawChanged?.invoke()
    }

    private fun edit(change: () -> Unit) {
        val before = shapes
        change()
        commit(before)
        invalidate()
    }

    fun undoDraw() {
        if (undoStack.isEmpty()) return
        redoStack.add(shapes)
        shapes = undoStack.removeAt(undoStack.size - 1)
        selected = -1
        invalidate()
        onDrawChanged?.invoke()
    }

    fun redoDraw() {
        if (redoStack.isEmpty()) return
        undoStack.add(shapes)
        shapes = redoStack.removeAt(redoStack.size - 1)
        selected = -1
        invalidate()
        onDrawChanged?.invoke()
    }

    fun addShape(shape: Shape) {
        edit {
            shapes = shapes + shape
            selected = shapes.size - 1
        }
        onDrawChanged?.invoke()
    }

    fun changeSelected(change: (Shape) -> Shape) {
        val s = selectedShape() ?: return
        edit { replace(selected, change(s)) }
        onDrawChanged?.invoke()
    }

    /** While a slider moves: no undo step for every tick. Call [endLiveChange] afterwards. */
    fun liveChange(change: (Shape) -> Shape) {
        val s = selectedShape() ?: return
        if (liveBefore == null) liveBefore = shapes
        replace(selected, change(s))
        invalidate()
    }

    private var liveBefore: List<Shape>? = null

    fun endLiveChange() {
        liveBefore?.let { commit(it) }
        liveBefore = null
    }

    fun deleteSelected() {
        if (selected !in shapes.indices) return
        edit {
            shapes = shapes.filterIndexed { i, _ -> i != selected }
            selected = -1
        }
        onDrawChanged?.invoke()
    }

    private fun replace(index: Int, shape: Shape) {
        shapes = shapes.mapIndexed { i, s -> if (i == index) shape else s }
    }

    // ---------------------------------------------------------------- mapping

    private fun fitScale(): Float {
        val bm = bitmap ?: return 1f
        // distort and free edit need room around the picture to pull dots outwards
        val pad = if (mode == Mode.DISTORT || mode == Mode.FREE) min(width, height) * 0.12f else dp(24f)
        return max(0.01f, min((width - 2 * pad) / bm.width, (height - 2 * pad) / bm.height))
    }

    private fun scale() = fitScale() * zoom

    private fun originX() = (width - (bitmap?.width ?: 0) * scale()) / 2f + panX

    private fun originY() = (height - (bitmap?.height ?: 0) * scale()) / 2f + panY

    private fun sx(x: Float) = originX() + x * scale()
    private fun sy(y: Float) = originY() + y * scale()
    private fun ix(x: Float) = (x - originX()) / scale()
    private fun iy(y: Float) = (y - originY()) / scale()

    private fun longSide(): Float = bitmap?.let { max(it.width, it.height).toFloat() } ?: 1f

    /** Picture units (see [Shape]) to screen. */
    private fun ux(x: Float) = sx(x * longSide())
    private fun uy(y: Float) = sy(y * longSide())

    // ---------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        val bm = bitmap ?: return
        when (mode) {
            Mode.DISTORT -> drawDistort(canvas, bm)
            Mode.FREE -> drawFree(canvas, bm)
            else -> {
                checker(canvas, sx(0f), sy(0f), sx(bm.width.toFloat()), sy(bm.height.toFloat()))
                canvas.save()
                canvas.translate(originX(), originY())
                canvas.scale(scale(), scale())
                if (tilt != 0f) {
                    // turned and enlarged just enough that no empty corner shows, exactly like the applied result
                    val w = bm.width.toFloat()
                    val h = bm.height.toFloat()
                    val grow = 1f / Geometry.straightenScale(w, h, tilt)
                    canvas.clipRect(0f, 0f, w, h)
                    canvas.scale(grow, grow, w / 2f, h / 2f)
                    canvas.rotate(tilt, w / 2f, h / 2f)
                }
                canvas.drawBitmap(bm, 0f, 0f, bitmapPaint)
                if (mode == Mode.DRAW) {
                    canvas.clipRect(0f, 0f, bm.width.toFloat(), bm.height.toFloat())
                    for (s in shapes) Renderer.drawShape(canvas, s, longSide(), bm)
                    liveShape()?.let { Renderer.drawShape(canvas, it, longSide(), bm) }
                }
                canvas.restore()
                if (mode == Mode.CROP) drawCrop(canvas)
                if (mode == Mode.DRAW) {
                    drawSelection(canvas)
                    if (showBrush) drawBrush(canvas)
                }
            }
        }
    }

    private fun drawBrush(canvas: Canvas) {
        val radius = max(dp(1f), drawWidth * longSide() * scale() / 2f)
        fill.color = drawColor
        canvas.drawCircle(width / 2f, height / 2f, radius, fill)
        line.color = Color.WHITE
        line.strokeWidth = dp(1.5f)
        canvas.drawCircle(width / 2f, height / 2f, radius + dp(1.5f), line)
    }

    private fun checker(canvas: Canvas, l: Float, t: Float, r: Float, b: Float) {
        val cell = dp(12f)
        canvas.save()
        canvas.clipRect(l, t, r, b)
        canvas.drawColor(Color.rgb(58, 58, 62))
        fill.color = Color.rgb(78, 78, 82)
        var row = 0
        var y = max(t, 0f)
        while (y < min(b, height.toFloat())) {
            var x = max(l, 0f) + if (row % 2 == 0) 0f else cell
            while (x < min(r, width.toFloat())) {
                canvas.drawRect(x, y, x + cell, y + cell, fill)
                x += cell * 2
            }
            y += cell
            row++
        }
        canvas.restore()
    }

    private fun knob(canvas: Canvas, x: Float, y: Float, radius: Float = dp(8f)) {
        fill.color = Color.WHITE
        canvas.drawCircle(x, y, radius, fill)
        line.color = Color.rgb(229, 72, 12)
        line.strokeWidth = dp(2.5f)
        canvas.drawCircle(x, y, radius, line)
    }

    private fun outline(canvas: Canvas, pts: FloatArray) {
        val path = Path()
        path.moveTo(pts[0], pts[1])
        var i = 2
        while (i < pts.size) {
            path.lineTo(pts[i], pts[i + 1])
            i += 2
        }
        path.close()
        line.color = Color.argb(150, 0, 0, 0)
        line.strokeWidth = dp(3f)
        canvas.drawPath(path, line)
        line.color = Color.WHITE
        line.strokeWidth = dp(1.25f)
        canvas.drawPath(path, line)
    }

    private fun drawCrop(canvas: Canvas) {
        val l = sx(cropBox.l)
        val t = sy(cropBox.t)
        val r = sx(cropBox.r)
        val b = sy(cropBox.b)
        fill.color = Color.argb(150, 0, 0, 0)
        canvas.drawRect(0f, 0f, width.toFloat(), t, fill)
        canvas.drawRect(0f, b, width.toFloat(), height.toFloat(), fill)
        canvas.drawRect(0f, t, l, b, fill)
        canvas.drawRect(r, t, width.toFloat(), b, fill)
        line.color = Color.argb(140, 255, 255, 255)
        line.strokeWidth = dp(0.75f)
        for (i in 1..2) {
            val x = l + (r - l) * i / 3f
            val y = t + (b - t) * i / 3f
            canvas.drawLine(x, t, x, b, line)
            canvas.drawLine(l, y, r, y, line)
        }
        outline(canvas, floatArrayOf(l, t, r, t, r, b, l, b))
        for (h in CropHandle.values()) {
            if (h == CropHandle.MOVE) continue
            knob(canvas, l + (r - l) * (h.dx + 1) / 2f, t + (b - t) * (h.dy + 1) / 2f, if (h.dx != 0 && h.dy != 0) dp(8f) else dp(5f))
        }
    }

    private fun screenQuad(bm: Bitmap): FloatArray =
        FloatArray(8) { if (it % 2 == 0) sx(quad[it] * bm.width) else sy(quad[it] * bm.height) }

    private fun drawWarped(canvas: Canvas, bm: Bitmap, to: FloatArray) {
        val w = bm.width.toFloat()
        val h = bm.height.toFloat()
        val m = Matrix()
        m.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, to, 0, 4)
        canvas.drawBitmap(bm, m, bitmapPaint)
    }

    private fun drawDistort(canvas: Canvas, bm: Bitmap) {
        val q = screenQuad(bm)
        drawWarped(canvas, bm, q)
        outline(canvas, q)
        for (i in 0 until 4) {
            knob(canvas, q[i * 2], q[i * 2 + 1], dp(10f))
            val j = (i + 1) % 4
            knob(canvas, (q[i * 2] + q[j * 2]) / 2f, (q[i * 2 + 1] + q[j * 2 + 1]) / 2f, dp(6f))
        }
    }

    private fun drawFree(canvas: Canvas, bm: Bitmap) {
        val l = sx(0f)
        val t = sy(0f)
        val r = sx(bm.width.toFloat())
        val b = sy(bm.height.toFloat())
        checker(canvas, l, t, r, b)
        canvas.save()
        canvas.clipRect(l, t, r, b)
        if (freeBackground != 0) canvas.drawColor(freeBackground)
        val c = freeCorners()
        drawWarped(canvas, bm, FloatArray(8) { if (it % 2 == 0) sx(c[it]) else sy(c[it]) })
        canvas.restore()
        outline(canvas, floatArrayOf(l, t, r, t, r, b, l, b))
        // the 8 dots sit on the picture itself, so they move and turn with it
        outline(canvas, FloatArray(8) { if (it % 2 == 0) sx(c[it]) else sy(c[it]) })
        for (h in CropHandle.values()) {
            if (h == CropHandle.MOVE) continue
            val p = freeDot(c, h)
            knob(canvas, p[0], p[1], if (h.dx != 0 && h.dy != 0) dp(9f) else dp(6f))
        }
    }

    /** Screen position of one dot of the free edit corners [c] (TL, TR, BR, BL). */
    private fun freeDot(c: FloatArray, h: CropHandle): FloatArray {
        val u = (h.dx + 1) / 2f
        val v = (h.dy + 1) / 2f
        val topX = c[0] + (c[2] - c[0]) * u
        val topY = c[1] + (c[3] - c[1]) * u
        val bottomX = c[6] + (c[4] - c[6]) * u
        val bottomY = c[7] + (c[5] - c[7]) * u
        return floatArrayOf(sx(topX + (bottomX - topX) * v), sy(topY + (bottomY - topY) * v))
    }

    /** The shape being drawn with the finger right now. */
    private fun liveShape(): Shape? {
        if (drag != Drag.NEW_SHAPE) return null
        val type = drawTool.shape ?: return null
        val pts = if (type.freehand) {
            if (stroke.size < 2) return null
            stroke.toFloatArray()
        } else {
            floatArrayOf(downX, downY, lastX, lastY)
        }
        return Shape(type, pts, drawColor, drawWidth, drawFilled)
    }

    /** Screen positions of the corners of a shape's frame, turned with the shape. */
    private fun shapeCorners(s: Shape): FloatArray {
        val b = s.bounds()
        val pad = (if (s.type.freehand) s.width else 0f)
        val raw = floatArrayOf(b.l - pad, b.t - pad, b.r + pad, b.t - pad, b.r + pad, b.b + pad, b.l - pad, b.b + pad)
        val out = FloatArray(8)
        for (i in 0 until 4) {
            val p = Geometry.rotate(raw[i * 2], raw[i * 2 + 1], b.cx, b.cy, s.angle)
            out[i * 2] = ux(p[0])
            out[i * 2 + 1] = uy(p[1])
        }
        return out
    }

    private fun rotateKnob(s: Shape): FloatArray {
        val b = s.bounds()
        val reach = b.h / 2f + dp(32f) / (scale() * longSide())
        val p = Geometry.rotate(b.cx, b.cy - reach, b.cx, b.cy, s.angle)
        return floatArrayOf(ux(p[0]), uy(p[1]))
    }

    private fun drawSelection(canvas: Canvas) {
        val s = selectedShape() ?: return
        if (s.type.straight) {
            knob(canvas, ux(s.points[0]), uy(s.points[1]), dp(9f))
            knob(canvas, ux(s.points[2]), uy(s.points[3]), dp(9f))
            return
        }
        val c = shapeCorners(s)
        outline(canvas, c)
        if (s.type.rotatable) {
            val k = rotateKnob(s)
            line.color = Color.WHITE
            line.strokeWidth = dp(1.25f)
            canvas.drawLine((c[0] + c[2]) / 2f, (c[1] + c[3]) / 2f, k[0], k[1], line)
            knob(canvas, k[0], k[1])
        }
        for (i in 0 until 4) knob(canvas, c[i * 2], c[i * 2 + 1])
    }

    // ---------------------------------------------------------------- touch

    private fun near(x: Float, y: Float, tx: Float, ty: Float) = hypot(x - tx, y - ty) <= dp(24f)

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (bitmap == null || !isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                twoFinger = false
                down(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 2) {
                cancelDrag()
                twoFinger = true
                startTwoFinger(event)
            }
            MotionEvent.ACTION_MOVE -> {
                if (twoFinger) {
                    if (event.pointerCount >= 2) moveTwoFinger(event)
                } else {
                    move(event.x, event.y)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.pointerCount == 2) {
                // wait for the last finger: it must not start drawing
                spanBefore = 0f
            } else {
                spanBefore = -1f
            }
            MotionEvent.ACTION_UP -> {
                if (!twoFinger) up(event.x, event.y)
                twoFinger = false
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelDrag()
                twoFinger = false
            }
        }
        invalidate()
        return true
    }

    private fun startTwoFinger(e: MotionEvent) {
        val dx = e.getX(1) - e.getX(0)
        val dy = e.getY(1) - e.getY(0)
        spanBefore = hypot(dx, dy)
        turnBefore = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        midX = (e.getX(0) + e.getX(1)) / 2f
        midY = (e.getY(0) + e.getY(1)) / 2f
    }

    private fun moveTwoFinger(e: MotionEvent) {
        if (spanBefore <= 0f) {
            startTwoFinger(e)
            return
        }
        val oldSpan = spanBefore
        val oldTurn = turnBefore
        val oldX = midX
        val oldY = midY
        startTwoFinger(e)
        if (oldSpan < 10f || spanBefore < 10f) return
        val factor = spanBefore / oldSpan
        if (mode == Mode.FREE) {
            var d = turnBefore - oldTurn
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            // both sides grow by the same amount and stop together, so the shape is kept
            val f = factor.coerceIn(
                min(1f, MIN_STRETCH / min(stretchX, stretchY)), max(1f, MAX_STRETCH / max(stretchX, stretchY))
            )
            stretchX *= f
            stretchY *= f
            var a = freeAngle + d
            if (a > 180f) a -= 360f
            if (a < -180f) a += 360f
            freeAngle = a
            moveBy((midX - oldX) / scale(), (midY - oldY) / scale())
            onFreeChanged?.invoke()
            return
        }
        // keep the point between the fingers in place while zooming
        val px = ix(oldX)
        val py = iy(oldY)
        zoom = (zoom * factor).coerceIn(1f, 8f)
        panX += midX - sx(px)
        panY += midY - sy(py)
        limitPan()
    }

    private fun moveBy(dx: Float, dy: Float) {
        val bm = bitmap ?: return
        moveX = (moveX + dx).coerceIn(-bm.width.toFloat(), bm.width.toFloat())
        moveY = (moveY + dy).coerceIn(-bm.height.toFloat(), bm.height.toFloat())
    }

    private fun limitPan() {
        val bm = bitmap ?: return
        val mx = max(0f, (bm.width * scale() - width) / 2f) + width * 0.25f * (zoom - 1f).coerceAtMost(1f)
        val my = max(0f, (bm.height * scale() - height) / 2f) + height * 0.25f * (zoom - 1f).coerceAtMost(1f)
        panX = panX.coerceIn(-mx, mx)
        panY = panY.coerceIn(-my, my)
    }

    private fun cancelDrag() {
        removeCallbacks(startCompare)
        endCompare()
        if (mode == Mode.DRAW && drag != Drag.NONE) shapes = gestureBefore
        drag = Drag.NONE
        stroke.clear()
    }

    private fun endCompare() {
        if (!comparing) return
        comparing = false
        onCompare?.invoke(false)
    }

    private fun down(x: Float, y: Float) {
        lastX = x
        lastY = y
        drag = Drag.NONE
        when (mode) {
            Mode.VIEW -> {
                drag = Drag.PAN
                postDelayed(startCompare, 350)
            }
            Mode.CROP -> downCrop(x, y)
            Mode.DISTORT -> downDistort(x, y)
            Mode.FREE -> downFree(x, y)
            Mode.DRAW -> downDraw(x, y)
        }
        downX = lastX
        downY = lastY
        if (mode == Mode.DRAW) {
            // drawing works in picture units
            downX = ix(x) / longSide()
            downY = iy(y) / longSide()
            lastX = downX
            lastY = downY
        }
    }

    private fun downCrop(x: Float, y: Float) {
        val l = sx(cropBox.l)
        val t = sy(cropBox.t)
        val r = sx(cropBox.r)
        val b = sy(cropBox.b)
        var best: CropHandle? = null
        var bestDistance = dp(28f)
        for (h in CropHandle.values()) {
            if (h == CropHandle.MOVE) continue
            val d = hypot(x - (l + (r - l) * (h.dx + 1) / 2f), y - (t + (b - t) * (h.dy + 1) / 2f))
            if (d < bestDistance) {
                best = h
                bestDistance = d
            }
        }
        cropHandle = best ?: CropHandle.MOVE
        drag = if (best != null || (x in l..r && y in t..b)) Drag.CROP else Drag.PAN
    }

    private fun downFree(x: Float, y: Float) {
        val c = freeCorners()
        drag = Drag.FREE_MOVE
        var bestDistance = dp(28f)
        for (h in CropHandle.values()) {
            if (h == CropHandle.MOVE) continue
            val p = freeDot(c, h)
            val d = hypot(x - p[0], y - p[1])
            if (d < bestDistance) {
                bestDistance = d
                freeHandle = h
                drag = Drag.FREE_RESIZE
            }
        }
    }

    private fun resizeFree(x: Float, y: Float) {
        val bm = bitmap ?: return
        val halfW = bm.width / 2f
        val halfH = bm.height / 2f
        val r = Geometry.resizeTurned(
            halfW + moveX, halfH + moveY, halfW * stretchX, halfH * stretchY, freeAngle, freeHandle, ix(x), iy(y),
            halfW * MIN_STRETCH, halfW * MAX_STRETCH, halfH * MIN_STRETCH, halfH * MAX_STRETCH
        )
        moveX = r[0] - halfW
        moveY = r[1] - halfH
        stretchX = r[2] / halfW
        stretchY = r[3] / halfH
        onFreeChanged?.invoke()
    }

    private fun downDistort(x: Float, y: Float) {
        val bm = bitmap ?: return
        val q = screenQuad(bm)
        var bestDistance = dp(36f)
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            val corner = hypot(x - q[i * 2], y - q[i * 2 + 1])
            if (corner < bestDistance) {
                bestDistance = corner
                dragIndex = i
                drag = Drag.CORNER
            }
            val side = hypot(x - (q[i * 2] + q[j * 2]) / 2f, y - (q[i * 2 + 1] + q[j * 2 + 1]) / 2f)
            if (side < bestDistance) {
                bestDistance = side
                dragIndex = i
                drag = Drag.EDGE
            }
        }
    }

    private fun downDraw(x: Float, y: Float) {
        gestureBefore = shapes
        stroke.clear()
        val px = ix(x) / longSide()
        val py = iy(y) / longSide()
        val slop = dp(16f) / (scale() * longSide())

        if (drawTool == DrawTool.ERASER) {
            drag = Drag.ERASE
            erase(px, py, slop)
            return
        }
        val s = selectedShape()
        if (s != null) {
            if (s.type.straight) {
                for (end in 0..1) {
                    if (near(x, y, ux(s.points[end * 2]), uy(s.points[end * 2 + 1]))) {
                        dragIndex = end
                        drag = Drag.END
                        return
                    }
                }
            } else {
                if (s.type.rotatable) {
                    val k = rotateKnob(s)
                    if (near(x, y, k[0], k[1])) {
                        drag = Drag.ROTATE
                        return
                    }
                }
                val c = shapeCorners(s)
                for (i in 0 until 4) {
                    if (near(x, y, c[i * 2], c[i * 2 + 1])) {
                        drag = Drag.RESIZE
                        return
                    }
                }
            }
            if (s.hit(px, py, slop)) {
                drag = Drag.MOVE_SHAPE
                return
            }
        }
        if (drawTool == DrawTool.SELECT || drawTool == DrawTool.TEXT) {
            val found = shapes.indices.reversed().firstOrNull {
                shapes[it].hit(px, py, slop) && (drawTool == DrawTool.SELECT || shapes[it].type == ShapeType.TEXT)
            }
            selected = found ?: -1
            onDrawChanged?.invoke()
            drag = when {
                found != null -> Drag.MOVE_SHAPE
                drawTool == DrawTool.TEXT -> Drag.NEW_SHAPE
                else -> Drag.PAN
            }
            return
        }
        selected = -1
        drag = Drag.NEW_SHAPE
        if (drawTool.shape?.freehand == true) {
            stroke.add(px)
            stroke.add(py)
        }
        onDrawChanged?.invoke()
    }

    private fun erase(px: Float, py: Float, slop: Float) {
        val left = shapes.filterNot { it.hit(px, py, slop) }
        if (left.size != shapes.size) {
            shapes = left
            selected = -1
        }
    }

    private fun move(x: Float, y: Float) {
        val bm = bitmap ?: return
        if (mode == Mode.DRAW) {
            moveDraw(x, y)
            return
        }
        val dx = x - lastX
        val dy = y - lastY
        when (drag) {
            Drag.PAN -> {
                if (hypot(x - downX, y - downY) > dp(8f)) removeCallbacks(startCompare)
                if (zoom > 1f) {
                    panX += dx
                    panY += dy
                    limitPan()
                }
            }
            Drag.CROP -> {
                val move = cropHandle == CropHandle.MOVE
                cropBox = Geometry.dragCrop(
                    cropBox, cropHandle,
                    if (move) dx / scale() else ix(x), if (move) dy / scale() else iy(y),
                    bm.width.toFloat(), bm.height.toFloat(), cropRatio, dp(48f) / scale()
                )
            }
            Drag.CORNER, Drag.EDGE -> {
                val next = quad.copyOf()
                val moved = if (drag == Drag.CORNER) intArrayOf(dragIndex) else intArrayOf(dragIndex, (dragIndex + 1) % 4)
                for (i in moved) {
                    next[i * 2] = (next[i * 2] + dx / scale() / bm.width).coerceIn(-0.75f, 1.75f)
                    next[i * 2 + 1] = (next[i * 2 + 1] + dy / scale() / bm.height).coerceIn(-0.75f, 1.75f)
                }
                // a folded picture cannot be drawn, so such a move is ignored
                if (Geometry.isConvex(next, 0.01f)) quad = next
            }
            Drag.FREE_MOVE -> moveBy(dx / scale(), dy / scale())
            Drag.FREE_RESIZE -> resizeFree(x, y)
            else -> {}
        }
        lastX = x
        lastY = y
    }

    private fun moveDraw(x: Float, y: Float) {
        val px = ix(x) / longSide()
        val py = iy(y) / longSide()
        val unit = scale() * longSide()
        val s = selectedShape()
        when (drag) {
            Drag.NEW_SHAPE -> if (drawTool.shape?.freehand == true) {
                val n = stroke.size
                if (hypot(px - stroke[n - 2], py - stroke[n - 1]) * unit > dp(2f)) {
                    stroke.add(px)
                    stroke.add(py)
                }
            }
            Drag.MOVE_SHAPE -> if (s != null) replace(selected, s.moved(px - lastX, py - lastY))
            Drag.RESIZE -> if (s != null) replace(selected, s.resizedTo(px, py, dp(8f) / unit))
            Drag.END -> if (s != null) replace(selected, s.withEnd(dragIndex, px, py))
            Drag.ROTATE -> if (s != null) replace(selected, s.rotatedTo(px, py))
            Drag.ERASE -> erase(px, py, dp(16f) / unit)
            Drag.PAN -> {
                // select tool on an empty place: move the zoomed picture (screen movement)
                if (zoom > 1f) {
                    panX += (px - lastX) * unit
                    panY += (py - lastY) * unit
                    limitPan()
                }
                return
            }
            else -> {}
        }
        lastX = px
        lastY = py
    }

    private fun up(x: Float, y: Float) {
        removeCallbacks(startCompare)
        val wasComparing = comparing
        endCompare()
        if (mode == Mode.VIEW && !wasComparing && hypot(x - downX, y - downY) < dp(12f)) {
            val now = System.currentTimeMillis()
            if (now - lastTap < 300) {
                zoom = if (zoom > 1.05f) 1f else 2.5f
                panX = 0f
                panY = 0f
            }
            lastTap = now
        }
        if (mode == Mode.DRAW && drag != Drag.NONE) {
            if (drag == Drag.NEW_SHAPE) finishShape()
            commit(gestureBefore)
            onDrawChanged?.invoke()
        }
        drag = Drag.NONE
        stroke.clear()
    }

    private fun finishShape() {
        if (drawTool == DrawTool.TEXT) {
            onTextRequest?.invoke(downX, downY)
            return
        }
        val s = liveShape() ?: return
        // 8 dp on screen: a tap must not leave an invisible shape behind
        if (s.tooSmall(dp(8f) / (scale() * longSide()))) return
        shapes = shapes + s
        // shapes stay selected so they can be moved and resized at once; pen strokes do not
        selected = if (s.type.freehand) -1 else shapes.size - 1
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(startCompare)
        super.onDetachedFromWindow()
    }
}
