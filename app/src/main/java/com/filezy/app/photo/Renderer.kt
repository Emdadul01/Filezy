package com.filezy.app.photo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Runs edits on bitmaps. The input is never changed or recycled; the result is the input itself only for "no change". */
object Renderer {

    private const val STRIP = 256

    fun apply(src: Bitmap, op: EditOp, maxPixels: Int): Bitmap = when (op) {
        is EditOp.Rotate -> turn(src, op.turn)
        is EditOp.Straighten -> straighten(src, op.degrees)
        is EditOp.Crop -> crop(src, op.box)
        is EditOp.Warp -> warp(src, op, maxPixels)
        is EditOp.Draw -> draw(src, op.shapes)
        is EditOp.Tune -> tune(src, op.params)
    }

    private fun blank(w: Int, h: Int): Bitmap = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)

    private fun smooth() = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    private fun turn(src: Bitmap, turn: Turn): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val sideways = turn == Turn.LEFT || turn == Turn.RIGHT
        val out = blank(if (sideways) src.height else src.width, if (sideways) src.width else src.height)
        val m = Matrix()
        when (turn) {
            Turn.LEFT -> {
                m.postRotate(-90f)
                m.postTranslate(0f, w)
            }
            Turn.RIGHT -> {
                m.postRotate(90f)
                m.postTranslate(h, 0f)
            }
            Turn.FLIP_HORIZONTAL -> {
                m.postScale(-1f, 1f)
                m.postTranslate(w, 0f)
            }
            Turn.FLIP_VERTICAL -> {
                m.postScale(1f, -1f)
                m.postTranslate(0f, h)
            }
        }
        Canvas(out).drawBitmap(src, m, Paint())
        return out
    }

    private fun straighten(src: Bitmap, degrees: Float): Bitmap {
        if (degrees == 0f) return src
        val s = Geometry.straightenScale(src.width.toFloat(), src.height.toFloat(), degrees)
        val out = blank((src.width * s).toInt(), (src.height * s).toInt())
        val m = Matrix()
        m.postTranslate(-src.width / 2f, -src.height / 2f)
        m.postRotate(degrees)
        m.postTranslate(out.width / 2f, out.height / 2f)
        Canvas(out).drawBitmap(src, m, smooth())
        return out
    }

    private fun crop(src: Bitmap, box: Box): Bitmap {
        val l = (box.l * src.width).roundToInt().coerceIn(0, src.width - 1)
        val t = (box.t * src.height).roundToInt().coerceIn(0, src.height - 1)
        val r = (box.r * src.width).roundToInt().coerceIn(l + 1, src.width)
        val b = (box.b * src.height).roundToInt().coerceIn(t + 1, src.height)
        if (l == 0 && t == 0 && r == src.width && b == src.height) return src
        val out = blank(r - l, b - t)
        Canvas(out).drawBitmap(src, -l.toFloat(), -t.toFloat(), Paint())
        return out
    }

    private fun warp(src: Bitmap, op: EditOp.Warp, maxPixels: Int): Bitmap {
        val w = src.width.toFloat()
        val h = src.height.toFloat()
        val to = FloatArray(8) { op.quad[it] * if (it % 2 == 0) w else h }
        val frame = if (op.keepFrame) Box(0f, 0f, w, h) else Geometry.bounds(to)
        val scale = min(1f, sqrt(maxPixels / max(1f, frame.w * frame.h)))
        for (i in 0 until 4) {
            to[i * 2] = (to[i * 2] - frame.l) * scale
            to[i * 2 + 1] = (to[i * 2 + 1] - frame.t) * scale
        }
        val out = blank((frame.w * scale).roundToInt(), (frame.h * scale).roundToInt())
        val canvas = Canvas(out)
        if (op.background != 0) canvas.drawColor(op.background)
        val m = Matrix()
        m.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, to, 0, 4)
        canvas.drawBitmap(src, m, smooth())
        return out
    }

    private fun draw(src: Bitmap, shapes: List<Shape>): Bitmap {
        if (shapes.isEmpty()) return src
        val out = blank(src.width, src.height)
        val canvas = Canvas(out)
        canvas.drawBitmap(src, 0f, 0f, Paint())
        val scale = max(src.width, src.height).toFloat()
        for (s in shapes) drawShape(canvas, s, scale, src)
        return out
    }

    private fun tune(src: Bitmap, p: ColorParams): Bitmap {
        if (p.isIdentity) return src
        val w = src.width
        val h = src.height
        val out = blank(w, h)
        val amount = p[Adjust.SHARPEN]
        val radius = if (amount > 0) ColorEngine.sharpenRadius(max(w, h)) else 0
        var y = 0
        while (y < h) {
            val end = min(h, y + STRIP)
            val top = max(0, y - radius)
            val bottom = min(h, end + radius)
            val pixels = IntArray(w * (bottom - top))
            src.getPixels(pixels, 0, w, 0, top, w, bottom - top)
            Parallel.rows(bottom - top) { a, b -> ColorEngine.colors(pixels, w, top, h, p, a, b) }
            if (amount > 0) {
                val sharp = IntArray(w * (end - y))
                val first = y - top
                Parallel.rows(end - y) { a, b ->
                    ColorEngine.sharpen(pixels, sharp, w, bottom - top, first + a, first + b, radius, amount, first)
                }
                out.setPixels(sharp, 0, w, 0, y, w, end - y)
            } else {
                out.setPixels(pixels, 0, w, 0, y, w, end - y)
            }
            y = end
        }
        return out
    }

    fun textPaint(size: Float, color: Int): Paint {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.typeface = Typeface.DEFAULT_BOLD
        p.textSize = size
        p.color = color
        return p
    }

    /**
     * Draws one shape. [scale] turns image units into canvas pixels (the longer side of the picture). [under] is the
     * picture below, needed to pixelate it.
     */
    fun drawShape(canvas: Canvas, shape: Shape, scale: Float, under: Bitmap) {
        val p = FloatArray(shape.points.size) { shape.points[it] * scale }
        val box = Geometry.bounds(p)
        val stroke = max(1f, shape.width * scale)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = shape.color
        paint.strokeWidth = stroke
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.style = if (shape.filled && shape.type.fillable) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        canvas.save()
        if (shape.angle != 0f) canvas.rotate(shape.angle, box.cx, box.cy)
        when (shape.type) {
            ShapeType.PEN, ShapeType.MARKER -> {
                if (shape.type == ShapeType.MARKER) {
                    paint.alpha = 110
                    paint.strokeWidth = stroke * 2.5f
                }
                if (p.size < 4 || (box.w == 0f && box.h == 0f)) {
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(p[0], p[1], paint.strokeWidth / 2f, paint)
                } else {
                    canvas.drawPath(smoothPath(p), paint)
                }
            }
            ShapeType.LINE -> canvas.drawLine(p[0], p[1], p[2], p[3], paint)
            ShapeType.ARROW, ShapeType.DOUBLE_ARROW -> {
                val length = hypot(p[2] - p[0], p[3] - p[1])
                val head = min(max(stroke * 4f, scale * 0.02f), length * 0.5f)
                canvas.drawLine(p[0], p[1], p[2], p[3], paint)
                arrowHead(canvas, p[0], p[1], p[2], p[3], head, paint)
                if (shape.type == ShapeType.DOUBLE_ARROW) arrowHead(canvas, p[2], p[3], p[0], p[1], head, paint)
            }
            ShapeType.RECT -> canvas.drawRect(box.l, box.t, box.r, box.b, paint)
            ShapeType.OVAL -> canvas.drawOval(RectF(box.l, box.t, box.r, box.b), paint)
            ShapeType.TRIANGLE -> {
                val path = Path()
                path.moveTo(box.cx, box.t)
                path.lineTo(box.r, box.b)
                path.lineTo(box.l, box.b)
                path.close()
                canvas.drawPath(path, paint)
            }
            ShapeType.STAR -> canvas.drawPath(star(box), paint)
            ShapeType.TEXT -> text(canvas, shape, box)
            ShapeType.PIXELATE -> pixelate(canvas, box, under, scale, shape.width)
        }
        canvas.restore()
    }

    private fun smoothPath(p: FloatArray): Path {
        val path = Path()
        path.moveTo(p[0], p[1])
        var i = 2
        while (i + 3 < p.size) {
            path.quadTo(p[i], p[i + 1], (p[i] + p[i + 2]) / 2f, (p[i + 1] + p[i + 3]) / 2f)
            i += 2
        }
        path.lineTo(p[p.size - 2], p[p.size - 1])
        return path
    }

    private fun arrowHead(canvas: Canvas, fromX: Float, fromY: Float, x: Float, y: Float, size: Float, paint: Paint) {
        val a = atan2(y - fromY, x - fromX)
        val spread = 0.52f
        val path = Path()
        path.moveTo(x - size * cos(a - spread), y - size * sin(a - spread))
        path.lineTo(x, y)
        path.lineTo(x - size * cos(a + spread), y - size * sin(a + spread))
        canvas.drawPath(path, paint)
    }

    private fun star(box: Box): Path {
        val path = Path()
        for (i in 0 until 10) {
            val a = -Math.PI / 2 + i * Math.PI / 5
            val r = if (i % 2 == 0) 1.0 else 0.42
            val x = box.cx + (cos(a) * r).toFloat() * box.w / 2f
            val y = box.cy + (sin(a) * r).toFloat() * box.h / 2f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return path
    }

    private fun text(canvas: Canvas, shape: Shape, box: Box) {
        val lines = shape.text.split('\n')
        val line = box.h / lines.size
        val paint = textPaint(line / Shape.LINE_HEIGHT, shape.color)
        // a thin dark (or light) edge keeps the text readable on any photo
        val edge = Paint(paint)
        val light = Color.red(shape.color) * 3 + Color.green(shape.color) * 6 + Color.blue(shape.color) > 1280
        edge.color = if (light) Color.argb(160, 0, 0, 0) else Color.argb(160, 255, 255, 255)
        edge.style = Paint.Style.STROKE
        edge.strokeWidth = paint.textSize * 0.08f
        val widest = lines.maxOf { paint.measureText(it) }
        val squeeze = if (widest > 0f) box.w / widest else 1f
        paint.textScaleX = squeeze
        edge.textScaleX = squeeze
        val metrics = paint.fontMetrics
        for ((i, s) in lines.withIndex()) {
            val base = box.t + i * line + (line - metrics.descent - metrics.ascent) / 2f
            canvas.drawText(s, box.l, base, edge)
            canvas.drawText(s, box.l, base, paint)
        }
    }

    private fun pixelate(canvas: Canvas, box: Box, under: Bitmap, scale: Float, size: Float) {
        val l = box.l.toInt().coerceIn(0, under.width)
        val t = box.t.toInt().coerceIn(0, under.height)
        val r = box.r.roundToInt().coerceIn(0, under.width)
        val b = box.b.roundToInt().coerceIn(0, under.height)
        if (r - l < 1 || b - t < 1) return
        // the size slider sets how coarse the blocks are
        val block = max(2, (scale * (0.008f + size * 1.5f)).roundToInt())
        val paint = Paint()
        val strip = IntArray((r - l) * block)
        var y = t
        while (y < b) {
            val bh = min(block, b - y)
            under.getPixels(strip, 0, r - l, l, y, r - l, bh)
            var x = l
            while (x < r) {
                val bw = min(block, r - x)
                var red = 0L
                var green = 0L
                var blue = 0L
                for (j in 0 until bh) {
                    for (i in 0 until bw) {
                        val c = strip[j * (r - l) + (x - l) + i]
                        red += Color.red(c)
                        green += Color.green(c)
                        blue += Color.blue(c)
                    }
                }
                val n = bw * bh
                paint.color = Color.rgb((red / n).toInt(), (green / n).toInt(), (blue / n).toInt())
                canvas.drawRect(x.toFloat(), y.toFloat(), (x + bw).toFloat(), (y + bh).toFloat(), paint)
                x += bw
            }
            y += block
        }
    }
}
