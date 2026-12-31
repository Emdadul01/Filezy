package com.filezy.app.github

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors

enum class PushMode {
    /** Upload new and changed files, never delete anything in the repository. */
    ADD,

    /** Make the repository (or the chosen folder in it) identical to the local folder: extra repository files are deleted. */
    MIRROR
}

class LocalFile(val rel: String, val file: File, val size: Long)

/** One file that will be created or replaced. [path] is the full path inside the repository. */
class Change(val path: String, val local: LocalFile, val mode: String)

class PushPlan(
    val repo: RepoInfo,
    val branch: String,
    val subdir: String,
    val mode: PushMode,
    val newBranch: Boolean,
    val emptyRepo: Boolean,
    val baseCommit: String?,
    val baseTree: String?,
    val added: List<Change>,
    val changed: List<Change>,
    val deleted: List<String>,
    val unchanged: Int,
    val skipped: List<String>,
    val localCount: Int,
    val localBytes: Long,
    val remoteCount: Int = 0,
    /** Items (files or folders) left out by the ignore rules, and the first ones with the rule that did it. */
    val ignoredCount: Int = 0,
    val ignoredList: List<String> = emptyList(),
    /** Files in this push whose name looks like a password / key file, and files over 50 MB. */
    val sensitive: List<String> = emptyList(),
    val bigFiles: List<String> = emptyList(),
    /** Absolute path of the pushed folder. */
    val rootPath: String = "",
    /** Mirror mode: repository files left alone because their local side was ignored or could not be read. */
    val kept: Int = 0
) {
    val isEmpty: Boolean get() = added.isEmpty() && changed.isEmpty() && deleted.isEmpty()
    val uploadBytes: Long get() = (added + changed).sumOf { it.local.size }
}

class PushResult(val commitSha: String, val commitUrl: String, val uploaded: Int, val deleted: Int)

object LocalScanner {
    const val MAX_FILE = 100L * 1024 * 1024
    const val MAX_IGNORED_LIST = 400

    class Result(
        val files: List<LocalFile>,
        val skipped: List<String>,
        val ignoredCount: Int = 0,
        val ignoredList: List<String> = emptyList(),
        /** Files and folders that exist here but were not read: mirror mode must not delete them (or anything below). */
        val protected: Set<String> = emptySet()
    )

    private class Level(val dir: File, val prefix: String, val chain: List<IgnoreFile>)

    private fun badName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return true
        for (ch in name) if (ch < ' ' || ch == '\\') return true
        return false
    }

    /**
     * Walks [root]. Folders named .git are left out; what the ignore rules ([ignore]: .gitignore files, the person's own
     * rules, the junk list) name is left out too (a left-out folder is not entered at all); symlinks, unreadable and
     * over-100-MB files are reported as skipped.
     */
    fun scan(
        root: File,
        isCancelled: () -> Boolean,
        ignore: IgnoreConfig = IgnoreConfig.NONE,
        progress: (Int) -> Unit
    ): Result {
        val matcher = ignore.matcher()
        val files = ArrayList<LocalFile>()
        val skipped = ArrayList<String>()
        val ignoredList = ArrayList<String>()
        val protected = HashSet<String>()
        var ignoredCount = 0
        val stack = ArrayList<Level>()
        stack.add(Level(root, "", emptyList()))
        while (stack.isNotEmpty()) {
            if (isCancelled()) throw GhCancelled()
            val level = stack.removeAt(stack.size - 1)
            val dir = level.dir
            val prefix = level.prefix
            val children = dir.listFiles()
            if (children == null) {
                // without the top folder there is nothing to compare with: an empty list would delete everything
                if (prefix.isEmpty()) throw GhException("Cannot read the folder ${dir.path}")
                skipped.add("Cannot read folder: $prefix")
                protected.add(prefix.removeSuffix("/"))
                continue
            }
            val own = matcher.load(dir, prefix)
            val chain = if (own == null) level.chain else level.chain + own
            for (f in children) {
                val rel = prefix + f.name
                if (badName(f.name)) {
                    skipped.add("Unsupported name: $rel")
                    protected.add(rel)
                    continue
                }
                val isDir = f.isDirectory
                if (isDir && f.name == ".git") continue
                val rule = matcher.decide(rel, isDir, chain)
                if (rule != null && !rule.negate) {
                    ignoredCount++
                    protected.add(rel)
                    if (ignoredList.size < MAX_IGNORED_LIST) {
                        ignoredList.add((if (isDir) "$rel/" else rel) + "    <- " + rule.raw.trim() + "  (" + rule.source + ")")
                    }
                    continue
                }
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) {
                    skipped.add("Shortcut (symlink): $rel")
                    protected.add(rel)
                    continue
                }
                if (isDir) {
                    stack.add(Level(f, "$rel/", chain))
                } else if (f.isFile) {
                    val len = f.length()
                    when {
                        len > MAX_FILE -> {
                            skipped.add("Over 100 MB: $rel")
                            protected.add(rel)
                        }
                        !f.canRead() -> {
                            skipped.add("Cannot read: $rel")
                            protected.add(rel)
                        }
                        else -> {
                            files.add(LocalFile(rel, f, len))
                            if (files.size % 50 == 0) progress(files.size)
                        }
                    }
                } else {
                    skipped.add("Cannot read: $rel")
                    protected.add(rel)
                }
            }
        }
        files.sortBy { it.rel }
        skipped.sort()
        ignoredList.sort()
        return Result(files, skipped, ignoredCount, ignoredList, protected)
    }

    /** Is [rel], or a folder above it, in [protected]? */
    fun isProtected(rel: String, protected: Set<String>): Boolean {
        var p = rel
        while (true) {
            if (p in protected) return true
            val i = p.lastIndexOf('/')
            if (i < 0) return false
            p = p.substring(0, i)
        }
    }

    fun gitBlobSha(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
        md.update(bytes)
        return md.digest().joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }

    /** The sha git itself would give this file ("blob <size>\0<content>"). */
    fun gitBlobSha(f: File, size: Long): String? {
        val md = MessageDigest.getInstance("SHA-1")
        md.update("blob $size\u0000".toByteArray(Charsets.US_ASCII))
        val buf = ByteArray(64 * 1024)
        var total = 0L
        FileInputStream(f).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
                total += n
            }
        }
        if (total != size) return null
        return md.digest().joinToString("") { String.format("%02x", it.toInt() and 0xff) }
    }
}

/** Plans and performs "push this folder to that repository / branch" with a single commit. */
class Pusher(private val api: GitHubApi, private val isCancelled: () -> Boolean = { false }) {

    companion object {
        const val BOOTSTRAP_MAX = 10L * 1024 * 1024
        const val BIG_FILE = 50L * 1024 * 1024
        private const val TREE_CHUNK = 300
        private const val TREE_CHUNK_BYTES = 1_500_000
        // 0 = no inline text files: every file is uploaded as a blob (base64, byte-exact). Inline files were stored
        // differently by GitHub for every file, so they are switched off.
        private const val INLINE_MAX = 0L
        private const val UPLOAD_THREADS = 4
        private const val VERIFY_MAX_ENTRIES = 20000

        fun cleanSubdir(raw: String): String {
            val s = raw.trim().replace('\\', '/').trim('/')
            if (s.isEmpty()) return ""
            val parts = s.split('/')
            for (p in parts) {
                if (p.isEmpty() || p == "." || p == ".." || p == ".git") throw GhException("Invalid folder inside the repository: $raw")
            }
            return parts.joinToString("/")
        }

        fun checkBranch(b: String) {
            val bad = b.isEmpty() || b.startsWith("/") || b.endsWith("/") || b.endsWith(".lock") || b.contains("..") ||
                b.contains("//") || b.startsWith("-") || !Regex("^[A-Za-z0-9._/-]+$").matches(b)
            if (bad) throw GhException("Invalid branch name: $b")
        }
    }

    private fun check() {
        if (isCancelled()) throw GhCancelled()
    }

    /** Compares the folder with the repository and says what a push would do. Changes nothing on GitHub. */
    fun plan(
        repo: RepoInfo,
        branchIn: String,
        subdirIn: String,
        mode: PushMode,
        root: File,
        ignore: IgnoreConfig = IgnoreConfig.NONE,
        progress: (String, Int, Int) -> Unit
    ): PushPlan {
        if (!repo.canPush) throw GhException("Your account has no write access to ${repo.fullName}.")
        val subdir = cleanSubdir(subdirIn)
        var branch = branchIn.trim().ifEmpty { repo.defaultBranch }
        checkBranch(branch)
        val owner = repo.owner
        val name = repo.name

        progress("Reading ${repo.fullName} on GitHub...", 0, 0)
        var empty = false
        var newBranch = false
        var baseCommit: String? = null
        try {
            baseCommit = api.branchSha(owner, name, branch)
            if (baseCommit == null) {
                if (branch == repo.defaultBranch) {
                    if (!api.hasAnyBranch(owner, name)) empty = true
                    else throw GhException("Branch $branch was not found in ${repo.fullName}.")
                } else {
                    newBranch = true
                    baseCommit = api.branchSha(owner, name, repo.defaultBranch)
                        ?: throw GhException("Default branch ${repo.defaultBranch} was not found in ${repo.fullName}.")
                }
            }
        } catch (e: EmptyRepoException) {
            empty = true
        }
        if (empty) {
            // the first commit always goes to the default branch
            branch = repo.defaultBranch
            newBranch = false
            baseCommit = null
        }
        check()

        var baseTree: String? = null
        val remote = HashMap<String, RemoteEntry>()
        if (!empty) {
            baseTree = api.commitTree(owner, name, baseCommit!!)
            val (entries, truncated) = api.tree(owner, name, baseTree)
            if (truncated) throw GhException("The repository has too many files to compare (more than 100,000).")
            for (e in entries) if (e.type == "blob") remote[e.path] = e
        }
        check()

        progress("Reading the folder...", 0, 0)
        val scan = LocalScanner.scan(root, isCancelled, ignore) { progress("Reading the folder...", it, 0) }
        val skipped = ArrayList(scan.skipped)
        val prefix = if (subdir.isEmpty()) "" else "$subdir/"

        val added = ArrayList<Change>()
        val changed = ArrayList<Change>()
        var unchanged = 0
        val localPaths = HashSet<String>()
        var bytes = 0L
        var done = 0
        val protected = HashSet(scan.protected)
        for (lf in scan.files) {
            check()
            done++
            if (done % 20 == 0) progress("Comparing files...", done, scan.files.size)
            val path = prefix + lf.rel
            val r = remote[path]
            when {
                r == null -> {
                    added.add(Change(path, lf, "100644"))
                    localPaths.add(path)
                    bytes += lf.size
                }
                r.size != lf.size -> {
                    changed.add(Change(path, lf, keepMode(r.mode)))
                    localPaths.add(path)
                    bytes += lf.size
                }
                else -> {
                    val sha = try {
                        LocalScanner.gitBlobSha(lf.file, lf.size)
                    } catch (e: java.io.IOException) {
                        null
                    }
                    if (sha == null) {
                        skipped.add("Cannot read: ${lf.rel}")
                        protected.add(lf.rel)
                        continue
                    }
                    localPaths.add(path)
                    bytes += lf.size
                    if (sha == r.sha) unchanged++ else changed.add(Change(path, lf, keepMode(r.mode)))
                }
            }
        }

        val deleted = ArrayList<String>()
        var kept = 0
        if (mode == PushMode.MIRROR) {
            for (p in remote.keys) {
                if (p !in localPaths && (prefix.isEmpty() || p.startsWith(prefix))) {
                    if (LocalScanner.isProtected(p.substring(prefix.length), protected)) kept++ else deleted.add(p)
                }
            }
            deleted.sort()
        }

        val sensitive = ArrayList<String>()
        val big = ArrayList<String>()
        for (ch in added + changed) {
            if (SensitiveFiles.isSensitive(ch.local.file.name)) sensitive.add(ch.local.rel)
            if (ch.local.size > BIG_FILE) big.add(ch.local.rel)
        }
        sensitive.sort()
        big.sort()

        return PushPlan(
            repo, branch, subdir, mode, newBranch, empty, baseCommit, baseTree,
            added, changed, deleted, unchanged, skipped, scan.files.size, bytes, remote.size,
            scan.ignoredCount, scan.ignoredList, sensitive, big, root.absolutePath, kept
        )
    }

    private fun keepMode(old: String) = if (old == "100755") "100755" else "100644"

    /** Does the push described by [plan]: one commit with all new / changed files (and deletions), then moves the branch. */
    fun execute(plan: PushPlan, message: String, progress: (String, Int, Int) -> Unit): PushResult {
        if (plan.isEmpty) throw GhException("Nothing to push: the repository already matches the folder.")
        val owner = plan.repo.owner
        val name = plan.repo.name
        val msg = message.trim().ifEmpty { "Update from Filezy" }

        var baseCommit = plan.baseCommit
        var baseTree = plan.baseTree
        var todo: List<Change> = plan.added + plan.changed
        var bootstrapped = false

        if (plan.emptyRepo) {
            val first = todo.minByOrNull { it.local.size } ?: throw GhException("The repository is empty and the folder has no files.")
            if (first.local.size > BOOTSTRAP_MAX) {
                throw GhException(
                    "${plan.repo.fullName} is empty on GitHub. Create a README there first " +
                        "(a file over 10 MB cannot start an empty repository), then push again."
                )
            }
            progress("Starting the empty repository...", 0, 0)
            val bytes = first.local.file.readBytes()
            if (bytes.size.toLong() != first.local.size) throw GhException("${first.local.file.name} changed while it was being read")
            val (c, t) = api.putFile(owner, name, first.path, msg, bytes)
            baseCommit = c
            baseTree = t
            bootstrapped = true
            todo = todo.filter { it !== first }
        }

        // Small text files travel inside the tree request (no request per file); everything else is uploaded as a blob,
        // four at a time. This is what keeps a push of many files fast.
        val lines = ArrayList<TreeChange>()
        val expected = HashMap<String, String>() // path -> sha git must have computed for an inline file
        val blobs = ArrayList<Change>()
        for (ch in todo) {
            check()
            var text: String? = null
            if (ch.local.size in 1..INLINE_MAX) {
                val bytes = try {
                    ch.local.file.readBytes()
                } catch (e: java.io.IOException) {
                    null
                }
                if (bytes != null && bytes.size.toLong() == ch.local.size) {
                    text = asText(bytes)
                    if (text != null) expected[ch.path] = LocalScanner.gitBlobSha(bytes)
                }
            }
            if (text != null) lines.add(TreeChange(ch.path, ch.mode, null, text)) else blobs.add(ch)
        }
        var done = lines.size
        progress("Uploading files...", done, todo.size)
        uploadBlobs(owner, name, blobs) { ch, sha ->
            lines.add(TreeChange(ch.path, ch.mode, sha))
            done++
            progress("Uploading ${ch.local.rel}", done, todo.size)
        }
        check()
        for (p in plan.deleted) lines.add(TreeChange(p, "100644", null))

        if (lines.isEmpty()) {
            // only the bootstrap commit was needed
            return PushResult(baseCommit!!, commitUrl(plan, baseCommit), 1, 0)
        }

        progress("Creating the commit...", todo.size, todo.size)
        var tree = baseTree
        var i = 0
        while (i < lines.size) {
            check()
            var end = i
            var bytes = 0L
            while (end < lines.size && end - i < TREE_CHUNK && (end == i || bytes < TREE_CHUNK_BYTES)) {
                bytes += (lines[end].content?.length ?: 0) * 2L
                end++
            }
            tree = api.createTree(owner, name, tree, lines.subList(i, end))
            i = end
        }
        val bad = verifyInline(plan, tree!!, expected)
        if (bad.isNotEmpty()) {
            // GitHub did not store an inline file byte-for-byte: send exactly those files again as blobs (base64 = exact bytes)
            progress("Re-uploading ${bad.size} file(s) exactly as they are on disk...", todo.size, todo.size)
            val badSet = bad.toSet()
            val redo = todo.filter { it.path in badSet }
            val fix = ArrayList<TreeChange>()
            var redone = 0
            uploadBlobs(owner, name, redo) { ch, sha ->
                fix.add(TreeChange(ch.path, ch.mode, sha))
                redone++
                progress("Re-uploading ${ch.local.rel}", redone, redo.size)
            }
            check()
            tree = api.createTree(owner, name, tree, fix)
            val still = verifyInline(plan, tree!!, expected.filterKeys { it in badSet })
            if (still.isNotEmpty()) {
                throw GhException("GitHub stored different content for ${still.first()}. Nothing was changed on the branch; please try again.")
            }
        }
        val commit = api.createCommit(owner, name, msg, tree!!, baseCommit)
        check()
        progress("Updating branch ${plan.branch}...", todo.size, todo.size)
        try {
            if (plan.newBranch) api.createBranch(owner, name, plan.branch, commit)
            else api.updateBranch(owner, name, plan.branch, commit)
        } catch (e: GhException) {
            if (e.status == 422 && !plan.newBranch) {
                throw GhException("The branch ${plan.branch} changed on GitHub while pushing. Nothing was changed; press Check again and push again.", 422)
            }
            throw e
        }
        return PushResult(commit, commitUrl(plan, commit), todo.size + (if (bootstrapped) 1 else 0), plan.deleted.size)
    }

    /** The text of [bytes] when it is valid UTF-8 without NUL (so it can be sent inline), else null. */
    private fun asText(bytes: ByteArray): String? {
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val s = try {
            dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            return null
        }
        return if (s.indexOf('\u0000') >= 0) null else s
    }

    private fun uploadBlobs(owner: String, repo: String, list: List<Change>, onDone: (Change, String) -> Unit) {
        if (list.isEmpty()) return
        val pool = Executors.newFixedThreadPool(minOf(UPLOAD_THREADS, list.size))
        try {
            val cs = ExecutorCompletionService<Pair<Change, String>>(pool)
            for (ch in list) cs.submit { Pair(ch, api.createBlob(repo = repo, owner = owner, file = ch.local.file, size = ch.local.size)) }
            for (n in list.indices) {
                check()
                val r = try {
                    cs.take().get()
                } catch (e: ExecutionException) {
                    val c = e.cause
                    throw if (c is GhException || c is GhCancelled) c else GhException("Upload failed: ${c?.message ?: e.message}")
                }
                onDone(r.first, r.second)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Asks GitHub for the new tree and checks that every inline text file got exactly the content git would store
     * (same sha). Returns the paths that did not match (the caller re-uploads them as blobs); empty when all is well.
     * Skipped (empty result) for huge repositories.
     */
    private fun verifyInline(plan: PushPlan, tree: String, expected: Map<String, String>): List<String> {
        if (expected.isEmpty() || plan.remoteCount + expected.size > VERIFY_MAX_ENTRIES) return emptyList()
        check()
        val (entries, truncated) = api.tree(plan.repo.owner, plan.repo.name, tree)
        if (truncated) return emptyList()
        val actual = HashMap<String, String>()
        for (e in entries) actual[e.path] = e.sha
        return expected.filter { (path, sha) -> actual[path] != sha }.keys.toList()
    }

    private fun commitUrl(plan: PushPlan, sha: String) = plan.repo.htmlUrl.trimEnd('/') + "/commit/" + sha
}
