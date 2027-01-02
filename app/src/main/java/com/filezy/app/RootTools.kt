package com.filezy.app

import android.app.Activity
import android.app.AlertDialog
import android.text.Editable
import android.text.TextWatcher
import android.widget.*
import kotlin.concurrent.thread

object RootTools {
    private fun toast(a: Activity, s: String) = Toast.makeText(a, s, Toast.LENGTH_LONG).show()

    private fun sh(a: Activity, cmd: String, secs: Long = 60L, done: (Int, String) -> Unit) = thread {
        val (c, o) = RootShell.run(cmd, secs)
        a.runOnUiThread { if (!a.isDestroyed) done(c, o) }
    }

    /** Searchable list; tap a row when onPick is given. */
    private fun list(a: Activity, title: String, rows: List<String>, refresh: (() -> Unit)? = null, onPick: ((String) -> Unit)? = null) {
        val adapter = ArrayAdapter(a, android.R.layout.simple_list_item_1, ArrayList(rows))
        val search = EditText(a).apply { hint = "Search (${rows.size})"; setSingleLine() }
        val view = ListView(a).apply {
            this.adapter = adapter
            isFastScrollEnabled = true
            setOnItemClickListener { _, _, i, _ -> adapter.getItem(i)?.let { onPick?.invoke(it) } }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.clear()
                adapter.addAll(rows.filter { it.contains(s.toString(), true) })
            }
        })
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; addView(search); addView(view) }
        val b = AlertDialog.Builder(a).setTitle(title).setView(box).setPositiveButton(android.R.string.ok, null)
        if (refresh != null) b.setNeutralButton("Refresh") { _, _ -> refresh() }
        b.show()
    }

    fun logcat(a: Activity) {
        sh(a, "logcat -d -t 1500 -v time") { c, o ->
            if (c != 0) toast(a, "Root lagbe: $o")
            else list(a, "Logcat", o.lines().asReversed().filter { it.isNotBlank() }, { logcat(a) }) { msg ->
                AlertDialog.Builder(a).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    fun modules(a: Activity) {
        sh(a, "cat /proc/modules") { c, o ->
            val rows = o.lines().filter { it.isNotBlank() }.map { it.substringBefore(' ') }
            if (c != 0) toast(a, "Root lagbe: $o")
            else if (rows.isEmpty()) toast(a, "Kono loadable module nai")
            else list(a, "Kernel modules", rows) { name ->
                val q = RootShell.q(name)
                sh(a, "grep -w ^$q /proc/modules; modinfo $q 2>&1") { _, info ->
                    AlertDialog.Builder(a).setTitle(name).setMessage(info).setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
    }

    fun partitions(a: Activity) {
        sh(a, "for p in /dev/block/by-name/*; do echo \"\${p##*/} \$(blockdev --getsize64 \$p)\"; done") { c, o ->
            val rows = o.lines().mapNotNull {
                val s = it.trim().split(' ')
                val bytes = s.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
                "${s[0]}  (${android.text.format.Formatter.formatFileSize(a, bytes)})"
            }
            if (c != 0 || rows.isEmpty()) toast(a, "Partition pawa jay nai, root check koro: $o")
            else list(a, "Partitions (tap = backup)", rows) { backup(a, it.substringBefore(' ')) }
        }
    }

    private fun backup(a: Activity, name: String) {
        if (name == "userdata") return toast(a, "userdata onek boro, eta ekhane backup hoy na")
        AlertDialog.Builder(a).setTitle("Backup $name?")
            .setMessage("/sdcard/Filezy/partitions/ e $name.img hisebe save hobe.")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Backup") { _, _ ->
                toast(a, "Backup cholche...")
                val out = "/sdcard/Filezy/partitions/${name}_${System.currentTimeMillis()}.img"
                val t = RootShell.q("$out.part")
                sh(a, "mkdir -p /sdcard/Filezy/partitions && dd if=${RootShell.q("/dev/block/by-name/$name")} of=$t bs=4M && mv $t ${RootShell.q(out)} || { rm -f $t; false; }", 3600L) { c, o ->
                    toast(a, if (c == 0) "Saved: $out" else "Failed: $o")
                }
            }.show()
    }

    private val critical = setOf("android", "com.android.systemui", "com.android.settings", "com.android.phone",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller", "com.android.shell")

    private fun guarded(a: Activity, pkg: String) =
        (pkg in critical || pkg == a.packageName).also { if (it) toast(a, "Eta critical app, haat dewa jabe na") }

    private fun pm(a: Activity, cmd: String) {
        sh(a, cmd) { c, o -> toast(a, if (c == 0) o.ifBlank { "Done" } else "Failed: $o") }
    }

    fun toggleFreeze(a: Activity, pkg: String, enabled: Boolean) {
        if (enabled && guarded(a, pkg)) return
        pm(a, "pm ${if (enabled) "disable-user --user 0" else "enable"} ${RootShell.q(pkg)}")
    }

    fun debloat(a: Activity, pkg: String) {
        if (guarded(a, pkg)) return
        AlertDialog.Builder(a).setTitle("Debloat $pkg?")
            .setMessage("Ei user theke remove hobe. System app vul remove korle bootloop hote pare.\n\nPhire anar command (root terminal):\ncmd package install-existing $pkg")
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton("Remove") { _, _ -> pm(a, "pm uninstall -k --user 0 ${RootShell.q(pkg)}") }
            .show()
    }
}
