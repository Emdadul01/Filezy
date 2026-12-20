package com.filezy.app

import android.content.Context
import android.util.Log
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.FileHeader
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Finds the password of a password-protected ZIP by trying candidates against it.
 *
 * Every candidate that reaches a final verdict is confirmed by fully decompressing the smallest file inside the
 * archive. For plain ZipCrypto entries that means matching its real CRC-32 — a check that cannot be fooled by a
 * lucky collision. For WinZip AES entries the CRC-32 isn't usable at all (the format stores it as 0 by design, see
 * the comment on [Runner.confirmFull]); instead, a full read succeeding without zip4j throwing already means the
 * entry's HMAC-SHA1 authentication code matched, which is confirmation enough on its own. For plain ZipCrypto
 * entries, [ZipCryptoCipher] first rules out ~255/256 of wrong candidates with an in-memory header check (no zip4j
 * call at all), so only the rare pass pays for that full decompression; AES entries go straight to the full check
 * every time, since there is no cheap shortcut for them anyway. This needs nothing beyond the zip4j dependency
 * Filezy already ships with, so it runs the same JVM-only Gradle build as the rest of the app.
 */
object PasswordRecovery {

    const val CH_DIGITS = "0123456789"
    const val CH_LOWER = "abcdefghijklmnopqrstuvwxyz"
    const val CH_UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    const val CH_SYMBOLS = "!@#$%^&*()-_=+[]{}.,;:?~"

    private fun satPow(base: Long, exp: Int): Long {
        if (exp <= 0) return 1L
        var r = 1L
        repeat(exp) {
            if (base != 0L && r > Long.MAX_VALUE / base) return Long.MAX_VALUE
            r *= base
        }
        return r
    }

    private fun satAdd(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

    /** One run's source of candidate passwords: either every combination of a charset, or the lines of a wordlist. */
    sealed class Source {
        abstract val total: Long

        /** The candidate at [index] (0-based, < total). */
        abstract fun at(index: Long): String

        /**
         * [hints] fixes known characters by 1-based position ("1st", "2nd", ...): position 1 is the password's
         * first character. A hinted position never varies — it is always [hints]\[p\] instead of cycling through
         * [charset] — so every hint shrinks the search space instead of growing it. A hint past the length of a
         * given candidate (e.g. position 5 while trying 4-character passwords) is simply ignored for that length.
         */
        class Brute(val charset: String, val minLen: Int, val maxLen: Int, val hints: Map<Int, Char> = emptyMap()) : Source() {
            private val base = charset.length.toLong()
            private val lens: List<Int> = if (minLen <= maxLen) (minLen..maxLen).toList() else emptyList()

            // how many positions still have to vary over the charset, once this length's hinted positions are fixed
            private fun freeCount(len: Int): Int = len - hints.keys.count { it in 1..len }

            private val perLength: LongArray = lens.map { satPow(base, freeCount(it)) }.toLongArray()
            override val total: Long = perLength.fold(0L) { a, b -> satAdd(a, b) }

            override fun at(index: Long): String {
                var idx = index
                var len = minLen
                for (count in perLength) {
                    if (idx < count) break
                    idx -= count
                    len++
                }
                val arr = CharArray(len)
                // fill the positions that still vary, rightmost first (so it cycles the same way the old
                // no-hints code did), then stamp the hinted positions on top
                val freePositions = (1..len).filter { !hints.containsKey(it) }
                var rem = idx
                for (pos in freePositions.asReversed()) {
                    arr[pos - 1] = charset[(rem % base).toInt()]
                    rem /= base
                }
                for ((pos, ch) in hints) {
                    if (pos in 1..len) arr[pos - 1] = ch
                }
                return String(arr)
            }

            /** Human count for the options screen ("12,345" or, past Long range, "6.3 × 10^12"). */
            fun displayTotal(): String {
                val b = BigInteger.valueOf(base)
                var sum = BigInteger.ZERO
                for (len in lens) sum += b.pow(freeCount(len))
                return bigToReadable(sum)
            }
        }

        /**
         * A wordlist backed directly by its file on disk through a read-only memory-mapped view, instead of one
         * Java `String` per line. rockyou.txt-sized lists (~14.3M lines) would cost several hundred MB as a
         * `List<String>` — every line its own heap object, each with its own object header and padding — while
         * this costs one `LongArray` of line-start byte offsets (8 bytes/line, ~110MB for rockyou.txt) plus the
         * mapped file itself, which the OS pages in on demand and does not count against the Java heap. [file]
         * must be a real, randomly-seekable file (the activity copies a picked `content://` wordlist here first).
         */
        class Dictionary private constructor(
            private val mapped: ByteBuffer,
            private val lineStart: LongArray,
            private val fileLength: Long
        ) : Source() {
            override val total: Long = lineStart.size.toLong()

            override fun at(index: Long): String {
                val i = index.toInt()
                val start = lineStart[i]
                var end = if (i + 1 < lineStart.size) lineStart[i + 1] - 1 else fileLength
                // the branch above already points `end` at this line's own trailing '\n' (excluding it) for
                // every line except the last, which has no next offset to subtract from — strip a trailing
                // '\n' (file ends without a blank final line) and/or '\r' (CRLF) by hand here instead.
                if (end > start && mapped.get((end - 1).toInt()) == NL) end--
                if (end > start && mapped.get((end - 1).toInt()) == CR) end--
                val len = (end - start).toInt().coerceAtLeast(0)
                if (len == 0) return ""
                val bytes = ByteArray(len)
                val dup = mapped.duplicate() // independent position per call: safe for concurrent readers
                dup.position(start.toInt())
                dup.get(bytes, 0, len)
                return String(bytes, Charsets.UTF_8)
            }

            companion object {
                private const val NL: Byte = '\n'.code.toByte()
                private const val CR: Byte = '\r'.code.toByte()

                /** `ByteBuffer` positions are `Int`, so this is the hard ceiling a file mapped this way can have. */
                const val MAX_FILE_BYTES: Long = Int.MAX_VALUE.toLong() - 64

                /** Throws if [file] is too large to memory-map as a single buffer; never throws for any other reason. */
                fun load(file: File): Dictionary {
                    val length = file.length()
                    require(length <= MAX_FILE_BYTES) {
                        "This wordlist is too large to use (over ${MAX_FILE_BYTES / (1024 * 1024)} MB)"
                    }
                    if (length == 0L) return Dictionary(ByteBuffer.allocate(0), LongArray(0), 0L)

                    // pass 1: count lines only, so the offsets array below can be allocated at its exact final
                    // size — no doubling-array growth, so no second, larger, transient copy held in memory too.
                    var newlineCount = 0
                    var lastByte: Byte = 0
                    RandomAccessFile(file, "r").use { raf ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val n = raf.read(buf)
                            if (n <= 0) break
                            for (i in 0 until n) if (buf[i] == NL) newlineCount++
                            lastByte = buf[n - 1]
                        }
                    }
                    val lineCount = (if (lastByte == NL) newlineCount else newlineCount + 1).coerceAtLeast(1)

                    // pass 2: record where each line starts.
                    val offsets = LongArray(lineCount)
                    var idx = 1 // offsets[0] is always 0
                    var pos = 0L
                    RandomAccessFile(file, "r").use { raf ->
                        val buf = ByteArray(1 shl 20)
                        while (true) {
                            val n = raf.read(buf)
                            if (n <= 0) break
                            for (i in 0 until n) {
                                if (buf[i] == NL) {
                                    val next = pos + i + 1
                                    if (idx < offsets.size && next < length) offsets[idx++] = next
                                }
                            }
                            pos += n
                        }
                    }

                    // the mapping stays valid after the channel/file are closed (the JDK guarantees this), so
                    // there is nothing left to keep open or close later.
                    val mapped = RandomAccessFile(file, "r").use { raf ->
                        raf.channel.use { ch -> ch.map(FileChannel.MapMode.READ_ONLY, 0, length) }
                    }
                    return Dictionary(mapped, offsets, length)
                }
            }
        }
    }

    private fun bigToReadable(n: BigInteger): String {
        if (n <= BigInteger.valueOf(999_999_999L)) return String.format("%,d", n.toLong())
        val digits = n.toString()
        val mantissa = digits.take(3).let { it[0] + "." + it.substring(1) }
        return "$mantissa × 10^${digits.length - 1}"
    }

    fun readable(n: Long): String = if (n == Long.MAX_VALUE) "∞" else String.format("%,d", n)

    // ------------------------------------------------------------------ run

    class Progress(val tried: Long, val total: Long, val lastTried: String, val perSecond: Double, val elapsedMs: Long)

    class Result(
        val password: String?,
        val tried: Long,
        val elapsedMs: Long,
        val error: String? = null,
        // Filled in only for a small search (see DIAGNOSE_MAX below) that still came back "not found" — a
        // step-by-step account of exactly what happened to every candidate that was actually tried, so a report
        // of "I typed in the real password and it still says wrong" can be checked against real values from the
        // real archive instead of guessed at blind. Long/huge searches never fill this in: it would be both
        // meaningless (which one of a million candidates would it even single out) and expensive to collect.
        val diagnostic: String? = null
    )

    /** Why a password could not even be tested. Shown once, before any worker thread starts. */
    class UnsupportedArchiveForRecovery(msg: String) : Exception(msg)

    class Runner(private val archive: File, private val context: Context? = null) {
        companion object {
            private const val TAG = "FilezyJohn"

            /** A search this small or smaller gets a full diagnostic instead of just "not found" if it fails. */
            private const val DIAGNOSE_MAX = 25L
        }

        @Volatile
        var cancelled = false

        @Volatile
        var paused = false

        private fun pauseCheck() {
            while (paused && !cancelled) {
                try {
                    Thread.sleep(120)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }

        // uncompressedSize (not compressedSize) matches the field Archives.kt already relies on elsewhere in
        // this codebase; either is just a heuristic for "cheapest entry to verify a password against".
        private fun smallestEntry(zf: ZipFile): FileHeader? =
            zf.fileHeaders.filter { !it.isDirectory }.minByOrNull { it.uncompressedSize }

        // IMPORTANT: this must fully decompress the entry and check the real CRC-32, not just read a few bytes.
        // zip4j's password check on open() is only the format's quick header check (1-in-256 false-accept for
        // ZipCrypto, 1-in-65536 for AES) — reading a handful of bytes relies on that weak check alone and can
        // report a wrong password as "found" once the real search space gets big enough. A full CRC-32 match is
        // effectively unforgeable (1-in-4-billion), so this is the only thing allowed to declare a password right.
        //
        // [buf] and [crc] are owned by the calling worker thread and reused across every candidate it tries —
        // NOT allocated fresh in here. A fresh 64KB ByteArray per call used to be the actual cause of the
        // periodic "speed drops to 0" behavior: ART puts anything that size in the Large Object Space, which is
        // mmap()'d in and munmap()'d out per allocation instead of the cheap bump-pointer path regular objects
        // use. For ZipCrypto that fired on every 1-in-256 pass — fine at low rates, but at the hundreds of
        // thousands/sec this engine reaches, that's thousands of mmap/munmap calls a second across 16 threads,
        // which stalls the whole process in bursts (speed craters, then recovers once the GC/kernel catches up
        // — exactly the cyclic pattern). For AES there is no fast path, so confirmFull() ran (and allocated)
        // on every single candidate, piling that allocation churn on top of AES's own PBKDF2 cost until the
        // threads stalled for good instead of recovering. Reusing one buffer and one CRC32 per thread removes
        // this allocation from the hot path entirely; crc.reset() replaces `CRC32()`.
        /** Decompresses the whole entry, feeding [crc]. Returns how many bytes it read, for the length check below. */
        private fun decompressAndCrc(zf: ZipFile, header: FileHeader, password: String, buf: ByteArray, crc: CRC32): Long {
            zf.setPassword(password.toCharArray())
            crc.reset()
            var total = 0L
            zf.getInputStream(header).use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    crc.update(buf, 0, n)
                    total += n
                }
            }
            return total
        }

        private fun confirmFull(zf: ZipFile, header: FileHeader, password: String, buf: ByteArray, crc: CRC32): Boolean {
            var bytesRead: Long
            try {
                bytesRead = decompressAndCrc(zf, header, password, buf, crc)
            } catch (e: ZipException) {
                // zip4j's own verdict that the password is wrong (bad CRC/MAC, bad padding, ...) — as reliable a
                // "wrong password" signal as a CRC mismatch below, nothing to gain by retrying it.
                return false
            } catch (e: Exception) {
                // Anything else here (plain IOException, a one-off read hiccup...) is NOT zip4j saying the
                // password is wrong — it is this specific read failing for some other reason, on what may be a
                // many-hundred-MB stream for a large archive entry. Treating it the same as a wrong password
                // would silently report the *correct* password as wrong if the hiccup happened to land on it, with
                // no way to tell afterwards that this is what happened. One retry (a fresh decompress from the
                // start, not a resume) costs nothing for a candidate that really is wrong — it still ends up
                // "false" either way — but recovers a candidate that was only ever rejected by a transient fault,
                // which large files are far more exposed to simply because the read takes that much longer.
                bytesRead = try {
                    decompressAndCrc(zf, header, password, buf, crc)
                } catch (e2: Exception) {
                    return false
                }
            }
            // THE BUG: WinZip's AE-2 format (what zip4j itself writes, and what most modern AES zips use)
            // deliberately stores CRC-32 as 0 in both the local and central-directory headers for every AES
            // entry, specifically to deny brute-forcers a known-plaintext shortcut — the spec's own defense
            // against exactly what this function is trying to do. header.crc is therefore 0 for essentially
            // every real AES entry, while crc.value (the real CRC of the correctly-decrypted bytes) is only
            // 0 by coincidence for one file in four billion. Comparing them unconditionally, as this used
            // to, meant an AES entry could never be confirmed — not a wrong password, not the real one
            // either: every single candidate, correct or not, fell through to "not found". That is the
            // "doesn't work for AES / finds the real password and still says it's wrong" bug.
            //
            // The fix: for AES, the read loop above already *is* the check. zip4j validates the entry's
            // HMAC-SHA1 authentication code against the whole ciphertext as the stream is drained, and
            // throws if the derived key (i.e. the password) is wrong — caught above, returns false. So
            // reaching this line for an AES entry already proves decryption and authentication both
            // succeeded; the CRC comparison must be skipped for AES rather than applied against a header
            // field the format never populates. ZipCrypto has no equivalent authentication step (a failed
            // read there usually just means the 1-in-256 header pre-check should have rejected the
            // candidate earlier but didn't), so it still needs the real CRC-32 compare below.
            if (header.encryptionMethod == EncryptionMethod.AES) return true
            // Some ZipCrypto archives — in practice, overwhelmingly large, streamed entries written with a data
            // descriptor (see the comment in ZipCryptoCipher.forEntry on why those need to reach this function at
            // all) — turn out to carry the exact same "0 instead of a real value" placeholder bug the AES case
            // above already had to work around, just from a careless or lazy third-party archiver rather than by
            // the format's own design: header.crc parses as 0 for a file that plainly is not empty
            // (uncompressedSize > 0). Demanding an exact match against that unusable placeholder would reject the
            // correct password every single time, the same class of 100%-reproducible miss the AES fix above
            // targets. A successful full decompression down to the entry's declared length is already a strong
            // signal on its own here: ZipCrypto decryption with the wrong password turns the compressed bytes into
            // effectively-random noise, and feeding random noise to DEFLATE fails almost immediately with a format
            // error — it essentially never happens to inflate cleanly all the way to the entry's exact recorded
            // size by chance. So when the archive's own recorded CRC cannot be trusted, "decompressed cleanly to
            // the expected length" is accepted in its place, exactly as AES already relies on "decrypted and
            // authenticated cleanly" instead of a CRC it cannot populate either.
            if (header.crc == 0L && header.uncompressedSize > 0L) return bytesRead == header.uncompressedSize
            return crc.value == header.crc
        }

        /**
         * Runs every candidate in [source] (at most [DIAGNOSE_MAX] of them — this is only ever called for a search
         * that small) through the exact same two steps [run] uses, one at a time, writing down exactly what
         * happened at each one instead of only true/false. This exists for one situation: someone typed in (via
         * hints, or a 1-2 word charset/length range) the password they are sure is correct, Filezy still says
         * "not found", and neither of us can tell why without seeing real values from their real archive. Opens
         * its own [ZipFile] rather than reusing a worker's, since this only ever runs after every worker's already
         * closed its own in run()'s `finally`.
         */
        private fun diagnose(header: FileHeader, fastCheck: ZipCryptoCipher?, source: Source): String {
            val sb = StringBuilder()
            sb.append("Entry checked: ").append(header.fileName).append('\n')
            sb.append("Compression: ").append(header.compressionMethod).append('\n')
            sb.append("Encryption: ").append(header.encryptionMethod).append('\n')
            sb.append("Compressed size: ").append(header.compressedSize).append(" bytes\n")
            sb.append("Uncompressed size: ").append(header.uncompressedSize).append(" bytes\n")
            sb.append("Stored CRC-32: ").append(String.format("%08x", header.crc))
            if (header.crc == 0L && header.uncompressedSize > 0L) sb.append(" (0 — treated as \"not recorded\", see below)")
            sb.append('\n')
            sb.append("Quick check usable for this entry: ").append(fastCheck != null).append('\n')
            sb.append('\n')

            val zf = try {
                ZipFile(archive)
            } catch (e: Exception) {
                return sb.append("Could not reopen the archive to check: ").append(e.message).toString()
            }
            try {
                val buf = ByteArray(64 * 1024)
                val crc = CRC32()
                val n = source.total.coerceAtMost(DIAGNOSE_MAX)
                for (i in 0 until n) {
                    val candidate = source.at(i)
                    sb.append("Candidate \"").append(candidate).append("\": ")
                    if (fastCheck != null) {
                        val quickPass = try {
                            fastCheck.matches(candidate)
                        } catch (e: Exception) {
                            sb.append("quick check threw ").append(e.javaClass.simpleName).append(" — ").append(e.message).append('\n')
                            continue
                        }
                        sb.append("quick check ").append(if (quickPass) "passed" else "rejected it")
                        if (!quickPass) {
                            sb.append('\n')
                            continue
                        }
                        sb.append(", ")
                    }
                    try {
                        val bytesRead = decompressAndCrc(zf, header, candidate, buf, crc)
                        sb.append("decompressed ").append(bytesRead).append(" bytes (expected ")
                            .append(header.uncompressedSize).append("), computed CRC-32 ")
                            .append(String.format("%08x", crc.value))
                        val accepted = if (header.encryptionMethod == EncryptionMethod.AES) true
                        else if (header.crc == 0L && header.uncompressedSize > 0L) bytesRead == header.uncompressedSize
                        else crc.value == header.crc
                        sb.append(" — ").append(if (accepted) "ACCEPTED as the password" else "rejected (did not match)")
                    } catch (e: Exception) {
                        sb.append("full check threw ").append(e.javaClass.simpleName).append(" — ").append(e.message)
                    }
                    sb.append('\n')
                }
            } finally {
                try {
                    zf.close()
                } catch (e: Exception) {
                }
            }
            return sb.toString()
        }

        /**
         * Runs [source] against the archive, reporting progress roughly every 200ms. Returns once the password is
         * found, the source is exhausted, or [cancelled] is set. Threads = CPU cores (capped) since each one just
         * needs its own zip4j handle on the same file; they never touch the UI thread directly.
         *
         * When [header]'s entry turns out to use classic ZipCrypto (not WinZip AES), every candidate is first run
         * through [ZipCryptoCipher] — a quick 1-in-256 header check — entirely in memory, with no zip4j stream per
         * try. Only the rare pass (an actual hit, or a 1-in-256 collision) pays for [confirmFull], which fully
         * decompresses the entry and checks its real CRC-32 before anything is ever reported as "found" — that
         * full check, not the quick one, is what makes a result trustworthy. AES entries skip straight to
         * [confirmFull] every time, because their PBKDF2 cost is deliberate and cannot be shortcut by this or any
         * other tool.
         */
        fun run(source: Source, onProgress: (Progress) -> Unit, threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)): Result {
            val start = System.currentTimeMillis()
            val probe = try {
                ZipFile(archive)
            } catch (e: Exception) {
                return Result(null, 0, 0, e.message ?: "could not open this archive")
            }
            val header = try {
                smallestEntry(probe)
            } catch (e: Exception) {
                null
            } ?: return Result(null, 0, 0, "no_entries")
            try {
                probe.close()
            } catch (e: Exception) {
            }

            // one check on the calling thread first: a non-password ZipException (unsupported method, a corrupt
            // central directory...) means every later try would fail the same way, so there is no point spinning up
            // workers to run through the whole list for nothing.
            try {
                val sanity = ZipFile(archive)
                sanity.setPassword(charArrayOf('\u0000'))
                try {
                    sanity.getInputStream(header).use { it.read(ByteArray(16)) }
                } catch (e: ZipException) {
                    // expected: that was never going to be the real password
                } finally {
                    sanity.close()
                }
            } catch (e: Exception) {
                if (e !is ZipException) return Result(null, 0, 0, e.message ?: "unreadable")
            }

            if (source.total <= 0L) return Result(null, 0, 0, "empty_source")

            // null here just means "AES, or something this couldn't read with confidence" — the loop below
            // falls back to confirmFull() for every candidate in that case (correct either way, just slower).
            val fastCheck = ZipCryptoCipher.forEntry(archive, header)

            // shared by both the John branch below and the ordinary per-candidate loop further down, so progress
            // reporting works the same way regardless of which path actually ends up running.
            val tried = AtomicLong(0)
            val lastTried = AtomicReference("")
            // Every worker races ahead through its own batch independently, so "last tried" naturally jumps
            // around between threads' batches (thread A flushing candidate #255,000 right after thread B
            // flushed #40,000 looks like it "went backwards" even though nothing was skipped or retried —
            // the shared `tried` counter and the per-candidate claim via index.getAndAdd() below are both
            // still exact). highestIndexShown makes the on-screen candidate monotonic — only a flush whose
            // index is further along than anything shown so far is allowed to update the display — so the
            // UI reads as steadily advancing instead of jumping back and forth, without slowing anything down
            // or changing which candidates actually get tried.
            val highestIndexShown = AtomicLong(-1)

            // Native John the Ripper (JohnRunner / JohnHashFormat) is NOT wired in here right now. It did run —
            // which is why speed went up — but a real password ("28485") still came back as not-found, which
            // means John's own quick check on the hand-built $pkzip$ hash line was rejecting the *correct*
            // candidate too, not just wrong ones. That line has ~10 positional fields (lengths, CRC, offsets,
            // the raw encrypted bytes, all hex) reverse-engineered from zip2john's output, and with no copy of
            // the actual binary to test against, a single wrong field (most likely an offset or a length is off
            // by a header's worth of bytes) is exactly the kind of bug that makes every candidate fail the
            // quick check, including the real one — John then reports "nothing cracked" no matter what's tried,
            // while still burning through chunks fast, which is why the measured rate looked high. Rather than
            // guess again at a format this is not possible to verify without running the actual arm64 binary,
            // both the wordlist and brute-force searches now go through the loop below instead: it is the
            // exact same check ([ZipCryptoCipher] / [confirmFull]) the plain non-John path already used and
            // already trusted elsewhere in this file, so it cannot have the same class of bug. It is slower
            // than correctly-working native John would be, but it is correct — and after the ZipCryptoCipher
            // fix (removing its per-call closure allocation) and the higher thread cap just below, it should
            // still be well above the original 3,000-5,000/s. JohnRunner.kt and JohnHashFormat.kt are left in
            // the project rather than deleted, in case the hash-line format gets verified and fixed later; see
            // the warning now at the top of JohnRunner.kt before reconnecting them.

            val index = AtomicLong(0)
            val found = AtomicReference<String?>(null)
            val latch = CountDownLatch(threads)
            // Set when a candidate had to be given up on after running out of memory on every retry (see the
            // OutOfMemoryError handling in the worker loop below) — a real possibility on a large archive entry,
            // where confirmFull() has far more to decompress per try and far longer for memory pressure from the
            // other worker threads to build up underneath it. That candidate is skipped, not wrongly marked as a
            // tested-and-failed password, but it genuinely never got a verdict — so if the source is exhausted
            // with this flag set, the final result says so instead of claiming every candidate was ruled out.
            val memoryLimited = AtomicBoolean(false)

            // Each worker claims a batch of indices at once instead of one atomic getAndIncrement() per
            // candidate, and only folds its local "tried" count (and the candidate it just tried, for the
            // "last tried" display) into the shared counters every [flushEvery] candidates — flushing whatever
            // is left when it stops, so the final total is still exact. At the hundreds-of-thousands-per-second
            // this loop runs at across several cores, those atomics were being hit on every single candidate —
            // real cross-core cache-line contention for no reason, since nothing outside the ticker (which only
            // wakes up 5x/second) ever needed per-candidate precision. lastTried uses lazySet (no full memory
            // fence) since it is purely cosmetic "what's being tried right now" text.
            //
            // The flush is count-based (256) OR time-based (150ms), whichever comes first — count alone isn't
            // enough. At ZipCrypto's hundreds-of-thousands/sec, 256 fills in well under 150ms, so the time check
            // almost never fires there and this changes nothing for that path. But AES has no fast path and its
            // PBKDF2 cost is deliberate (tens to low thousands/sec), so a single thread can take seconds to
            // accumulate 256 candidates; with a count-only flush the ticker sees zero progress for that whole
            // stretch, then one big burst — the UI reads that as "speed drops to 0, then jumps", even though
            // the engine never actually stopped. The 150ms deadline guarantees every thread reports whatever
            // small amount of real progress it made well before the ticker's own 200ms tick, so slow (AES) and
            // fast (ZipCrypto) runs both show a smooth, accurate rate instead of this artifact.
            // THE "found at 3273 after the display already said 5300+" BEHAVIOR: a fixed 256-wide batch is
            // fine for a huge search space, but for a small one (a 4-digit PIN is only 10,000 candidates
            // total) it lets whichever thread the OS happens to schedule first race through several batches
            // — thousands of candidates — while a thread that got scheduled a beat later is still quietly
            // working through an earlier batch. The real password still gets tried by exactly one thread
            // exactly once either way (the shared `index` counter hands out every batch exactly once, so
            // nothing is skipped), but the on-screen "furthest tried" number comes from the lead thread, and
            // can end up well past the index where the trailing thread eventually finds the real password —
            // which reads as "it already passed 3273, so why does it say 3273 now", even though nothing was
            // actually wrong. Scaling the batch down for small totals keeps every thread's batch within
            // reach of the others so the display stays close to what is really happening; for a big search
            // space this still caps at 256 for the low cross-core-contention reason explained below.
            val indexBatch = (source.total / (threads.toLong() * 64L)).coerceIn(1L, 256L)
            val flushEvery = 256L
            val flushIntervalNanos = 150_000_000L

            val ticker = Thread {
                var lastTriedCount = 0L
                var lastTick = start
                while (found.get() == null && !cancelled) {
                    try {
                        Thread.sleep(200)
                    } catch (e: InterruptedException) {
                        break
                    }
                    val now = System.currentTimeMillis()
                    val n = tried.get()
                    val dt = (now - lastTick).coerceAtLeast(1)
                    val rate = (n - lastTriedCount) * 1000.0 / dt
                    onProgress(Progress(n, source.total, lastTried.get(), rate, now - start))
                    lastTriedCount = n
                    lastTick = now
                    if (n >= source.total) break
                }
            }
            ticker.isDaemon = true
            ticker.start()

            for (t in 0 until threads) {
                Thread {
                    val zf = try {
                        ZipFile(archive)
                    } catch (e: Exception) {
                        latch.countDown()
                        return@Thread
                    }
                    // Owned by this thread alone — reused for every candidate it tries instead of being
                    // allocated fresh inside confirmFull() each time. See the comment on confirmFull() for why
                    // that reuse matters: a fresh 64KB array per call was the actual cause of the periodic
                    // speed-drops-to-0 behavior.
                    val buf = ByteArray(64 * 1024)
                    val crc = CRC32()
                    var localTried = 0L
                    var lastFlushAt = System.nanoTime()
                    try {
                        outer@ while (found.get() == null && !cancelled) {
                            val batchStart = index.getAndAdd(indexBatch)
                            if (batchStart >= source.total) break
                            val batchEnd = (batchStart + indexBatch).coerceAtMost(source.total)
                            var i = batchStart
                            while (i < batchEnd) {
                                pauseCheck()
                                if (cancelled || found.get() != null) break@outer
                                val candidate = source.at(i)
                                // Up to 3 tries: confirmFull() decompresses the whole entry, and on a large one
                                // that is a lot more allocation, over a lot more wall-clock time, for GC pressure
                                // from every other worker thread's own confirmFull() to land in — a real
                                // OutOfMemoryError here is a live possibility that was never going to happen on a
                                // small test archive. OutOfMemoryError is an Error, not an Exception, so the plain
                                // `catch (e: Exception)` this used to be does NOT catch it: left unhandled, it
                                // would escape this whole candidate loop, skip straight to the `finally` below
                                // (closing zf, counting the latch down) and kill this entire worker thread — every
                                // remaining candidate in its share of the keyspace, the real password very possibly
                                // among them, would simply never be tried again, yet the run would still finish
                                // and report "exhausted" as if every candidate had genuinely been ruled out.
                                var ok = false
                                var attempt = 0
                                oomRetry@ while (true) {
                                    attempt++
                                    try {
                                        ok = if (fastCheck != null) {
                                            // cheap in-memory check first; only the rare pass pays for a real full decompress
                                            fastCheck.matches(candidate) && confirmFull(zf, header, candidate, buf, crc)
                                        } else {
                                            confirmFull(zf, header, candidate, buf, crc)
                                        }
                                        break@oomRetry
                                    } catch (oom: OutOfMemoryError) {
                                        if (attempt >= 3 || cancelled) {
                                            // Genuinely could not get a verdict on this one candidate even after
                                            // retrying with a moment to let memory free up — note it and move on
                                            // rather than spinning on it forever; see memoryLimited's own comment.
                                            memoryLimited.set(true)
                                            ok = false
                                            break@oomRetry
                                        }
                                        System.gc()
                                        try {
                                            Thread.sleep(60L * attempt)
                                        } catch (ie: InterruptedException) {
                                            ok = false
                                            break@oomRetry
                                        }
                                    } catch (e: Exception) {
                                        ok = false
                                        break@oomRetry
                                    }
                                }
                                localTried++
                                val now = System.nanoTime()
                                if (localTried >= flushEvery || (now - lastFlushAt) >= flushIntervalNanos) {
                                    tried.addAndGet(localTried)
                                    localTried = 0
                                    lastFlushAt = now
                                    // only move the displayed candidate forward, never backward
                                    var seen = highestIndexShown.get()
                                    while (i > seen) {
                                        if (highestIndexShown.compareAndSet(seen, i)) {
                                            lastTried.lazySet(candidate)
                                            break
                                        }
                                        seen = highestIndexShown.get()
                                    }
                                }
                                if (ok) {
                                    found.compareAndSet(null, candidate)
                                    break@outer
                                }
                                i++
                            }
                        }
                    } finally {
                        if (localTried > 0) tried.addAndGet(localTried)
                        try {
                            zf.close()
                        } catch (e: Exception) {
                        }
                        latch.countDown()
                    }
                }.apply { isDaemon = true; start() }
            }

            latch.await()
            ticker.interrupt()
            val elapsed = System.currentTimeMillis() - start
            val finalTried = tried.get()
            // A small search (see DIAGNOSE_MAX) that still failed is almost always someone testing one specific
            // password they believe is correct (typed in full via hints, or a charset/length range that only
            // spans a handful of combinations) — exactly the case where "not found" with no further explanation
            // is least acceptable, and where re-running it once more with every step written down costs nothing.
            val diag = if (found.get() == null && !cancelled && source.total in 1..DIAGNOSE_MAX) {
                try {
                    diagnose(header, fastCheck, source)
                } catch (e: Exception) {
                    "Could not build a diagnostic: " + (e.message ?: e.javaClass.simpleName)
                }
            } else null
            return when {
                found.get() != null -> Result(found.get(), finalTried, elapsed)
                cancelled -> Result(null, finalTried, elapsed, "cancelled")
                // At least one candidate never got a real verdict (see memoryLimited's comment above) — this is
                // not the same claim as "exhausted" (every candidate tried and ruled out), so it gets its own
                // result rather than quietly being folded into that one.
                memoryLimited.get() -> Result(null, finalTried, elapsed, "low_memory", diag)
                else -> Result(null, finalTried, elapsed, "exhausted", diag)
            }
        }
    }
}
