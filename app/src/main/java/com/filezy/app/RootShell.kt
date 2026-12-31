package com.filezy.app

import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Locale

/** Very small helper to run commands through `su`. Must be called off the main thread. */
object RootShell {

    fun q(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    @Volatile
    private var suArgs: List<String>? = null

    /**
     * Android 11+ gives every app its own mount namespace in which the data folders of OTHER apps are hidden.
     * A plain `su -c` can inherit that view, so /data/user/0/<other app> looks missing. Prefer `su -M -c`
     * (global namespace, supported by Magisk and KernelSU) and keep the first form that gives root and shows other apps' folders.
     */
    private var deniedAt = 0L

    /** Why the last root request failed, for the screen. */
    @Volatile
    var lastError = ""
        private set
    private const val TIMED_OUT = -2
    private const val PROBE_SECONDS = 20L
    private const val RETRY_AFTER_NANOS = 30_000_000_000L

    /** Long enough for package installs and deletes; only a hung `su` should ever hit it. */
    const val LONG_SECONDS = 600L

    /** Copy and move take as long as they take: cutting them off reports a failure while they may still be running. */
    private const val NO_LIMIT = Long.MAX_VALUE
    const val QUICK_SECONDS = 20L

    @Synchronized
    private fun suPrefix(): List<String>? {
        suArgs?.let { return it }
        if (deniedAt != 0L && System.nanoTime() - deniedAt < RETRY_AFTER_NANOS) return null
        val variants = listOf(listOf("su", "-M", "-c"), listOf("su", "--mount-master", "-c"), listOf("su", "-c"))
        var firstRoot: List<String>? = null
        for (v in variants) {
            val (code, out) = exec(v + "id; ls /data/user/0 2>/dev/null | wc -l", PROBE_SECONDS)
            if (code == TIMED_OUT) {
                lastError = "su did not answer"
                break // nobody answered the prompt: do not ask two more times
            }
            if (!out.contains("uid=0")) lastError = out.trim().take(200).ifEmpty { "su failed (code $code)" }
            if (!out.contains("uid=0")) continue
            if (firstRoot == null) firstRoot = v
            val n = out.lineSequence().map { it.trim().toIntOrNull() }.filterNotNull().lastOrNull() ?: 0
            if (n > 1) {
                suArgs = v
                return v
            }
        }
        suArgs = firstRoot
        deniedAt = if (firstRoot == null) System.nanoTime() else 0L
        return firstRoot
    }

    private fun suCmd(cmd: String): List<String> =
        (suPrefix() ?: throw java.io.IOException("Root access is not available")) + cmd

    private fun exec(args: List<String>, seconds: Long): Pair<Int, String> = try {
        val p = ProcessBuilder(args).redirectErrorStream(true).start()
        var out = ""
        val reader = Thread {
            out = try {
                p.inputStream.bufferedReader().use { it.readText() }
            } catch (e: Exception) {
                ""
            }
        }
        reader.isDaemon = true
        reader.start()
        if (p.waitFor(seconds, java.util.concurrent.TimeUnit.SECONDS)) {
            reader.join(30_000)
            p.exitValue() to out
        } else {
            p.destroyForcibly()
            TIMED_OUT to ""
        }
    } catch (e: Exception) {
        // the reason (for example "su" not found) is shown on the screen
        -1 to (e.javaClass.simpleName + ": " + e.message)
    }

    fun run(cmd: String, seconds: Long = LONG_SECONDS): Pair<Int, String> = try {
        exec(suCmd(cmd), seconds)
    } catch (e: Exception) {
        -1 to ""
    }

    /** Reads up to [max] chars of a stream (keeps reading so the process never blocks on a full pipe). */
    private fun drain(ins: InputStream, max: Int = 4000): String {
        val sb = StringBuilder()
        try {
            ins.bufferedReader().use { r ->
                val buf = CharArray(2048)
                while (true) {
                    val n = r.read(buf)
                    if (n < 0) break
                    if (sb.length < max) sb.append(buf, 0, minOf(n, max - sb.length))
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return sb.toString()
    }

    /** Runs [cmd] as root and hands its binary stdout to [read] (used for `tar -c ... -`). Returns exit code to stderr text. */
    fun streamOut(cmd: String, read: (InputStream) -> Unit): Pair<Int, String> {
        return try {
            val p = ProcessBuilder(suCmd(cmd)).start()
            var err = ""
            val t = Thread { err = drain(p.errorStream, 100000) }
            t.start()
            try {
                read(p.inputStream)
            } catch (e: Exception) {
                p.destroy()
                throw e
            }
            val code = p.waitFor()
            t.join(3000)
            code to err
        } catch (e: Exception) {
            -1 to (e.message ?: "")
        }
    }

    /** Runs [cmd] as root and feeds [write] into its stdin (used for `tar -x ... -`). Returns exit code to output text. */
    fun streamIn(cmd: String, write: (OutputStream) -> Unit): Pair<Int, String> {
        return try {
            val p = ProcessBuilder(suCmd(cmd)).redirectErrorStream(true).start()
            var out = ""
            val t = Thread { out = drain(p.inputStream, 100000) }
            t.start()
            try {
                p.outputStream.use { write(it) }
            } catch (e: java.io.IOException) {
                // the command may stop reading early (it failed): its exit code and text explain why
            }
            val code = p.waitFor()
            t.join(3000)
            code to out
        } catch (e: Exception) {
            -1 to (e.message ?: "")
        }
    }

    private fun ok(cmd: String, seconds: Long = LONG_SECONDS): Boolean = run(cmd, seconds).first == 0

    fun isAvailable(): Boolean {
        synchronized(this) { deniedAt = 0L } // an explicit check: ask again
        val (code, out) = run("id", QUICK_SECONDS)
        return code == 0 && out.contains("uid=0")
    }

    fun exists(path: String) = ok("[ -e ${q(path)} ]", QUICK_SECONDS)
    fun delete(path: String) = ok("rm -rf ${q(path)}")
    fun mkdir(path: String) = ok("mkdir -p ${q(path)}")
    fun touch(path: String) = ok("touch ${q(path)}")
    fun move(src: String, dest: String) = ok("mv ${q(src)} ${q(dest)}", NO_LIMIT)
    fun copy(src: String, dest: String) = ok("cp -a ${q(src)} ${q(dest)}", NO_LIMIT)

    /** True when both paths lead to the very same file or folder (also through links such as /data/data). */
    fun sameFile(a: String, b: String) = ok("[ ${q(a)} -ef ${q(b)} ]", QUICK_SECONDS)

    /** Copies / moves [src] over [target]. The old [target] is removed only after the new one is in place. */
    fun replace(src: String, target: String, cut: Boolean) = ok(replaceScript(src, target, cut, System.nanoTime()), NO_LIMIT)

    /**
     * New content goes to a temporary name next to the target first, then the two are swapped by renaming.
     * A move inside one file system is a rename; across file systems it is copy, swap, and only then delete the source.
     */
    fun replaceScript(src: String, target: String, cut: Boolean, id: Long): String {
        val dir = target.substringBeforeLast('/').ifEmpty { "/" }
        return """
            s=${q(src)}
            t=${q(target)}
            d=${q(dir)}
            n="${'$'}d/.fz-new-$id"
            o="${'$'}d/.fz-old-$id"
            cut=${if (cut) 1 else 0}
            moved=0
            [ -e "${'$'}s" ] || [ -L "${'$'}s" ] || exit 10
            if [ "${'$'}s" -ef "${'$'}t" ]; then exit 11; fi
            undo() { if [ ${'$'}moved = 1 ]; then mv "${'$'}n" "${'$'}s"; else rm -rf "${'$'}n"; fi; }
            if [ ${'$'}cut = 1 ] && [ "${'$'}(stat -c %d "${'$'}s")" = "${'$'}(stat -c %d "${'$'}d")" ]; then
              mv "${'$'}s" "${'$'}n" && moved=1
            fi
            if [ ${'$'}moved = 0 ]; then
              if [ -e "${'$'}s" ] || [ -L "${'$'}s" ]; then rm -rf "${'$'}n"; fi
              cp -a "${'$'}s" "${'$'}n" || { rm -rf "${'$'}n"; exit 12; }
            fi
            if [ -e "${'$'}t" ] || [ -L "${'$'}t" ]; then mv "${'$'}t" "${'$'}o" || { undo; exit 13; }; fi
            if mv "${'$'}n" "${'$'}t"; then
              rm -rf "${'$'}o"
              if [ ${'$'}cut = 1 ] && [ ${'$'}moved = 0 ]; then rm -rf "${'$'}s" || exit 15; fi
              exit 0
            fi
            if [ -e "${'$'}o" ] || [ -L "${'$'}o" ]; then mv "${'$'}o" "${'$'}t"; fi
            undo
            exit 14
        """.trimIndent()
    }
    fun isDir(path: String) = ok("[ -d ${q(path)} ]", QUICK_SECONDS)

    /** Copies the CONTENT of folder [src] into the existing folder [dest] (overwrites same names, keeps the rest). */
    fun mergeCopy(src: String, dest: String) = ok("cp -a ${q(src)}/. ${q(dest)}/", NO_LIMIT)
    fun restorecon(path: String) = ok("restorecon -R ${q(path)}")

    private val lsRegex = Regex(
        "^([-dlcbps])([rwxsStT-]{9})\\S*\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+)\\s+" +
            "(\\d{4}-\\d{2}-\\d{2})\\s+(\\d{2}:\\d{2})\\s+(.+)$"
    )

    fun list(dir: String): List<FileEntry>? {
        val base = if (dir.endsWith("/")) dir else "$dir/"
        // opening a folder is something the person did: ask su again even right after a refusal
        synchronized(this) { deniedAt = 0L }
        lastError = ""
        val cmd = "ls -lAL ${q(base)}"
        // as before v1.4: when the check could not confirm root, still try a plain `su -c`
        val (code, out) = if (suPrefix() != null) run(cmd) else exec(listOf("su", "-c", cmd), QUICK_SECONDS)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val res = ArrayList<FileEntry>()
        for (line in out.lineSequence()) {
            val m = lsRegex.find(line.trimEnd()) ?: continue
            val (type, perm, size, date, time, name) = m.destructured
            res.add(
                FileEntry(
                    base + name,
                    name,
                    type == "d",
                    size.toLongOrNull() ?: 0L,
                    fmt.parse("$date $time")?.time ?: 0L,
                    type + perm
                )
            )
        }
        if (res.isEmpty() && code != 0) {
            if (lastError.isEmpty()) lastError = out.trim().take(200).ifEmpty { "ls failed (code $code)" }
            return null
        }
        lastError = ""
        return res
    }
}
