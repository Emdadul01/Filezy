package com.filezy.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.filezy.app.github.PushStore
import com.filezy.app.github.TokenStore
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * First screen of "Push folder to GitHub": the list of saved projects (name + folder on the phone + repository).
 * Tap a project to push it, "New project" to add one. The detailed push screen ([GitHubPushActivity]) opens from here.
 * When it is opened from a folder (EXTRA_FOLDER), the projects of that folder come first and the folder can also be
 * pushed once without saving a project.
 */
class GitHubProjectsActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FOLDER = "folder"
    }

    private class Holder(v: View) : RecyclerView.ViewHolder(v) {
        val name: TextView = v.findViewById(R.id.ghjName)
        val folder: TextView = v.findViewById(R.id.ghjFolder)
        val repo: TextView = v.findViewById(R.id.ghjRepo)
        val menu: TextView = v.findViewById(R.id.ghjMenu)
    }

    private var items: List<PushStore.Project> = emptyList()
    private var givenFolder: String? = null
    private lateinit var empty: TextView
    private lateinit var account: TextView

    private val adapter = object : RecyclerView.Adapter<Holder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_gh_project, parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(h: Holder, position: Int) {
            val p = items[position]
            h.name.text = p.name
            h.folder.text = p.folder
            val sb = StringBuilder("\u2192  ").append(p.repo)
            sb.append("  \u00B7  ").append(p.branch.ifEmpty { getString(R.string.gh_project_default_branch) })
            if (p.subdir.isNotEmpty()) sb.append("  \u00B7  ").append(p.subdir).append('/')
            val ago = GitHubRepoPicker.agoMs(p.lastPush)
            if (ago.isNotEmpty()) sb.append("  \u00B7  ").append(ago)
            h.repo.text = sb.toString()
            h.itemView.setOnClickListener {
                startActivity(
                    Intent(this@GitHubProjectsActivity, GitHubPushActivity::class.java)
                        .putExtra(GitHubPushActivity.EXTRA_PROJECT, p.id)
                )
            }
            h.menu.setOnClickListener { anchor ->
                val pm = PopupMenu(this@GitHubProjectsActivity, anchor)
                pm.menu.add(0, 1, 0, R.string.gh_project_rename)
                pm.menu.add(0, 2, 1, R.string.gh_project_delete)
                pm.setOnMenuItemClickListener { m ->
                    if (m.itemId == 1) rename(p) else confirmDelete(p)
                    true
                }
                pm.show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
        setContentView(R.layout.activity_gh_projects)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_github)

        empty = findViewById(R.id.ghjEmpty)
        account = findViewById(R.id.ghjAccount)
        val list: RecyclerView = findViewById(R.id.ghjList)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter

        givenFolder = intent.getStringExtra(EXTRA_FOLDER)
        val banner: TextView = findViewById(R.id.ghjBanner)
        val pushOnce: Button = findViewById(R.id.ghjPushOnce)
        val f = givenFolder
        if (f != null) {
            banner.text = getString(R.string.gh_folder_banner, f)
            banner.visibility = View.VISIBLE
            pushOnce.visibility = View.VISIBLE
            pushOnce.setOnClickListener {
                startActivity(
                    Intent(this, GitHubPushActivity::class.java).putExtra(GitHubPushActivity.EXTRA_FOLDER, f)
                )
            }
        }
        findViewById<Button>(R.id.ghjNew).setOnClickListener {
            val i = Intent(this, GitHubPushActivity::class.java).putExtra(GitHubPushActivity.EXTRA_NEW_PROJECT, true)
            if (f != null) i.putExtra(GitHubPushActivity.EXTRA_FOLDER, f)
            startActivity(i)
        }
    }

    override fun onResume() {
        super.onResume()
        val signedIn = TokenStore.token(this) != null
        account.text = if (signedIn) {
            getString(R.string.gh_signed_in_as, TokenStore.login(this).ifEmpty { "GitHub" })
        } else {
            getString(R.string.gh_not_signed_in_hint)
        }
        load()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun load() {
        val f = givenFolder
        items = PushStore.projects(this).sortedWith(
            compareBy<PushStore.Project>({ if (f != null && it.folder == f) 0 else 1 })
                .thenByDescending { it.lastPush }
                .thenBy { it.name.lowercase() }
        )
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun rename(p: PushStore.Project) {
        val input = EditText(this)
        input.setSingleLine()
        input.setText(p.name)
        input.setSelection(input.text.length)
        val box = LinearLayout(this)
        box.setPadding((20 * resources.displayMetrics.density).toInt(), 16, (20 * resources.displayMetrics.density).toInt(), 0)
        box.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.gh_project_name_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = input.text.toString().trim()
                if (n.isNotEmpty()) {
                    PushStore.saveProject(this, PushStore.Project(p.id, n, p.folder, p.repo, p.branch, p.subdir, p.mode, p.lastPush))
                    load()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(p: PushStore.Project) {
        MaterialAlertDialogBuilder(this)
            .setTitle(p.name)
            .setMessage(R.string.gh_project_delete_ask)
            .setPositiveButton(R.string.gh_project_delete) { _, _ ->
                PushStore.deleteProject(this, p.id)
                if (Prefs(this).ghProject == p.id) Prefs(this).ghProject = ""
                load()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}
