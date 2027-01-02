package com.filezy.app.photo

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

enum class ShapeType {
    PEN, MARKER, LINE, ARROW, DOUBLE_ARROW, RECT, OVAL, TRIANGLE, STAR, TEXT, PIXELATE;

    val freehand: Boolean get() = this == PEN || this == MARKER
    val straight: Boolean get() = this == LINE || this == ARROW || this == DOUBLE_ARROW
    val boxed: Boolean get() = !freehand && !straight
    val fillable: Boolean get() = this == RECT || this == OVAL || this == TRIANGLE || this == STAR
    val rotatable: Boolean get() = !straight && this != PIXELATE
}

/**
 * One drawing on the photo. All numbers are in "image units": pixels divided by the longer side of the picture, so the
 * same shape looks the same on the small preview and on the full size file.
 *
 * [points]: freehand = x0, y0, x1, y1 ...; line and arrows = start x, y, end x, y; all others = two opposite corners.
 * The shape is turned by [angle] degrees around the middle of its bounds. A shape is never changed, only replaced.
 */
class Shape(
    val type: ShapeType,
    val points: FloatArray,
    val color: Int,
    val width: Float,
    val filled: Boolean = false,
    val angle: Float = 0f,
    val text: String = ""
) {
    companion object {
        /** Height of one line of text compared with its letter size. */
        const val LINE_HEIGHT = 1.25f

        /** Letter size for a position of the size slider (which is also the line width of other shapes). */
        fun textSizeFor(width: Float): Float = 0.035f + width * 2f

        fun widthForTextSize(size: Float): Float = (size - 0.035f) / 2f
    }

    fun copy(
        points: FloatArray = this.points,
        color: Int = this.color,
        width: Float = this.width,
        filled: Boolean = this.filled,
        angle: Float = this.angle,
        text: String = this.text
    ) = Shape(type, points, color, width, filled, angle, text)

    fun bounds(): Box = Geometry.bounds(points)

    /** Text only: the letter size in image units. */
    fun textSize(): Float = bounds().h / text.split('\n').size / LINE_HEIGHT

    /** Text only: bigger or smaller letters around the same middle. */
    fun withTextSize(size: Float): Shape {
        val b = bounds()
        val f = size / max(textSize(), 1e-6f)
        return copy(points = FloatArray(points.size) {
            if (it % 2 == 0) b.cx + (points[it] - b.cx) * f else b.cy + (points[it] - b.cy) * f
        })
    }

    /** (x, y) seen by the shape itself, that is, before it was turned. */
    fun toLocal(x: Float, y: Float): FloatArray {
        val b = bounds()
        return Geometry.rotate(x, y, b.cx, b.cy, -angle)
    }

    /** True when a finger at (x, y) is on the shape; [slop] is the finger size in image units. */
    fun hit(x: Float, y: Float, slop: Float): Boolean {
        val p = toLocal(x, y)
        val reach = max(slop, width / 2f + slop / 2f)
        if (type.boxed) {
            val b = bounds()
            return p[0] >= b.l - slop && p[0] <= b.r + slop && p[1] >= b.t - slop && p[1] <= b.b + slop
        }
        if (points.size < 4) return hypot(p[0] - points[0], p[1] - points[1]) <= reach
        var i = 0
        while (i + 3 < points.size) {
            if (Geometry.segmentDistance(p[0], p[1], points[i], points[i + 1], points[i + 2], points[i + 3]) <= reach) return true
            i += 2
        }
        return false
    }

    fun moved(dx: Float, dy: Float): Shape =
        copy(points = FloatArray(points.size) { points[it] + if (it % 2 == 0) dx else dy })

    /** Line and arrows: puts end 0 or 1 at (x, y). */
    fun withEnd(end: Int, x: Float, y: Float): Shape {
        val p = points.copyOf()
        p[end * 2] = x
        p[end * 2 + 1] = y
        return copy(points = p)
    }

    /** Resizes around the middle so that a corner follows (x, y). Text keeps its proportions. */
    fun resizedTo(x: Float, y: Float, minHalf: Float): Shape {
        val b = bounds()
        val p = toLocal(x, y)
        val halfW = max(b.w / 2f, 1e-5f)
        val halfH = max(b.h / 2f, 1e-5f)
        var fx = max(abs(p[0] - b.cx), minHalf) / halfW
        var fy = max(abs(p[1] - b.cy), minHalf) / halfH
        if (type == ShapeType.TEXT) {
            val f = max(min(fx, fy), hypot(p[0] - b.cx, p[1] - b.cy) / hypot(halfW, halfH))
            fx = f
            fy = f
        }
        // a perfectly straight pen stroke has no height (or width) to scale
        if (b.w < 1e-4f) fx = 1f
        if (b.h < 1e-4f) fy = 1f
        return copy(points = FloatArray(points.size) {
            if (it % 2 == 0) b.cx + (points[it] - b.cx) * fx else b.cy + (points[it] - b.cy) * fy
        })
    }

    /** Turns the shape so that its rotate knob (above the middle) points at (x, y). Snaps to 45 degree steps. */
    fun rotatedTo(x: Float, y: Float): Shape {
        val b = bounds()
        var a = Math.toDegrees(atan2(y - b.cy, x - b.cx).toDouble()).toFloat() + 90f
        a = ((a % 360f) + 360f) % 360f
        val step = Math.round(a / 45f) * 45f
        if (abs(a - step) < 4f) a = step % 360f
        return copy(angle = a)
    }

    /** True when the shape is too small to be something the user meant to draw. */
    fun tooSmall(min: Float): Boolean {
        if (type.freehand || type == ShapeType.TEXT) return false
        val b = bounds()
        return if (type.straight) hypot(b.w, b.h) < min else b.w < min || b.h < min
    }
}
