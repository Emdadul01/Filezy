package com.filezy.app

/** A small grayscale picture (0..255 per pixel, row by row) used for perceptual hashing. */
class Luma(val width: Int, val height: Int, val pixels: IntArray)

/**
 * "Difference hash" (dHash): the picture is reduced to a 9x8 grid of average brightness values and one bit is
 * written for every pair of neighbouring cells (is the left cell darker than the right one?). That gives 64 bits.
 * Resized, re-compressed or slightly brightened copies of a photo end up with almost the same bits, so the number
 * of different bits (the Hamming distance) tells how similar two pictures look.
 */
object PerceptualHash {
    private const val GRID_W = 9
    private const val GRID_H = 8

    /** Pictures whose brightness hardly changes (blank / one-colour) all look alike to dHash, so they are skipped. */
    private const val FLAT_DEVIATION = 3.0

    class Result(val hash: Long, val flat: Boolean)

    fun dHash(img: Luma): Result? {
        val w = img.width
        val h = img.height
        if (w < GRID_W || h < GRID_H || img.pixels.size < w * h) return null
        val cells = DoubleArray(GRID_W * GRID_H)
        for (cy in 0 until GRID_H) {
            val y0 = cy * h / GRID_H
            val y1 = maxOf(y0 + 1, (cy + 1) * h / GRID_H)
            for (cx in 0 until GRID_W) {
                val x0 = cx * w / GRID_W
                val x1 = maxOf(x0 + 1, (cx + 1) * w / GRID_W)
                var sum = 0L
                for (y in y0 until y1) {
                    val row = y * w
                    for (x in x0 until x1) sum += img.pixels[row + x]
                }
                cells[cy * GRID_W + cx] = sum.toDouble() / ((y1 - y0) * (x1 - x0))
            }
        }
        var hash = 0L
        var bit = 0
        for (cy in 0 until GRID_H) {
            for (cx in 0 until GRID_W - 1) {
                if (cells[cy * GRID_W + cx] < cells[cy * GRID_W + cx + 1]) hash = hash or (1L shl bit)
                bit++
            }
        }
        var mean = 0.0
        for (c in cells) mean += c
        mean /= cells.size
        var variance = 0.0
        for (c in cells) variance += (c - mean) * (c - mean)
        val deviation = Math.sqrt(variance / cells.size)
        return Result(hash, deviation < FLAT_DEVIATION)
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
}

/** Groups pictures whose hashes are close to each other. */
object SimilarClusterer {

    /**
     * [hashes] and [aspects] (width / height) are parallel arrays. Every cluster starts with a "seed" (the earliest
     * picture that is not in a cluster yet) and takes all later pictures that are within [maxDistance] bits of the
     * seed and have about the same shape. Comparing with the seed only (not with every member) stops long chains of
     * "A looks like B, B looks like C" from gluing unrelated pictures together.
     * Returns clusters of at least two indexes; the seed comes first.
     */
    fun cluster(hashes: LongArray, aspects: FloatArray, maxDistance: Int, job: Job): List<IntArray> {
        val n = hashes.size
        val assigned = BooleanArray(n)
        val out = ArrayList<IntArray>()
        for (i in 0 until n) {
            if (assigned[i]) continue
            if ((i and 31) == 0) {
                job.check()
                job.report("", i.toLong(), n.toLong())
            }
            var members: ArrayList<Int>? = null
            val hi = hashes[i]
            val ai = aspects[i]
            for (j in i + 1 until n) {
                if (assigned[j]) continue
                if (java.lang.Long.bitCount(hi xor hashes[j]) > maxDistance) continue
                val ratio = ai / aspects[j]
                if (ratio < 0.9f || ratio > 1.11f) continue
                val list = members ?: ArrayList<Int>().also {
                    it.add(i)
                    members = it
                }
                list.add(j)
                assigned[j] = true
            }
            val done = members
            if (done != null) {
                assigned[i] = true
                out.add(done.toIntArray())
            }
        }
        return out
    }
}
