package com.filezy.app.photo

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A rectangle without Android classes, so the editor math stays plain Kotlin. */
data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w: Float get() = r - l
    val h: Float get() = b - t
    val cx: Float get() = (l + r) / 2f
    val cy: Float get() = (t + b) / 2f
    fun contains(x: Float, y: Float): Boolean = x in l..r && y in t..b
}

/** Which part of the crop frame is being dragged. */
enum class CropHandle(val dx: Int, val dy: Int) {
    LEFT_TOP(-1, -1), TOP(0, -1), RIGHT_TOP(1, -1), RIGHT(1, 0),
    RIGHT_BOTTOM(1, 1), BOTTOM(0, 1), LEFT_BOTTOM(-1, 1), LEFT(-1, 0), MOVE(0, 0)
}

object Geometry {

    /** Bounding box of [x0, y0, x1, y1, ...]. */
    fun bounds(p: FloatArray): Box {
        var l = p[0]
        var t = p[1]
        var r = p[0]
        var b = p[1]
        var i = 2
        while (i + 1 < p.size) {
            l = min(l, p[i])
            r = max(r, p[i])
            t = min(t, p[i + 1])
            b = max(b, p[i + 1])
            i += 2
        }
        return Box(l, t, r, b)
    }

    /** Rotates (x, y) around (cx, cy) by [degrees], clockwise on screen. Returns [x, y]. */
    fun rotate(x: Float, y: Float, cx: Float, cy: Float, degrees: Float): FloatArray {
        val a = Math.toRadians(degrees.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val dx = x - cx
        val dy = y - cy
        return floatArrayOf(cx + dx * c - dy * s, cy + dx * s + dy * c)
    }

    /**
     * After a w x h image is turned by [degrees], the largest upright rectangle with the same shape that has no empty
     * corners is (w * s, h * s). Returns s.
     */
    fun straightenScale(w: Float, h: Float, degrees: Float): Float {
        val a = Math.toRadians(abs(degrees).toDouble())
        val c = cos(a)
        val s = sin(a)
        return min(w / (w * c + h * s), h / (w * s + h * c)).toFloat()
    }

    /** True when the four corners [TL, TR, BR, BL] still make a convex shape in the same winding order. */
    fun isConvex(q: FloatArray, minCross: Float = 1e-4f): Boolean {
        for (i in 0 until 4) {
            val ax = q[i * 2]
            val ay = q[i * 2 + 1]
            val bx = q[(i + 1) % 4 * 2]
            val by = q[(i + 1) % 4 * 2 + 1]
            val cx = q[(i + 2) % 4 * 2]
            val cy = q[(i + 2) % 4 * 2 + 1]
            val cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
            if (cross <= minCross) return false
        }
        return true
    }

    /**
     * Corners [TL, TR, BR, BL] of a w x h picture after "free edit": stretched by (sx, sy) times [scale], turned by
     * [degrees] around its centre, then moved by (moveX, moveY).
     */
    fun freeQuad(w: Float, h: Float, moveX: Float, moveY: Float, scale: Float, degrees: Float, sx: Float, sy: Float): FloatArray {
        val cx = w / 2f + moveX
        val cy = h / 2f + moveY
        val hw = w * scale * sx / 2f
        val hh = h * scale * sy / 2f
        val out = FloatArray(8)
        val corners = floatArrayOf(-hw, -hh, hw, -hh, hw, hh, -hw, hh)
        for (i in 0 until 4) {
            val p = rotate(cx + corners[i * 2], cy + corners[i * 2 + 1], cx, cy, degrees)
            out[i * 2] = p[0]
            out[i * 2 + 1] = p[1]
        }
        return out
    }

    /**
     * Free edit: a dot of the turned rectangle (centre cx, cy, half size halfW x halfH) was dragged to (px, py). The
     * opposite corner or side stays where it is. [handle] says which dot. Returns [cx, cy, halfW, halfH].
     */
    fun resizeTurned(
        cx: Float, cy: Float, halfW: Float, halfH: Float, degrees: Float, handle: CropHandle, px: Float, py: Float,
        minHalfW: Float, maxHalfW: Float, minHalfH: Float, maxHalfH: Float
    ): FloatArray {
        val local = rotate(px, py, cx, cy, -degrees)
        var newW = halfW
        var newH = halfH
        var shiftX = 0f
        var shiftY = 0f
        if (handle.dx != 0) {
            val anchor = -handle.dx * halfW
            newW = ((local[0] - cx - anchor) * handle.dx / 2f).coerceIn(minHalfW, maxHalfW)
            shiftX = anchor + handle.dx * newW
        }
        if (handle.dy != 0) {
            val anchor = -handle.dy * halfH
            newH = ((local[1] - cy - anchor) * handle.dy / 2f).coerceIn(minHalfH, maxHalfH)
            shiftY = anchor + handle.dy * newH
        }
        val centre = rotate(cx + shiftX, cy + shiftY, cx, cy, degrees)
        return floatArrayOf(centre[0], centre[1], newW, newH)
    }

    /** Distance from (px, py) to the segment a-b. */
    fun segmentDistance(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len = dx * dx + dy * dy
        val t = if (len <= 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / len).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** The biggest crop of the given shape (width / height) in the middle of a w x h picture. */
    fun centredCrop(w: Float, h: Float, ratio: Float): Box {
        var cw = w
        var ch = w / ratio
        if (ch > h) {
            ch = h
            cw = h * ratio
        }
        return Box((w - cw) / 2f, (h - ch) / 2f, (w + cw) / 2f, (h + ch) / 2f)
    }

    /**
     * New crop frame after dragging [handle] to (x, y). For [CropHandle.MOVE], x and y are the movement instead.
     * [ratio] (width / height) keeps the shape; 0 = free. The frame never leaves the w x h picture.
     */
    fun dragCrop(box: Box, handle: CropHandle, x: Float, y: Float, w: Float, h: Float, ratio: Float, minSize: Float): Box {
        if (handle == CropHandle.MOVE) {
            val dx = x.coerceIn(-box.l, max(-box.l, w - box.r))
            val dy = y.coerceIn(-box.t, max(-box.t, h - box.b))
            return Box(box.l + dx, box.t + dy, box.r + dx, box.b + dy)
        }
        val minW = min(minSize, w)
        val minH = min(minSize, h)
        if (ratio <= 0f) {
            var l = box.l
            var t = box.t
            var r = box.r
            var b = box.b
            if (handle.dx < 0) l = x.coerceIn(0f, max(0f, r - minW))
            if (handle.dx > 0) r = x.coerceIn(min(w, l + minW), w)
            if (handle.dy < 0) t = y.coerceIn(0f, max(0f, b - minH))
            if (handle.dy > 0) b = y.coerceIn(min(h, t + minH), h)
            return Box(l, t, r, b)
        }
        // Fixed shape: the opposite corner (or the middle of the opposite side) stays where it is.
        val ax = when {
            handle.dx < 0 -> box.r
            handle.dx > 0 -> box.l
            else -> box.cx
        }
        val ay = when {
            handle.dy < 0 -> box.b
            handle.dy > 0 -> box.t
            else -> box.cy
        }
        val wantW = if (handle.dx != 0) (x - ax) * handle.dx else (y - ay) * handle.dy * ratio
        val wantH = if (handle.dy != 0) (y - ay) * handle.dy else wantW / ratio
        var nw = max(wantW, wantH * ratio)
        val maxW = when {
            handle.dx < 0 -> ax
            handle.dx > 0 -> w - ax
            else -> 2f * min(ax, w - ax)
        }
        val maxH = when {
            handle.dy < 0 -> ay
            handle.dy > 0 -> h - ay
            else -> 2f * min(ay, h - ay)
        }
        val limit = min(maxW, maxH * ratio)
        val floor = min(max(minW, minH * ratio), limit)
        nw = nw.coerceIn(floor, limit)
        val nh = nw / ratio
        val l = when {
            handle.dx < 0 -> ax - nw
            handle.dx > 0 -> ax
            else -> ax - nw / 2f
        }
        val t = when {
            handle.dy < 0 -> ay - nh
            handle.dy > 0 -> ay
            else -> ay - nh / 2f
        }
        return Box(l, t, l + nw, t + nh)
    }
}
