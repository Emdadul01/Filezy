package com.filezy.app.github

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/** An error GitHub (or the network) reported. [status] is the HTTP status, 0 when there was none. */
class GhException(message: String, val status: Int = 0) : Exception(message)

/** The user pressed Cancel. */
class GhCancelled : Exception("Cancelled")

/** The repository exists but has no commit yet (the Git Data API refuses to work on it). */
class EmptyRepoException : Exception("Repository is empty")

class RepoInfo(
    val owner: String,
    val name: String,
    val isPrivate: Boolean,
    val defaultBranch: String,
    val canPush: Boolean,
    val htmlUrl: String,
    val description: String,
    val language: String = "",
    val stars: Int = 0,
    val isFork: Boolean = false,
    val isArchived: Boolean = false,
    /** ISO time of the last push ("2026-10-30T10:11:12Z"), empty when unknown. */
    val pushedAt: String = ""
) {
    val fullName: String get() = "$owner/$name"
}

class RemoteEntry(val path: String, val mode: String, val type: String, val sha: String, val size: Long)

/** One line of a tree update. [sha] null and [content] null means "delete this path"; [content] is a text file sent inline. */
class TreeChange(val path: String, val mode: String, val sha: String?, val content: String? = null)

/**
 * Minimal GitHub REST client (only what pushing a folder needs). Everything is blocking: call it from a worker thread.
 * [baseUrl] is a parameter so the code can be tested against a local fake server.
 */
class GitHubApi(
    private val token: String,
    private val baseUrl: String = "https://api.github.com",
    private val isCancelled: () -> Boolean = { false }
) {

    private class Resp(val code: Int, val json: Any?, val retryAfter: Long, val remaining: String?, val reset: Long) {
        val message: String
            get() {
                val m = json.jMap()
                val base = m.jStr("message")
                val details = m["errors"].jList().mapNotNull { e ->
                    (e as? String) ?: e.jMap().let { it.jStr("message").ifEmpty { it.jStr("code") } }.ifEmpty { null }
                }
                return if (details.isEmpty()) base else "$base (${details.joinToString("; ")})"
            }
    }

    /** What to send as the body: the exact byte length and a function that writes the bytes. */
    private class Body(val length: Long, val write: (OutputStream) -> Unit)

    private fun textBody(json: String): Body {
        val bytes = json.toByteArray(Charsets.UTF_8)
        return Body(bytes.size.toLong()) { it.write(bytes) }
    }

    private fun setMethod(c: HttpURLConnection, m: String) {
        try {
            c.requestMethod = m
        } catch (e: ProtocolException) {
            // a plain JVM refuses PATCH, Android's HttpURLConnection accepts it
            try {
                val f = HttpURLConnection::class.java.getDeclaredField("method")
                f.isAccessible = true
                f.set(c, m)
            } catch (x: Exception) {
                throw GhException("This device cannot send $m requests")
            }
        }
    }

    private fun send(method: String, path: String, body: Body?): Resp {
        val c = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20000
            c.readTimeout = 90000
            setMethod(c, method)
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            c.setRequestProperty("User-Agent", "Filezy-Android")
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setFixedLengthStreamingMode(body.length)
                c.outputStream.use { body.write(it) }
            }
            val code = c.responseCode
            val stream = if (code in 200..399) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val json = if (text.isBlank()) null else try {
                MiniJson.parse(text)
            } catch (e: IllegalArgumentException) {
                null
            }
            return Resp(
                code,
                json,
                c.getHeaderField("Retry-After")?.toLongOrNull() ?: 0L,
                c.getHeaderField("X-RateLimit-Remaining"),
                c.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: 0L
            )
        } catch (e: Exception) {
            c.disconnect()
            throw e
        }
        // no disconnect() on success: the replies were read to the end, so the connection goes back to the pool and the
        // next request reuses it (a new TLS handshake for every file made big pushes very slow)
    }

    private fun pause(ms: Long) {
        var left = ms
        while (left > 0) {
            if (isCancelled()) throw GhCancelled()
            val step = minOf(left, 250L)
            Thread.sleep(step)
            left -= step
        }
    }

    /** Sends the request, retrying rate limits, 5xx and network hiccups. Status codes in [allow] are returned, others throw. */
    private fun request(method: String, path: String, body: Body? = null, allow: Set<Int> = emptySet()): Resp {
        var attempt = 0
        while (true) {
            if (isCancelled()) throw GhCancelled()
            val r: Resp
            try {
                r = send(method, path, body)
            } catch (e: IOException) {
                if (attempt >= 3) throw GhException("Network error: ${e.message ?: e.javaClass.simpleName}")
                attempt++
                pause(1000L shl (attempt - 1))
                continue
            }
            if (r.code in 200..299 || r.code in allow) return r

            val limited = (r.code == 403 || r.code == 429) &&
                (r.retryAfter > 0 || r.remaining == "0" || r.message.contains("rate limit", ignoreCase = true))
            if (limited) {
                val wait = when {
                    r.retryAfter > 0 -> r.retryAfter
                    r.remaining == "0" && r.reset > 0 -> r.reset - System.currentTimeMillis() / 1000 + 1
                    else -> 60L
                }
                if (attempt >= 3 || wait > 120) {
                    throw GhException("GitHub rate limit reached. Wait a few minutes and try again.", r.code)
                }
                attempt++
                pause(maxOf(wait, 1L) * 1000)
                continue
            }
            if (r.code >= 500 && attempt < 3) {
                attempt++
                pause(1000L shl (attempt - 1))
                continue
            }
            throw GhException(friendly(r), r.code)
        }
    }

    private fun friendly(r: Resp): String {
        val msg = r.message
        return when (r.code) {
            401 -> "GitHub rejected the sign-in (401). Sign in again."
            404 -> "Not found on GitHub (404). Check the name and that your account can access it." +
                (if (msg.isNotEmpty() && msg != "Not Found") " ($msg)" else "")
            else -> if (msg.isEmpty()) "GitHub error ${r.code}" else "GitHub: $msg (${r.code})"
        }
    }

    private fun enc(path: String): String =
        path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    private fun repoPath(owner: String, repo: String) = "/repos/${enc(owner)}/${enc(repo)}"

    private fun parseRepo(m: Map<String, Any?>): RepoInfo {
        val full = m.jStr("full_name")
        val owner = m["owner"].jMap().jStr("login").ifEmpty { full.substringBefore('/') }
        val name = m.jStr("name").ifEmpty { full.substringAfter('/') }
        return RepoInfo(
            owner,
            name,
            m.jBool("private"),
            m.jStr("default_branch").ifEmpty { "main" },
            m["permissions"].jMap().jBool("push"),
            m.jStr("html_url").ifEmpty { "https://github.com/$owner/$name" },
            m.jStr("description"),
            m.jStr("language"),
            m.jLong("stargazers_count").toInt(),
            m.jBool("fork"),
            m.jBool("archived"),
            m.jStr("pushed_at")
        )
    }

    // ------------------------------------------------------------------ account and repositories

    fun userLogin(): String = request("GET", "/user").json.jMap().jStr("login")

    fun repos(): List<RepoInfo> {
        val out = ArrayList<RepoInfo>()
        for (page in 1..10) {
            val list = request(
                "GET",
                "/user/repos?per_page=100&sort=pushed&affiliation=owner,collaborator,organization_member&page=$page"
            ).json.jList()
            list.forEach { out.add(parseRepo(it.jMap())) }
            if (list.size < 100) break
        }
        return out
    }

    fun repo(owner: String, name: String): RepoInfo = parseRepo(request("GET", repoPath(owner, name)).json.jMap())

    fun createRepo(name: String, isPrivate: Boolean, description: String = ""): RepoInfo {
        val m = LinkedHashMap<String, Any?>()
        m["name"] = name
        m["private"] = isPrivate
        m["auto_init"] = false
        if (description.isNotBlank()) m["description"] = description.trim()
        val body = MiniJson.write(m)
        return parseRepo(request("POST", "/user/repos", textBody(body)).json.jMap())
    }

    // ------------------------------------------------------------------ git data

    /** Commit sha the branch points to, null when the branch does not exist. Throws [EmptyRepoException] for an empty repo. */
    fun branchSha(owner: String, repo: String, branch: String): String? {
        val r = request("GET", "${repoPath(owner, repo)}/git/ref/heads/${enc(branch)}", allow = setOf(404, 409))
        if (r.code == 409) throw EmptyRepoException()
        if (r.code == 404) return null
        return r.json.jMap()["object"].jMap().jStr("sha")
    }

    /** Names of the branches of a repository, the default branch first. */
    fun branches(owner: String, repo: String, defaultBranch: String): List<String> {
        val out = ArrayList<String>()
        for (page in 1..5) {
            val list = request("GET", "${repoPath(owner, repo)}/branches?per_page=100&page=$page").json.jList()
            list.forEach { out.add(it.jMap().jStr("name")) }
            if (list.size < 100) break
        }
        out.remove(defaultBranch)
        out.sort()
        if (out.isEmpty() && defaultBranch.isNotEmpty()) return listOf(defaultBranch)
        out.add(0, defaultBranch)
        return out
    }

    fun hasAnyBranch(owner: String, repo: String): Boolean =
        request("GET", "${repoPath(owner, repo)}/branches?per_page=1").json.jList().isNotEmpty()

    fun commitTree(owner: String, repo: String, commitSha: String): String =
        request("GET", "${repoPath(owner, repo)}/git/commits/$commitSha").json.jMap()["tree"].jMap().jStr("sha")

    /** All entries of a tree (recursive) and whether GitHub had to cut the list short. */
    fun tree(owner: String, repo: String, treeSha: String): Pair<List<RemoteEntry>, Boolean> {
        val m = request("GET", "${repoPath(owner, repo)}/git/trees/$treeSha?recursive=1").json.jMap()
        val list = m["tree"].jList().map {
            val e = it.jMap()
            RemoteEntry(e.jStr("path"), e.jStr("mode"), e.jStr("type"), e.jStr("sha"), e.jLong("size"))
        }
        return Pair(list, m.jBool("truncated"))
    }

    /** Uploads one file as a blob (streamed, so big files do not fill the memory). Returns the blob sha. */
    fun createBlob(owner: String, repo: String, file: File, size: Long): String {
        val prefix = "{\"encoding\":\"base64\",\"content\":\"".toByteArray(Charsets.US_ASCII)
        val suffix = "\"}".toByteArray(Charsets.US_ASCII)
        val b64len = ((size + 2) / 3) * 4
        val body = Body(prefix.size + b64len + suffix.size) { out ->
            out.write(prefix)
            val enc = Base64.getEncoder()
            val buf = ByteArray(3 * 16384)
            var total = 0L
            FileInputStream(file).use { input ->
                while (true) {
                    var n = 0
                    while (n < buf.size) {
                        val r = input.read(buf, n, buf.size - n)
                        if (r < 0) break
                        n += r
                    }
                    if (n == 0) break
                    total += n
                    if (total > size) throw GhException("${file.name} changed while it was being uploaded")
                    out.write(enc.encode(if (n == buf.size) buf else buf.copyOf(n)))
                    if (n < buf.size) break
                }
            }
            if (total != size) throw GhException("${file.name} changed while it was being uploaded")
            out.write(suffix)
        }
        return request("POST", "${repoPath(owner, repo)}/git/blobs", body).json.jMap().jStr("sha")
    }

    fun createTree(owner: String, repo: String, baseTree: String?, changes: List<TreeChange>): String {
        val entries = changes.map {
            if (it.content != null) mapOf("path" to it.path, "mode" to it.mode, "type" to "blob", "content" to it.content)
            else mapOf("path" to it.path, "mode" to it.mode, "type" to "blob", "sha" to it.sha)
        }
        val m = LinkedHashMap<String, Any?>()
        if (baseTree != null) m["base_tree"] = baseTree
        m["tree"] = entries
        return request("POST", "${repoPath(owner, repo)}/git/trees", textBody(MiniJson.write(m))).json.jMap().jStr("sha")
    }

    fun createCommit(owner: String, repo: String, message: String, tree: String, parent: String?): String {
        val m = mapOf("message" to message, "tree" to tree, "parents" to (if (parent == null) emptyList() else listOf(parent)))
        return request("POST", "${repoPath(owner, repo)}/git/commits", textBody(MiniJson.write(m))).json.jMap().jStr("sha")
    }

    fun updateBranch(owner: String, repo: String, branch: String, sha: String) {
        request(
            "PATCH", "${repoPath(owner, repo)}/git/refs/heads/${enc(branch)}",
            textBody(MiniJson.write(mapOf("sha" to sha, "force" to false)))
        )
    }

    fun createBranch(owner: String, repo: String, branch: String, sha: String) {
        request(
            "POST", "${repoPath(owner, repo)}/git/refs",
            textBody(MiniJson.write(mapOf("ref" to "refs/heads/$branch", "sha" to sha)))
        )
    }

    /** Creates a file through the Contents API. This is the only way to make the first commit of an empty repository. */
    fun putFile(owner: String, repo: String, path: String, message: String, bytes: ByteArray): Pair<String, String> {
        val m = mapOf("message" to message, "content" to Base64.getEncoder().encodeToString(bytes))
        val r = request("PUT", "${repoPath(owner, repo)}/contents/${enc(path)}", textBody(MiniJson.write(m)))
        val commit = r.json.jMap()["commit"].jMap()
        return Pair(commit.jStr("sha"), commit["tree"].jMap().jStr("sha"))
    }
}
