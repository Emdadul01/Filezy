package com.filezy.app.photo

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Adjust sliders. [min] is -100 for two-way sliders and 0 for one-way ones; 0 always means "no change". */
enum class Adjust(val min: Int) {
    BRIGHTNESS(-100), CONTRAST(-100), SATURATION(-100), EXPOSURE(-100), HIGHLIGHTS(-100), SHADOWS(-100),
    WARMTH(-100), TINT(-100), SHARPEN(0), FADE(0), VIGNETTE(0)
}

/**
 * Ready made looks. [m] is a colour matrix of 3 rows (red, green, blue), each: from red, from green, from blue, offset
 * (offset in 0..255 units).
 */
enum class Filter(val m: FloatArray) {
    NONE(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f)),
    VIVID(floatArrayOf(1.40f, -0.26f, -0.03f, -6f, -0.09f, 1.23f, -0.03f, -6f, -0.09f, -0.26f, 1.46f, -6f)),
    CHROME(floatArrayOf(1.25f, -0.06f, -0.06f, -8f, -0.04f, 1.18f, -0.04f, -8f, -0.04f, -0.10f, 1.20f, -2f)),
    WARM(floatArrayOf(1.12f, 0.02f, 0f, 8f, 0f, 1.03f, 0f, 2f, 0f, 0f, 0.86f, -4f)),
    COOL(floatArrayOf(0.88f, 0f, 0f, -4f, 0f, 1.01f, 0.01f, 0f, 0f, 0.03f, 1.14f, 8f)),
    MONO(floatArrayOf(0.299f, 0.587f, 0.114f, 0f, 0.299f, 0.587f, 0.114f, 0f, 0.299f, 0.587f, 0.114f, 0f)),
    NOIR(floatArrayOf(0.449f, 0.881f, 0.171f, -64f, 0.449f, 0.881f, 0.171f, -64f, 0.449f, 0.881f, 0.171f, -64f)),
    SEPIA(floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0.272f, 0.534f, 0.131f, 0f)),
    VINTAGE(floatArrayOf(0.90f, 0.14f, 0.02f, 14f, 0.05f, 0.86f, 0.04f, 10f, 0.04f, 0.10f, 0.68f, 18f)),
    FADED(floatArrayOf(0.82f, 0.05f, 0.01f, 30f, 0.02f, 0.83f, 0.02f, 30f, 0.02f, 0.05f, 0.80f, 36f)),
    DRAMA(floatArrayOf(1.38f, 0.02f, -0.05f, -44f, -0.03f, 1.34f, -0.01f, -42f, -0.06f, 0f, 1.36f, -38f)),
    TEAL_ORANGE(floatArrayOf(1.22f, -0.04f, -0.08f, 0f, -0.04f, 1.04f, 0.02f, 0f, -0.10f, 0.12f, 0.98f, 10f)),
    INVERT(floatArrayOf(-1f, 0f, 0f, 255f, 0f, -1f, 0f, 255f, 0f, 0f, -1f, 255f))
}

/** Everything the Adjust and Filters tools can do to the colours. */
class ColorParams(
    private val values: IntArray = IntArray(Adjust.values().size),
    val filter: Filter = Filter.NONE,
    val strength: Int = 100
) {
    operator fun get(a: Adjust): Int = values[a.ordinal]

    fun with(a: Adjust, v: Int) = ColorParams(values.copyOf().also { it[a.ordinal] = v.coerceIn(a.min, 100) }, filter, strength)

    fun with(f: Filter, s: Int = strength) = ColorParams(values.copyOf(), f, s.coerceIn(0, 100))

    val isIdentity: Boolean get() = values.all { it == 0 } && (filter == Filter.NONE || strength == 0)
}

/** Plain pixel math on ARGB ints; no Android classes. */
object ColorEngine {

    /** One lookup table per channel for the sliders that treat every channel on its own. */
    private fun tables(p: ColorParams): Array<IntArray> {
        val exposure = 2f.pow(p[Adjust.EXPOSURE] / 100f)
        val brightness = p[Adjust.BRIGHTNESS] / 100f * 0.35f
        val c = p[Adjust.CONTRAST] / 100f
        val contrast = if (c >= 0f) 1f + c else 1f + c * 0.6f
        val shadows = p[Adjust.SHADOWS] / 100f
        val highlights = p[Adjust.HIGHLIGHTS] / 100f
        val warmth = p[Adjust.WARMTH] / 100f * 0.12f
        val tint = p[Adjust.TINT] / 100f * 0.10f
        val shift = floatArrayOf(warmth + tint / 2f, -tint, -warmth + tint / 2f)
        return Array(3) { ch ->
            IntArray(256) { i ->
                var v = i / 255f * exposure + brightness
                v = (v - 0.5f) * contrast + 0.5f
                v = v.coerceIn(0f, 1f)
                // shadows work on the dark half, highlights on the bright half; black and white stay put
                val low = max(0f, 1f - v * 2f)
                val high = max(0f, v * 2f - 1f)
                v += shadows * 0.9f * v * (1f - v) * (0.35f + low) + highlights * 0.9f * v * (1f - v) * (0.35f + high)
                v += shift[ch] * (0.5f + 2f * v.coerceIn(0f, 1f) * (1f - v.coerceIn(0f, 1f)))
                (v.coerceIn(0f, 1f) * 255f).roundToInt()
            }
        }
    }

    /**
     * Colour work (everything except sharpen) on rows of a [width] x [fullHeight] picture. [pixels] holds whole rows,
     * the first one being row [firstRow], so a big picture can be done in strips.
     */
    fun colors(
        pixels: IntArray, width: Int, firstRow: Int, fullHeight: Int, p: ColorParams,
        from: Int = 0, to: Int = pixels.size / width
    ) {
        val t = tables(p)
        val saturation = 1f + p[Adjust.SATURATION] / 100f
        val strength = if (p.filter == Filter.NONE) 0f else p.strength / 100f
        val m = p.filter.m
        val fade = p[Adjust.FADE] / 100f * 80f
        val vignette = p[Adjust.VIGNETTE] / 100f
        val cx = (width - 1) / 2f
        val cy = (fullHeight - 1) / 2f
        val corner = max(cx * cx + cy * cy, 1f)
        for (row in from until to) {
            val dy = firstRow + row - cy
            for (x in 0 until width) {
                val i = row * width + x
                val c = pixels[i]
                var r = t[0][c shr 16 and 255].toFloat()
                var g = t[1][c shr 8 and 255].toFloat()
                var b = t[2][c and 255].toFloat()
                if (saturation != 1f) {
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    r = (l + (r - l) * saturation).coerceIn(0f, 255f)
                    g = (l + (g - l) * saturation).coerceIn(0f, 255f)
                    b = (l + (b - l) * saturation).coerceIn(0f, 255f)
                }
                if (strength > 0f) {
                    val fr = (m[0] * r + m[1] * g + m[2] * b + m[3]).coerceIn(0f, 255f)
                    val fg = (m[4] * r + m[5] * g + m[6] * b + m[7]).coerceIn(0f, 255f)
                    val fb = (m[8] * r + m[9] * g + m[10] * b + m[11]).coerceIn(0f, 255f)
                    r += (fr - r) * strength
                    g += (fg - g) * strength
                    b += (fb - b) * strength
                }
                if (fade > 0f) {
                    r = fade + r * (255f - fade) / 255f
                    g = fade + g * (255f - fade) / 255f
                    b = fade + b * (255f - fade) / 255f
                }
                if (vignette > 0f) {
                    val dx = x - cx
                    val d = (dx * dx + dy * dy) / corner
                    val k = 1f - vignette * 0.85f * min(1f, d * d * 0.6f + d * 0.4f)
                    r *= k
                    g *= k
                    b *= k
                }
                pixels[i] = (c and -0x1000000) or (r.roundToInt() shl 16) or (g.roundToInt() shl 8) or b.roundToInt()
            }
        }
    }

    /** How far sharpen looks, so that it feels about the same on the preview and on the full picture. */
    fun sharpenRadius(longSide: Int): Int = max(1, longSide / 1600)

    /**
     * Sharpens rows [from] until [to] of [src] into [dst] (dst starts at row [dstFirst]). Rows up to [radius] away are
     * read, so a strip needs that many extra rows above and below (except at the edge of the picture).
     */
    fun sharpen(
        src: IntArray, dst: IntArray, width: Int, height: Int, from: Int, to: Int, radius: Int, amount: Int,
        dstFirst: Int = from
    ) {
        val k = amount / 100f * 2f
        for (y in from until to) {
            val up = max(0, y - radius) * width
            val down = min(height - 1, y + radius) * width
            val row = y * width
            for (x in 0 until width) {
                val c = src[row + x]
                val a = src[row + max(0, x - radius)]
                val b = src[row + min(width - 1, x + radius)]
                val d = src[up + x]
                val e = src[down + x]
                var out = c and -0x1000000
                var shift = 16
                while (shift >= 0) {
                    val v = c shr shift and 255
                    val around = ((a shr shift and 255) + (b shr shift and 255) + (d shr shift and 255) + (e shr shift and 255)) / 4f
                    out = out or ((v + (v - around) * k).roundToInt().coerceIn(0, 255) shl shift)
                    shift -= 8
                }
                dst[(y - dstFirst) * width + x] = out
            }
        }
    }
}
