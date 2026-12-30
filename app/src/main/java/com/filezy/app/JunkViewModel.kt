package com.filezy.app

import android.app.Application
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import kotlin.concurrent.thread

/** Scan and clean state of the junk cleaner; survives rotation and never touches an activity. */
class JunkViewModel(app: Application) : AndroidViewModel(app) {
    val cats = ArrayList<JunkCategory>()
    val changed = MutableLiveData<Unit>()
    val progress = MutableLiveData("")
    var scanning = false
        private set
    var cleaning = false
        private set
    var error: String? = null
        private set

    /** Bytes freed by the last clean, until the screen has shown it. */
    var freed: Long? = null

    private var job: Job? = null
    private val main = Handler(Looper.getMainLooper())

    fun scan() {
        if (scanning) return
        scanning = true
        error = null
        progress.value = ""
        cats.forEach { it.items.clear() }
        val j = Job()
        job = j
        j.listener = { text, _ -> progress.postValue(text) }
        changed.value = Unit
        val app = getApplication<Application>()
        thread {
            val result = runCatching { JunkScanner.scan(app, Environment.getExternalStorageDirectory(), j) }
            main.post {
                if (j.cancelled) return@post
                scanning = false
                result.onSuccess { found ->
                    for (c in cats) {
                        c.items.addAll(found[c.id].sortedByDescending { it.size })
                        c.expanded = false
                    }
                }.onFailure { error = it.message ?: it.javaClass.simpleName }
                changed.value = Unit
            }
        }
    }

    fun clean(sel: List<JunkItem>) {
        if (cleaning) return
        cleaning = true
        changed.value = Unit
        thread {
            var total = 0L
            val j = Job()
            for (item in sel) {
                if (runCatching { FileOps.delete(item.file, j) }.getOrDefault(false)) total += item.size
            }
            main.post {
                cleaning = false
                freed = total
                scan()
            }
        }
    }

    override fun onCleared() {
        job?.cancelled = true
    }
}
