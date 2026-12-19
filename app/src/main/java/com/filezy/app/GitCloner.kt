package com.filezy.app

import android.content.Context
import com.filezy.app.github.TokenStore
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.dircache.DirCacheCheckout
import org.eclipse.jgit.transport.CredentialsProvider
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.io.IOException

/** Data kept with a clone job so a failed sign-in can be asked for and the clone started again. */
class CloneMeta(val url: String, val dest: File, val user: String?, val pass: String?)

/** What a finished clone did, for the message at the end. */
class CloneResult(val branch: String, val commit: String, val files: Int, val empty: Boolean)

/**
 * "git clone <url> <folder>" without a terminal. Works like the command: the repository goes into the folder you name
 * (or the repository name), with the full history and a .git folder. Uses the JGit library over https.
 * Not supported: ssh:// addresses, Git LFS files (stay as small pointer files) and submodules (left empty).
 */
object GitCloner {

    /** "https://host/user/repo.git" -> "repo", like git does. */
    fun repoNameFromUrl(url: String): String {
        var u = url.trim().trimEnd('/')
        if (u.endsWith(".git")) u = u.substring(0, u.length - 4)
        val name = u.substringAfterLast('/').substringAfterLast(':').substringBefore('?').substringBefore('#')
        return name.ifEmpty { "repo" }
    }

    /** Adds https:// when the address was typed without it ("github.com/user/repo"). Returns null for unusable text. */
    fun normalizeUrl(input: String): String? {
        val t = input.trim()
        if (t.isEmpty() || t.contains(' ')) return null
        val low = t.lowercase()
        if (low.startsWith("https://") || low.startsWith("http://") || low.startsWith("git://")) return t
        if (low.startsWith("ssh://") || low.startsWith("git@")) return t   // reported as unsupported when cloning
        if (low.startsWith("file://")) return null
        if (t.contains('.') && t.contains('/')) return "https://$t"
        return null
    }

    /** A folder name must be one plain name: no slash, no "..". */
    fun validFolderName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && !name.contains('/') && !name.contains('\\') && !name.contains('\u0000')

    fun looksLikeGitUrl(text: String?): Boolean {
        val t = text?.trim() ?: return false
        if (t.isEmpty() || t.length > 300 || t.contains(' ') || t.contains('\n')) return false
        val low = t.lowercase()
        return (low.startsWith("https://") || low.startsWith("http://")) && (low.endsWith(".git") || low.contains("github.com/") ||
            low.contains("gitlab.com/") || low.contains("bitbucket.org/") || low.contains("codeberg.org/"))
    }

    /** True when the error text means "the server wants a user name / token". */
    fun isAuthError(t: Throwable): Boolean {
        var e: Throwable? = t
        var depth = 0
        while (e != null && depth++ < 6) {
            val m = (e.message ?: "").lowercase()
            if (m.contains("authentication is required") || m.contains("not authorized") || m.contains("authentication failed") ||
                m.contains("401") || m.contains("403") || m.contains("invalid credentials")
            ) return true
            e = e.cause
        }
        return false
    }

    private class Monitor(val job: Job) : ProgressMonitor {
        private var title = ""
        private var total = 0
        private var done = 0

        override fun start(totalTasks: Int) {}

        override fun beginTask(title: String, totalWork: Int) {
            this.title = title
            total = totalWork
            done = 0
            job.report(title, 0, total.toLong())
        }

        override fun update(completed: Int) {
            done += completed
            job.report(title, done.toLong(), total.toLong())
        }

        override fun endTask() {}

        override fun isCancelled(): Boolean = job.cancelled
    }

    /**
     * Clones [url] into [dest] (a folder that does not exist yet, or is empty). On any failure what was created is removed.
     * Must run on a worker thread.
     */
    fun clone(ctx: Context, url: String, dest: File, user: String?, pass: String?, job: Job): CloneResult {
        val low = url.lowercase()
        if (low.startsWith("ssh://") || low.startsWith("git@")) {
            throw IOException(ctx.getString(R.string.git_ssh_unsupported))
        }
        // JGit looks for the user's git settings in the home folder, which Android does not have
        System.setProperty("user.home", ctx.filesDir.absolutePath)

        if (dest.exists()) {
            val kids = dest.list()
            if (!dest.isDirectory || (kids != null && kids.isNotEmpty())) {
                throw IOException(ctx.getString(R.string.git_dest_exists, dest.name))
            }
        }
        val created = !dest.exists()
        if (created && !dest.mkdirs()) throw IOException(ctx.getString(R.string.git_dest_cannot, dest.absolutePath))

        var git: Git? = null
        try {
            val cp = credentials(ctx, url, user, pass)
            job.report(ctx.getString(R.string.git_connecting), 0, -1)
            git = Git.init().setDirectory(dest).call()
            val repo = git.repository
            // SD cards and the shared storage cannot hold symbolic links: they are written as small files instead
            val cfg = repo.config
            cfg.setBoolean("core", null, "symlinks", false)
            cfg.setBoolean("core", null, "filemode", false)
            cfg.setString("remote", "origin", "url", url)
            cfg.setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*")
            cfg.save()

            val fetch = git.fetch().setRemote("origin").setProgressMonitor(Monitor(job))
            if (cp != null) fetch.setCredentialsProvider(cp)
            val res = fetch.call()
            job.check()

            val head = res.getAdvertisedRef(Constants.HEAD)
            if (head == null || head.objectId == null) {
                // an empty repository: nothing to check out (git prints a warning here too)
                return CloneResult("", "", 0, true)
            }
            var branch = ""
            if (head.isSymbolic) branch = head.target.name.removePrefix(Constants.R_HEADS)
            if (branch.isEmpty()) {
                val same = res.advertisedRefs.filter { it.name.startsWith(Constants.R_HEADS) && it.objectId == head.objectId }
                branch = (same.firstOrNull { it.name == Constants.R_HEADS + "main" }
                    ?: same.firstOrNull { it.name == Constants.R_HEADS + "master" }
                    ?: same.firstOrNull())?.name?.removePrefix(Constants.R_HEADS) ?: "main"
            }

            val remoteRef = repo.exactRef(Constants.R_REMOTES + "origin/" + branch)
                ?: throw IOException(ctx.getString(R.string.git_no_branch, branch))
            val result = RevWalk(repo).use { walk ->
                val commit = walk.parseCommit(remoteRef.objectId)
                val local = repo.updateRef(Constants.R_HEADS + branch)
                local.setNewObjectId(commit)
                local.update()
                repo.updateRef(Constants.HEAD).link(Constants.R_HEADS + branch)
                job.report(ctx.getString(R.string.git_checkout), 0, -1)
                job.check()
                val co = DirCacheCheckout(repo, repo.lockDirCache(), commit.tree)
                co.checkout()
                cfg.setString("branch", branch, "remote", "origin")
                cfg.setString("branch", branch, "merge", Constants.R_HEADS + branch)
                cfg.save()
                CloneResult(branch, commit.name().substring(0, 7), countFiles(dest), false)
            }
            return result
        } catch (t: Throwable) {
            try {
                git?.close()
            } catch (e: Exception) {
                // ignore
            }
            git = null
            if (created) dest.deleteRecursively() else dest.listFiles()?.forEach { it.deleteRecursively() }
            if (job.cancelled) throw CancelledException()
            throw t
        } finally {
            try {
                git?.close()
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun credentials(ctx: Context, url: String, user: String?, pass: String?): CredentialsProvider? {
        if (!pass.isNullOrEmpty()) {
            return UsernamePasswordCredentialsProvider(if (user.isNullOrEmpty()) pass else user, if (user.isNullOrEmpty()) "" else pass)
        }
        // signed in to GitHub in Filezy: use that for github.com addresses (private repositories work too)
        if (url.lowercase().contains("github.com")) {
            val token = TokenStore.token(ctx)
            if (!token.isNullOrEmpty()) return UsernamePasswordCredentialsProvider("x-access-token", token)
        }
        return null
    }

    private fun countFiles(dir: File): Int {
        var n = 0
        val stack = ArrayDeque<File>()
        stack.add(dir)
        while (stack.isNotEmpty()) {
            val d = stack.removeLast()
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                if (k.name == ".git" && d == dir) continue
                if (k.isDirectory) stack.add(k) else n++
            }
        }
        return n
    }
}
