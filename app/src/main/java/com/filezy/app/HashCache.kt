package com.filezy.app

import java.io.File

/**
 * Remembers hashes between scans so that a second scan only has to read new or changed files.
 * An entry is only valid while the file has the same path, size and modification time.
 */
class HashCache(private val file: File) {
    private val map = LinkedHashMap<String, String>()
    private var dirty = false

    private fun key(kind: Char, f: DupFile): String? {
        val p = f.file.path
        if (p.indexOf('\t') >= 0 || p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) return null
        return kind + "\t" + p + "\t" + f.size + "\t" + f.modified
    }

    fun load() {
        map.clear()
        try {
            if (!file.isFile) return
            file.bufferedReader().use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    val cut = line.lastIndexOf('\t')
                    if (cut <= 0 || cut == line.length - 1) continue
                    map[line.substring(0, cut)] = line.substring(cut + 1)
                }
            }
        } catch (e: Exception) {
            map.clear()
        }
    }

    fun get(kind: Char, f: DupFile): String? {
        val k = key(kind, f) ?: return null
        return map[k]
    }

    fun put(kind: Char, f: DupFile, value: String) {
        val k = key(kind, f) ?: return
        if (map.put(k, value) != value) dirty = true
    }

    fun save() {
        if (!dirty) return
        try {
            var skip = maxOf(0, map.size - MAX_ENTRIES)
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.bufferedWriter().use { w ->
                for ((k, v) in map) {
                    if (skip > 0) {
                        skip--
                        continue
                    }
                    w.write(k)
                    w.write("\t")
                    w.write(v)
                    w.write("\n")
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
            dirty = false
        } catch (e: Exception) {
            // the cache is only an optimisation
        }
    }

    companion object {
        private const val MAX_ENTRIES = 300_000
    }
}
