package com.filezy.app

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

class DupFile(val file: File, val size: Long, val modified: Long, val category: Int)

/**
 * Files that belong together. [similar] = false: the files are byte-for-byte identical.
 * [similar] = true: photos that look alike (different size / quality / format) but are not identical.
 * The first file of a group is the one the app suggests to keep.
 */
class DupGroup(val similar: Boolean, val files: List<DupFile>) {
    /** Bytes that are freed when only the first (suggested) file is kept. */
    val reclaimable: Long
        get() {
            if (files.isEmpty()) return 0L
            return if (similar) files.sumOf { it.size } - files[0].size else files[0].size * (files.size - 1)
        }
}

class DupOptions(
    val photos: Boolean,
    val text: Boolean,
    val pdf: Boolean,
    val apk: Boolean,
    /** Also look for photos that only look alike. Needs a luma provider (see [DupScanner.scan]). */
    val similarPhotos: Boolean,
    /** Largest number of different dHash bits (of 64) for two photos to count as "similar". */
    val maxDistance: Int
)

class DupResult(val groups: List<DupGroup>, val scanned: Int)

/**
 * Finds duplicates in three steps, each one cheaper than reading everything:
 *  1. files with a unique size cannot have a twin;
 *  2. files of the same size are compared by a hash of their first and last 64 KB;
 *  3. only the survivors are hashed completely (SHA-256).
 * Photos can then be compared by their perceptual hash to find look-alikes.
 */
object DupScanner {
    const val PHOTO = 0
    const val TEXT = 1
    const val PDF = 2
    const val APK = 3

    private const val CHUNK = 64 * 1024
    private const val BIG_BUF = 256 * 1024

    /** Pictures smaller than this (in either direction) are icons / stickers, not photos. */
    const val MIN_PHOTO_SIDE = 64

    private val photoExt = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")
    private val textExt = setOf(
        "txt", "text", "log", "md", "markdown", "csv", "tsv", "json", "xml", "html", "htm",
        "ini", "cfg", "conf", "yml", "yaml", "srt", "vtt", "lrc", "tex", "rtf"
    )

    private val HEX = "0123456789abcdef".toCharArray()

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) {
            val v = x.toInt()
            sb.append(HEX[(v shr 4) and 15])
            sb.append(HEX[v and 15])
        }
        return sb.toString()
    }

    private fun categoryOf(name: String, o: DupOptions): Int {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            o.photos && ext in photoExt -> PHOTO
            o.text && ext in textExt -> TEXT
            o.pdf && ext == "pdf" -> PDF
            o.apk && ext == "apk" -> APK
            else -> -1
        }
    }

    private fun collect(dir: File, o: DupOptions, job: Job, out: ArrayList<DupFile>) {
        job.check()
        val kids = dir.listFiles() ?: return
        job.report(dir.absolutePath, 0, 0)
        for (k in kids) {
            if (FileOps.isLink(k)) continue
            if (k.isDirectory) {
                if (k.name.startsWith(".")) continue
                val p = k.absolutePath.replace('\\', '/')
                if (p.endsWith("/Android/data") || p.endsWith("/Android/obb")) continue
                collect(k, o, job, out)
            } else {
                val cat = categoryOf(k.name, o)
                if (cat < 0) continue
                val len = k.length()
                if (len <= 0L) continue
                out.add(DupFile(k, len, k.lastModified(), cat))
            }
        }
    }

    private fun feed(raf: RandomAccessFile, from: Long, len: Long, buf: ByteArray, md: MessageDigest, job: Job) {
        raf.seek(from)
        var left = len
        while (left > 0) {
            job.check()
            val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n < 0) break
            md.update(buf, 0, n)
            left -= n
        }
    }

    /** Hash of the first and last 64 KB (the whole file when it is at most 128 KB). Null if unreadable. */
    private fun partialHash(f: DupFile, job: Job, cache: HashCache?): String? {
        cache?.get('Q', f)?.let { return it }
        val md = MessageDigest.getInstance("SHA-256")
        try {
            RandomAccessFile(f.file, "r").use { raf ->
                val buf = ByteArray(CHUNK)
                if (f.size <= 2L * CHUNK) {
                    feed(raf, 0, f.size, buf, md, job)
                } else {
                    feed(raf, 0, CHUNK.toLong(), buf, md, job)
                    feed(raf, f.size - CHUNK, CHUNK.toLong(), buf, md, job)
                }
            }
        } catch (e: IOException) {
            return null
        }
        val h = hex(md.digest())
        cache?.put('Q', f, h)
        return h
    }

    private class Progress(var done: Long, val total: Long)

    private fun fullHash(f: DupFile, job: Job, cache: HashCache?, p: Progress): String? {
        cache?.get('F', f)?.let {
            p.done += f.size
            return it
        }
        val md = MessageDigest.getInstance("SHA-256")
        try {
            RandomAccessFile(f.file, "r").use { raf ->
                val buf = ByteArray(BIG_BUF)
                var left = f.size
                while (left > 0) {
                    job.check()
                    val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) break
                    md.update(buf, 0, n)
                    left -= n
                    p.done += n
                    job.report(f.file.name, p.done, p.total)
                }
            }
        } catch (e: IOException) {
            return null
        }
        val h = hex(md.digest())
        cache?.put('F', f, h)
        return h
    }

    /** Groups of identical files (two or more files each). */
    fun exactGroups(files: List<DupFile>, job: Job, cache: HashCache?): List<List<DupFile>> {
        val bySize = HashMap<Long, ArrayList<DupFile>>()
        for (f in files) bySize.getOrPut(f.size) { ArrayList() }.add(f)
        val sameSize = bySize.values.filter { it.size > 1 }

        // step 2: cheap partial hash
        val total = sameSize.sumOf { it.size }
        var seen = 0
        val needFull = ArrayList<List<DupFile>>()
        val result = ArrayList<List<DupFile>>()
        for (g in sameSize) {
            val byPartial = HashMap<String, ArrayList<DupFile>>()
            for (f in g) {
                job.check()
                job.report(f.file.name, seen.toLong(), total.toLong())
                seen++
                val h = partialHash(f, job, cache) ?: continue
                byPartial.getOrPut(h) { ArrayList() }.add(f)
            }
            for (pg in byPartial.values) {
                if (pg.size < 2) continue
                // small files were read completely already, the partial hash is the full hash
                if (pg[0].size <= 2L * CHUNK) result.add(pg) else needFull.add(pg)
            }
        }

        // step 3: full hash, only where it is still needed
        val prog = Progress(0L, needFull.sumOf { g -> g.sumOf { it.size } })
        for (pg in needFull) {
            val byFull = HashMap<String, ArrayList<DupFile>>()
            for (f in pg) {
                job.check()
                val h = fullHash(f, job, cache, prog) ?: continue
                byFull.getOrPut(h) { ArrayList() }.add(f)
            }
            for (fg in byFull.values) if (fg.size > 1) result.add(fg)
        }
        return result
    }

    private fun parseCached(s: String): Triple<Long, Float, Boolean>? {
        val parts = s.split(':')
        if (parts.size != 3) return null
        return try {
            Triple(java.lang.Long.parseUnsignedLong(parts[0], 16), parts[1].toFloat(), parts[2] == "1")
        } catch (e: NumberFormatException) {
            null
        }
    }

    private fun hashOf(file: File, luma: (File) -> Luma?): Triple<Long, Float, Boolean>? {
        var found: Luma? = null
        try {
            found = luma(file)
        } catch (e: Throwable) {
            return null
        }
        val img = found ?: return null
        val res = PerceptualHash.dHash(img) ?: return null
        return Triple(res.hash, img.width.toFloat() / img.height, res.flat)
    }

    /**
     * [luma] returns a small grayscale version of a photo (or null when it cannot be read / is too small).
     * Null when [DupOptions.similarPhotos] is off.
     */
    fun scan(
        root: File,
        o: DupOptions,
        job: Job,
        cache: HashCache?,
        luma: ((File) -> Luma?)?
    ): DupResult {
        val all = ArrayList<DupFile>()
        collect(root, o, job, all)

        val exact = exactGroups(all, job, cache)
        val exactSorted = exact.map { g -> g.sortedWith(compareBy<DupFile> { it.modified }.thenBy { it.file.path.length }.thenBy { it.file.path }) }

        val groups = ArrayList<DupGroup>()
        val consumed = HashSet<Int>()
        if (o.photos && o.similarPhotos && luma != null) {
            groups.addAll(similarPhotos(all, exactSorted, o.maxDistance, job, cache, luma, consumed))
        }
        exactSorted.forEachIndexed { i, g -> if (i !in consumed) groups.add(DupGroup(false, g)) }
        groups.sortByDescending { it.reclaimable }
        return DupResult(groups, all.size)
    }

    private fun similarPhotos(
        all: List<DupFile>,
        exact: List<List<DupFile>>,
        maxDistance: Int,
        job: Job,
        cache: HashCache?,
        luma: (File) -> Luma?,
        consumed: MutableSet<Int>
    ): List<DupGroup> {
        // one representative per set of identical photos
        val groupOf = HashMap<String, Int>()
        exact.forEachIndexed { i, g -> for (f in g) groupOf[f.file.path] = i }
        class Rep(val file: DupFile, val exactIndex: Int)
        val reps = ArrayList<Rep>()
        val repSeen = HashSet<Int>()
        for (f in all) {
            if (f.category != PHOTO) continue
            val gi = groupOf[f.file.path]
            if (gi == null) {
                reps.add(Rep(f, -1))
            } else if (repSeen.add(gi)) {
                val first = exact[gi].firstOrNull { it.category == PHOTO } ?: continue
                reps.add(Rep(first, gi))
            }
        }
        reps.sortByDescending { it.file.size }

        // photos that are not in the cache are decoded and hashed on a few threads
        val cachedValue = arrayOfNulls<Triple<Long, Float, Boolean>>(reps.size)
        val known = BooleanArray(reps.size)
        for ((n, r) in reps.withIndex()) {
            val text = cache?.get('H', r.file) ?: continue
            if (text == "-") {
                known[n] = true
            } else {
                val parsed = parseCached(text)
                if (parsed != null) {
                    cachedValue[n] = parsed
                    known[n] = true
                }
            }
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val pool = Executors.newFixedThreadPool(threads)
        val hashes = ArrayList<Long>()
        val aspects = ArrayList<Float>()
        val kept = ArrayList<Rep>()
        try {
            val futures = arrayOfNulls<Future<Triple<Long, Float, Boolean>?>>(reps.size)
            for ((n, r) in reps.withIndex()) {
                if (known[n]) continue
                val file = r.file.file
                futures[n] = pool.submit(Callable<Triple<Long, Float, Boolean>?> { hashOf(file, luma) })
            }
            for ((n, r) in reps.withIndex()) {
                job.check()
                job.report(r.file.file.name, n.toLong(), reps.size.toLong())
                var hashed: Triple<Long, Float, Boolean>?
                val pending = futures[n]
                if (pending == null) {
                    hashed = cachedValue[n]
                } else {
                    hashed = try {
                        pending.get()
                    } catch (e: ExecutionException) {
                        null
                    }
                    cache?.put(
                        'H', r.file,
                        if (hashed == null) "-"
                        else java.lang.Long.toHexString(hashed.first) + ":" + hashed.second + ":" + (if (hashed.third) "1" else "0")
                    )
                }
                if (hashed == null || hashed.third) continue
                hashes.add(hashed.first)
                aspects.add(hashed.second)
                kept.add(r)
            }
        } finally {
            pool.shutdownNow()
        }

        val clusters = SimilarClusterer.cluster(hashes.toLongArray(), aspects.toFloatArray(), maxDistance, job)
        val out = ArrayList<DupGroup>()
        for (c in clusters) {
            val files = ArrayList<DupFile>()
            for (idx in c) {
                val r = kept[idx]
                if (r.exactIndex >= 0) {
                    consumed.add(r.exactIndex)
                    files.addAll(exact[r.exactIndex])
                } else {
                    files.add(r.file)
                }
            }
            files.sortWith(compareByDescending<DupFile> { it.size }.thenBy { it.modified }.thenBy { it.file.path })
            out.add(DupGroup(true, files))
        }
        return out
    }
}
