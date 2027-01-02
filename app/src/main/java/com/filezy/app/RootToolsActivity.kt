package com.filezy.app

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Root utilities: permissions, partition backup, freeze/debloat, logcat, kernel modules. */
class RootToolsActivity : PlainActivity() {
    private var rows = listOf<String>()
    private var shown = listOf<String>()
    private var tap: (String) -> Unit = {}
    private var job = 0
    private lateinit var search: EditText
    private lateinit var actions: LinearLayout
    private lateinit var adapter: ArrayAdapter<String>
    private val out get() = File(Environment.getExternalStorageDirectory(), "Filezy")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Root tools"
        val tabs = LinearLayout(this)
        listOf("chmod" to ::askDir, "Partitions" to ::partitions, "Apps" to ::apps,
            "Logcat" to { logcat("*:V") }, "Modules" to ::modules).forEach { (n, f) -> tabs.addView(button(n) { f() }) }
        actions = LinearLayout(this)
        search = EditText(this).apply { hint = "Filter"; setSingleLine() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, ArrayList()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply {
                    textSize = 12f
                    typeface = android.graphics.Typeface.MONOSPACE
                }
        }
        val list = ListView(this).apply {
            adapter = this@RootToolsActivity.adapter
            setOnItemClickListener { _, _, i, _ -> shown.getOrNull(i)?.let { tap(it) } }
        }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            addView(HorizontalScrollView(context).apply { addView(tabs) })
            addView(actions)
            addView(search)
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        })
    }

    private fun button(name: String, f: () -> Unit) = Button(this).apply { text = name; setOnClickListener { f() } }

    private fun filter() {
        shown = rows.filter { it.contains(search.text, ignoreCase = true) }
        adapter.clear()
        adapter.addAll(shown)
    }

    private fun show(list: List<String>, onTap: (String) -> Unit) {
        rows = list
        tap = onTap
        filter()
    }

    private fun screen(name: String) {
        job++
        actions.removeAllViews()
        search.setText("")
        supportActionBar?.subtitle = name
        show(emptyList()) {}
    }

    /** Runs a root command off the UI thread. [done] gets the exit code and output. */
    private fun sh(cmd: String, done: (Int, String) -> Unit) {
        toast("Working…")
        thread {
            val (code, text) = RootShell.run(cmd)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (code == -1 && text.isEmpty()) showMessage("Root needed", RootShell.lastError)
                else done(code, text)
            }
        }
    }

    /** Like [sh] for screen loading: drops the result if the user already switched tabs. */
    private fun load(cmd: String, done: (String) -> Unit) {
        val mine = job
        sh(cmd) { _, text -> if (mine == job) done(text) }
    }

    private fun confirm(title: String, message: String, yes: () -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title).setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ -> yes() }.show()
    }

    private fun result(code: Int, text: String) =
        showMessage(if (code == 0) "Done" else "Failed", text.trim().ifEmpty { "exit code $code" })

    // ---- chmod / chown ----
    private fun askDir() {
        val box = EditText(this).apply { setText(Environment.getExternalStorageDirectory().path) }
        MaterialAlertDialogBuilder(this).setTitle("Folder path").setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ -> perms(box.text.toString()) }.show()
    }

    private fun perms(dir: String) {
        screen(dir)
        actions.addView(button("Up") { perms(File(dir).parent ?: "/") })
        val d = RootShell.q(dir.trimEnd('/'))
        val self = RootShell.q(dir)
        load("stat -c '%a|%U:%G|%F|%n' $self $d/* $d/.[!.]* 2>/dev/null") { text ->
            show(text.lines().filter { it.count { c -> c == '|' } >= 3 }.map {
                val p = it.split("|", limit = 4)
                "${p[0]}  ${p[1]}  ${if (p[2] == "directory") "[DIR] " else ""}\n${p[3]}"
            }) { edit(it, dir) }
        }
    }

    private fun edit(row: String, dir: String) {
        val path = row.substringAfter('\n')
        val old = row.substringBefore('\n').split("  ")
        val mode = EditText(this).apply { setText(old[0]); hint = "Mode, e.g. 755" }
        val owner = EditText(this).apply { setText(old[1]); hint = "owner:group" }
        val deep = CheckBox(this).apply { text = "Recursive" }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            addView(mode); addView(owner); addView(deep)
        }
        val dialog = MaterialAlertDialogBuilder(this).setTitle(File(path).name).setView(box)
            .setPositiveButton("Apply") { _, _ ->
                val m = mode.text.toString().trim()
                val o = owner.text.toString().trim()
                val clean = File(path).normalize().path
                val risky = clean.count { it == '/' } < 3 ||
                    listOf("/dev", "/proc", "/sys", "/system", "/vendor").any { clean.startsWith("$it/") }
                if (!m.matches(Regex("[0-7]{3,4}")) || !o.matches(Regex("[A-Za-z0-9_]+:[A-Za-z0-9_]+"))) {
                    showMessage("Invalid", "Use a mode like 644 and owner like root:root")
                } else if (deep.isChecked && risky) {
                    showMessage("Blocked", "Recursive change here can bootloop the phone.")
                } else {
                    val r = if (deep.isChecked) "-R " else ""
                    val q = RootShell.q(path)
                    // chown first: it clears setuid bits that chmod then restores
                    sh("chown -h $r$o $q && chmod $r$m $q") { c, t -> result(c, t); perms(dir) }
                }
            }.setNegativeButton(android.R.string.cancel, null)
        if (row.contains("[DIR]") && path != dir) dialog.setNeutralButton("Open") { _, _ -> perms(path) }
        dialog.show()
    }

    // ---- partition backup ----
    private fun partitions() {
        screen("Tap a partition to back up")
        load("for n in boot init_boot vendor_boot dtbo vbmeta persist; do for s in '' _a _b; do " +
            "[ -e /dev/block/by-name/\$n\$s ] && echo \$n\$s; done; done") { text ->
            show(text.lines().filter { it.isNotBlank() }) { name ->
                confirm("Back up $name?", "Saved to Filezy/partitions. Keep persist private: it is unique to your phone.") {
                    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
                    val dir = File(out, "partitions/$stamp")
                    val img = RootShell.q(File(dir, "$name.img").path)
                    val src = RootShell.q("/dev/block/by-name/$name")
                    sh("mkdir -p ${RootShell.q(dir.path)} && dd if=$src of=$img bs=4M && " +
                        "a=$(sha256sum < $src) && b=$(sha256sum < $img) && echo \"\$b\" && [ \"\$a\" = \"\$b\" ]") { c, t ->
                        result(c, "$t\n${dir.path}")
                    }
                }
            }
        }
    }

    // ---- freeze / debloat ----
    private fun protectedApps(): Set<String> {
        val home = packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val keyboard = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        return setOfNotNull(home, keyboard, packageName, "android", "com.android.systemui", "com.android.settings",
            "com.android.phone", "com.android.shell", "com.android.providers.settings", "com.android.providers.media",
            "com.android.providers.media.module", "com.google.android.providers.media.module",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.topjohnwu.magisk", "me.weishu.kernelsu", "me.bmax.apatch")
    }

    private fun apps() {
        screen("Tap an app")
        load("pm list packages -u --user 0; echo ---; pm list packages -d --user 0; echo ---; pm list packages --user 0") { text ->
            val parts = text.split("---").map { p ->
                p.lines().filter { it.startsWith("package:") }.map { it.removePrefix("package:").trim() }.toSet()
            }
            if (parts.size < 3) return@load showMessage("Failed", text)
            val (all, off, here) = parts
            show(all.sorted().map { (if (it !in here) "[REMOVED] " else if (it in off) "[FROZEN] " else "") + it }) { row ->
                val pkg = row.substringAfter("] ")
                if (pkg in protectedApps()) return@show showMessage("Protected", "$pkg is needed by the phone.")
                val q = RootShell.q(pkg)
                val choices = when {
                    pkg !in here -> listOf("Restore" to "cmd package install-existing --user 0 $q")
                    else -> listOf(
                        if (pkg in off) "Unfreeze" to "pm enable --user 0 $q" else "Freeze" to "pm disable-user --user 0 $q",
                        "Debloat (remove for this user)" to "pm uninstall -k --user 0 $q")
                }
                MaterialAlertDialogBuilder(this).setTitle(pkg)
                    .setItems(choices.map { it.first }.toTypedArray()) { _, i ->
                        confirm(choices[i].first, "$pkg\nRemoving system apps can break features.") {
                            sh(choices[i].second) { c, t -> result(c, t); apps() }
                        }
                    }.show()
            }
        }
    }

    // ---- logcat ----
    private fun logcat(level: String) {
        screen("Logcat $level")
        actions.addView(button("All") { logcat("*:V") })
        actions.addView(button("Errors") { logcat("*:E") })
        actions.addView(button("Save") {
            runCatching {
                out.mkdirs()
                File(out, "logcat-${System.currentTimeMillis()}.txt").apply { writeText(shown.joinToString("\n")) }
            }.onSuccess { showMessage("Saved", "${it.path}\nLogs can contain tokens. Check before sharing.") }
                .onFailure { showError(it) }
        })
        load("logcat -d -v time -t 1500 '$level'") { text ->
            show(text.lines().asReversed()) { showMessage("Log line", it) }
        }
    }

    // ---- kernel modules ----
    private fun modules() {
        screen("Loaded kernel modules")
        load("cat /proc/modules") { text ->
            val list = text.lines().filter { it.isNotBlank() }.map {
                val p = it.split(" ")
                "${p[0]}  ${(p.getOrNull(1)?.toLongOrNull() ?: 0) / 1024} KB  used:${p.getOrNull(2)}"
            }.sorted()
            if (list.isEmpty()) showMessage("Nothing", "No loadable modules found.")
            show(list) { row ->
                val n = row.substringBefore(' ')
                if (!n.matches(Regex("[A-Za-z0-9_-]+"))) return@show
                val file = n.replace("_", "[-_]") + ".ko"
                sh("f=$(find /vendor_dlkm /system_dlkm /vendor/lib/modules /system/lib/modules -name '$file' 2>/dev/null | head -n 1); " +
                    "echo \"file: \$f\"; [ -n \"\$f\" ] && modinfo \"\$f\"; echo; " +
                    "for p in /sys/module/$n/parameters/*; do [ -e \"\$p\" ] && echo \"\${p##*/} = $(cat \"\$p\" 2>/dev/null)\"; done") { _, t ->
                    showMessage(n, t)
                }
            }
        }
    }
}
