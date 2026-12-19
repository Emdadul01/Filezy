package com.filezy.app.github

import android.content.Context

/**
 * Small notebook of the GitHub push screen (no secrets in here, the token lives in [TokenStore]):
 *  - which folder / branch / sub-folder / mode was last used for each repository ("links"),
 *  - the person's own ignore rules for each folder,
 *  - the list of the last pushes.
 */
object PushStore {
    private const val FILE = "filezy_github_data"
    private const val KEY_LINKS = "links"
    private const val KEY_HISTORY = "history"
    private const val KEY_PROJECTS = "projects"
    private const val RULES_PREFIX = "rules:"
    private const val MAX_HISTORY = 40
    private const val MAX_LINKS = 60

    class Link(val folder: String, val branch: String, val subdir: String, val mode: Int, val time: Long)

    /** A saved "folder -> repository" pair with a name, for example "apk build". */
    class Project(
        val id: String,
        val name: String,
        val folder: String,
        val repo: String,
        val branch: String,
        val subdir: String,
        val mode: Int,
        val lastPush: Long
    )

    class Entry(
        val time: Long,
        val repo: String,
        val branch: String,
        val sha: String,
        val url: String,
        val uploaded: Int,
        val deleted: Int,
        val folder: String
    )

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun readMap(ctx: Context, key: String): Map<String, Any?> {
        val text = sp(ctx).getString(key, null) ?: return emptyMap()
        return try {
            MiniJson.parse(text).jMap()
        } catch (e: IllegalArgumentException) {
            emptyMap()
        }
    }

    // ---------------------------------------------------------------- repository -> folder

    @Synchronized
    fun link(ctx: Context, repoFull: String): Link? {
        val m = readMap(ctx, KEY_LINKS)[repoFull].jMap()
        if (m.isEmpty()) return null
        return Link(m.jStr("folder"), m.jStr("branch"), m.jStr("subdir"), m.jLong("mode").toInt(), m.jLong("time"))
    }

    @Synchronized
    fun saveLink(ctx: Context, repoFull: String, link: Link) {
        val all = LinkedHashMap<String, Any?>(readMap(ctx, KEY_LINKS))
        all.remove(repoFull)
        all[repoFull] = mapOf(
            "folder" to link.folder, "branch" to link.branch, "subdir" to link.subdir,
            "mode" to link.mode, "time" to link.time
        )
        while (all.size > MAX_LINKS) all.remove(all.keys.first())
        sp(ctx).edit().putString(KEY_LINKS, MiniJson.write(all)).apply()
    }

    // ---------------------------------------------------------------- ignore rules of a folder

    @Synchronized
    fun rules(ctx: Context, folder: String): String = sp(ctx).getString(RULES_PREFIX + folder, "") ?: ""

    @Synchronized
    fun saveRules(ctx: Context, folder: String, text: String) {
        val e = sp(ctx).edit()
        if (text.isBlank()) e.remove(RULES_PREFIX + folder) else e.putString(RULES_PREFIX + folder, text)
        e.apply()
    }

    // ---------------------------------------------------------------- history

    @Synchronized
    fun history(ctx: Context): List<Entry> {
        val text = sp(ctx).getString(KEY_HISTORY, null) ?: return emptyList()
        val list = try {
            MiniJson.parse(text).jList()
        } catch (e: IllegalArgumentException) {
            return emptyList()
        }
        return list.map {
            val m = it.jMap()
            Entry(
                m.jLong("time"), m.jStr("repo"), m.jStr("branch"), m.jStr("sha"), m.jStr("url"),
                m.jLong("uploaded").toInt(), m.jLong("deleted").toInt(), m.jStr("folder")
            )
        }
    }

    @Synchronized
    fun addHistory(ctx: Context, e: Entry) {
        val all = ArrayList<Entry>(history(ctx))
        all.add(0, e)
        while (all.size > MAX_HISTORY) all.removeAt(all.size - 1)
        val json = all.map {
            mapOf(
                "time" to it.time, "repo" to it.repo, "branch" to it.branch, "sha" to it.sha, "url" to it.url,
                "uploaded" to it.uploaded, "deleted" to it.deleted, "folder" to it.folder
            )
        }
        sp(ctx).edit().putString(KEY_HISTORY, MiniJson.write(json)).apply()
    }

    @Synchronized
    fun clearHistory(ctx: Context) {
        sp(ctx).edit().remove(KEY_HISTORY).apply()
    }

    // ---------------------------------------------------------------- projects

    @Synchronized
    fun projects(ctx: Context): List<Project> {
        val text = sp(ctx).getString(KEY_PROJECTS, null) ?: return emptyList()
        val list = try {
            MiniJson.parse(text).jList()
        } catch (e: IllegalArgumentException) {
            return emptyList()
        }
        return list.map {
            val m = it.jMap()
            Project(
                m.jStr("id"), m.jStr("name"), m.jStr("folder"), m.jStr("repo"), m.jStr("branch"),
                m.jStr("subdir"), m.jLong("mode").toInt(), m.jLong("lastPush")
            )
        }.filter { it.id.isNotEmpty() }
    }

    private fun writeProjects(ctx: Context, all: List<Project>) {
        val json = all.map {
            mapOf(
                "id" to it.id, "name" to it.name, "folder" to it.folder, "repo" to it.repo, "branch" to it.branch,
                "subdir" to it.subdir, "mode" to it.mode, "lastPush" to it.lastPush
            )
        }
        sp(ctx).edit().putString(KEY_PROJECTS, MiniJson.write(json)).apply()
    }

    /** Adds the project, or replaces the one with the same id. */
    @Synchronized
    fun saveProject(ctx: Context, p: Project) {
        val all = ArrayList<Project>(projects(ctx))
        val i = all.indexOfFirst { it.id == p.id }
        if (i >= 0) all[i] = p else all.add(p)
        writeProjects(ctx, all)
    }

    @Synchronized
    fun deleteProject(ctx: Context, id: String) {
        writeProjects(ctx, projects(ctx).filter { it.id != id })
    }

    /** After a push: the projects with this folder and repository remember the time and the settings that were used. */
    @Synchronized
    fun touchProject(ctx: Context, folder: String, repo: String, branch: String, subdir: String, mode: Int, time: Long) {
        val all = projects(ctx)
        if (all.none { it.folder == folder && it.repo == repo }) return
        writeProjects(ctx, all.map {
            if (it.folder == folder && it.repo == repo) Project(it.id, it.name, it.folder, it.repo, branch, subdir, mode, time) else it
        })
    }
}
