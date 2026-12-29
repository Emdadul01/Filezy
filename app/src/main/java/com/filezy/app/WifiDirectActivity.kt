package com.filezy.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.p2p.WifiP2pDevice
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** What a Wi-Fi Direct job in the [JobQueue] is doing. */
class P2pMeta(val sending: Boolean, val peerName: String, val destDir: File?)

/**
 * Phone-to-phone transfer over Wi-Fi Direct. One phone taps Send and picks the other phone from the list, the other
 * phone taps Receive. The files then travel directly between the phones (no router, no internet) over a TCP
 * connection inside the Wi-Fi Direct group, see [TransferProtocol].
 */
class WifiDirectActivity : AppCompatActivity(), WifiDirectManager.Listener {

    companion object {
        const val EXTRA_PATHS = "paths"
        /** Optional "send" / "receive": start that side right away. */
        const val EXTRA_ROLE = "role"
    }

    private enum class Stage { CHOOSE, SEND_SETUP, RECEIVE_WAIT, CONNECTING, TRANSFERRING, DONE }

    private lateinit var prefs: Prefs
    private lateinit var p2p: WifiDirectManager
    private lateinit var status: TextView
    private lateinit var deviceText: TextView
    private lateinit var wifiBtn: Button
    private lateinit var chooseBox: View
    private lateinit var sendBox: View
    private lateinit var itemsText: TextView
    private lateinit var peersTitle: View
    private lateinit var peersList: ListView
    private lateinit var progressBox: View
    private lateinit var fileText: TextView
    private lateinit var bar: ProgressBar
    private lateinit var statsText: TextView
    private lateinit var doneBox: View
    private lateinit var showFilesBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private var stage = Stage.CHOOSE
    private var sending = false
    private var peers: List<WifiP2pDevice> = emptyList()
    private val items = ArrayList<TransferItem>()
    private val usedNames = HashSet<String>()
    private var thisDeviceName = Build.MODEL ?: "Android"
    private var targetName = ""
    private var progress = TransferProgress()
    private var lastSavedDir: File? = null
    private var offerDialog: AlertDialog? = null
    private var wifiWasOff = false

    private val transportStarted = AtomicBoolean(false)

    @Volatile
    private var abort = false

    @Volatile
    private var serverSocket: ServerSocket? = null

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) addUris(uris)
    }

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            beginSession()
        } else {
            setStage(Stage.CHOOSE)
            status.setText(R.string.wd_perm_needed)
        }
    }

    private val jobListener = object : JobQueue.Listener {
        override fun onChanged() {
            if (stage == Stage.TRANSFERRING) updateProgress()
        }

        override fun onFinished(task: JobQueue.Task) {
            handleFinished(task)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (stage != Stage.TRANSFERRING) return
            updateProgress()
            handler.postDelayed(this, 400)
        }
    }

    // ================================================================ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        setContentView(R.layout.activity_wifi_direct)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_wifi_direct)

        status = findViewById(R.id.wdStatus)
        deviceText = findViewById(R.id.wdDevice)
        wifiBtn = findViewById(R.id.wdWifi)
        chooseBox = findViewById(R.id.wdChoose)
        sendBox = findViewById(R.id.wdSendBox)
        itemsText = findViewById(R.id.wdItems)
        peersTitle = findViewById(R.id.wdPeersTitle)
        peersList = findViewById(R.id.wdPeers)
        progressBox = findViewById(R.id.wdProgressBox)
        fileText = findViewById(R.id.wdFile)
        bar = findViewById(R.id.wdBar)
        statsText = findViewById(R.id.wdStats)
        doneBox = findViewById(R.id.wdDoneBox)
        showFilesBtn = findViewById(R.id.wdShowFiles)

        p2p = WifiDirectManager(this, this)
        if (!p2p.supported) {
            status.setText(R.string.wd_unsupported)
            chooseBox.visibility = View.GONE
            return
        }
        p2p.register()
        deviceText.text = getString(R.string.wd_visible_as, thisDeviceName)

        findViewById<View>(R.id.wdSend).setOnClickListener { startRole(true) }
        findViewById<View>(R.id.wdReceive).setOnClickListener { startRole(false) }
        findViewById<View>(R.id.wdAddFiles).setOnClickListener { pickFiles.launch(arrayOf("*/*")) }
        findViewById<View>(R.id.wdViewList).setOnClickListener { showItemList() }
        itemsText.setOnClickListener { showItemList() }
        findViewById<View>(R.id.wdClear).setOnClickListener {
            items.clear()
            usedNames.clear()
            refreshItems()
        }
        wifiBtn.setOnClickListener { openWifiSettings() }
        findViewById<View>(R.id.wdCancel).setOnClickListener {
            if (stage == Stage.TRANSFERRING) {
                confirmStop()
            } else {
                cancelAll()
                setStage(Stage.CHOOSE)
                status.setText(R.string.cancelled)
            }
        }
        showFilesBtn.setOnClickListener {
            val dir = lastSavedDir
            val i = Intent(this, MainActivity::class.java)
            if (dir != null) i.putExtra(MainActivity.EXTRA_OPEN_DIR, dir.absolutePath)
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            startActivity(i)
            finish()
        }
        findViewById<View>(R.id.wdAgain).setOnClickListener { finish() }

        peersList.adapter = PeerAdapter()
        peersList.setOnItemClickListener { _, _, pos, _ ->
            if (pos in peers.indices) connectTo(peers[pos])
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (stage) {
                    Stage.TRANSFERRING -> confirmStop()
                    Stage.CHOOSE, Stage.DONE -> finish()
                    else -> {
                        cancelAll()
                        finish()
                    }
                }
            }
        })

        setStage(Stage.CHOOSE)
        status.setText(R.string.tool_wifi_direct)
        val given = intent.getStringArrayExtra(EXTRA_PATHS)
        if (given != null && given.isNotEmpty()) {
            addPaths(given.toList())
            startRole(true)
        } else if (savedInstanceState == null) {
            when (intent.getStringExtra(EXTRA_ROLE)) {
                "send" -> startRole(true)
                "receive" -> startRole(false)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!p2p.supported) return
        JobQueue.setListener(jobListener)
        if (stage == Stage.CONNECTING || stage == Stage.RECEIVE_WAIT) onConnectionChanged()
        if (stage == Stage.SEND_SETUP) p2p.requestPeers()
    }

    override fun onPause() {
        super.onPause()
        JobQueue.setListener(null)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (::p2p.isInitialized) {
            p2p.unregister()
            // a running transfer keeps going in the background service and cleans up after itself
            if (stage != Stage.TRANSFERRING) cancelAll()
        }
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    // ================================================================ stages

    private fun setStage(s: Stage) {
        stage = s
        chooseBox.visibility = if (s == Stage.CHOOSE) View.VISIBLE else View.GONE
        val setup = s == Stage.SEND_SETUP
        sendBox.visibility = if (setup) View.VISIBLE else View.GONE
        peersTitle.visibility = if (setup) View.VISIBLE else View.GONE
        peersList.visibility = if (setup) View.VISIBLE else View.GONE
        val busy = s == Stage.RECEIVE_WAIT || s == Stage.CONNECTING || s == Stage.TRANSFERRING
        progressBox.visibility = if (busy) View.VISIBLE else View.GONE
        if (busy) {
            bar.isIndeterminate = s != Stage.TRANSFERRING
            fileText.text = ""
            statsText.text = ""
        }
        doneBox.visibility = if (s == Stage.DONE) View.VISIBLE else View.GONE
        if (s == Stage.TRANSFERRING) {
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        }
    }

    private fun startRole(send: Boolean) {
        sending = send
        abort = false
        if (!WifiDirectManager.hasPermission(this)) {
            askPermission.launch(WifiDirectManager.requiredPermission())
            return
        }
        beginSession()
    }

    private fun beginSession() {
        abort = false
        transportStarted.set(false)
        peers = emptyList()
        (peersList.adapter as? BaseAdapter)?.notifyDataSetChanged()
        if (sending) {
            setStage(Stage.SEND_SETUP)
            refreshItems()
            status.setText(R.string.wd_searching)
            if (items.isEmpty()) pickFiles.launch(arrayOf("*/*"))
            p2p.removeGroup { _, _ ->
                p2p.discover { ok, reason -> if (!ok) showError(reason) }
            }
        } else {
            setStage(Stage.RECEIVE_WAIT)
            status.setText(R.string.wd_receive_ready)
            // the receiving phone owns the group, so the sender simply joins it
            p2p.removeGroup { _, _ ->
                p2p.createGroup { _, _ ->
                    p2p.discover { ok, reason -> if (!ok) showError(reason) }
                }
            }
        }
    }

    private fun showError(reason: Int) {
        val res = when (reason) {
            android.net.wifi.p2p.WifiP2pManager.P2P_UNSUPPORTED -> R.string.wd_err_unsupported
            android.net.wifi.p2p.WifiP2pManager.BUSY -> R.string.wd_err_busy
            -1 -> R.string.wd_perm_needed
            else -> R.string.wd_err_generic
        }
        status.setText(res)
    }

    private fun openWifiSettings() {
        try {
            val action = if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            startActivity(Intent(action))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cancelAll() {
        abort = true
        try {
            serverSocket?.close()
        } catch (e: IOException) {
            // ignore
        }
        p2p.cancelConnect()
        p2p.stopDiscovery()
        p2p.removeGroup()
        val t = JobQueue.current()
        if (t != null && t.meta is P2pMeta) t.job.cancelled = true
    }

    private fun confirmStop() {
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.wd_cancel_confirm)
            .setPositiveButton(R.string.yes) { _, _ -> cancelAll() }
            .setNegativeButton(R.string.no, null)
            .show()
    }

    // ================================================================ WifiDirectManager.Listener

    override fun onP2pState(enabled: Boolean) {
        if (!enabled) {
            wifiWasOff = true
            status.setText(R.string.wd_wifi_off)
            wifiBtn.visibility = View.VISIBLE
        } else {
            wifiBtn.visibility = View.GONE
            if (wifiWasOff) {
                wifiWasOff = false
                if (stage == Stage.SEND_SETUP || stage == Stage.RECEIVE_WAIT) beginSession()
            }
        }
    }

    override fun onPeers(peers: List<WifiP2pDevice>) {
        this.peers = peers
        (peersList.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    override fun onThisDevice(device: WifiP2pDevice) {
        if (device.deviceName.isNotEmpty()) thisDeviceName = device.deviceName
        deviceText.text = getString(R.string.wd_visible_as, thisDeviceName)
    }

    override fun onConnectionChanged() {
        p2p.requestInfo { info ->
            if (info.groupFormed && (stage == Stage.CONNECTING || stage == Stage.RECEIVE_WAIT)) {
                if (transportStarted.compareAndSet(false, true)) {
                    startTransport(info.isGroupOwner, info.groupOwnerAddress)
                }
            }
        }
    }

    // ================================================================ connecting

    private fun connectTo(device: WifiP2pDevice) {
        if (items.isEmpty()) {
            Toast.makeText(this, R.string.wd_no_items, Toast.LENGTH_SHORT).show()
            return
        }
        if (!requestNotificationPermission()) {
            // the transfer works without it, the notification is only a convenience
        }
        targetName = device.deviceName
        setStage(Stage.CONNECTING)
        status.text = getString(R.string.wd_connecting, targetName)
        if (device.status == WifiP2pDevice.CONNECTED) {
            onConnectionChanged()
        } else {
            p2p.connect(device, 0) { ok, _ ->
                if (!ok) {
                    status.setText(R.string.wd_connect_failed)
                    setStage(Stage.SEND_SETUP)
                }
            }
        }
        handler.postDelayed({
            if (stage == Stage.CONNECTING && !transportStarted.get()) {
                p2p.cancelConnect()
                status.setText(R.string.wd_timeout)
                setStage(Stage.SEND_SETUP)
            }
        }, 60_000)
    }

    private fun requestNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
            return false
        }
        return true
    }

    /**
     * The phone that owns the Wi-Fi Direct group listens, the other one connects to it. Which phone sends and which
     * one receives does not matter for this step.
     */
    private fun startTransport(owner: Boolean, ownerAddress: InetAddress?) {
        status.setText(if (owner) R.string.wd_waiting_sender else R.string.wd_connected)
        thread {
            var socket: Socket? = null
            var failure: String? = null
            try {
                socket = openSocket(owner, ownerAddress)
            } catch (e: java.net.SocketTimeoutException) {
                failure = getString(R.string.wd_timeout)
            } catch (e: Exception) {
                failure = if (abort) getString(R.string.cancelled) else (e.message ?: getString(R.string.failed))
            }
            val ready = socket
            if (ready == null) {
                val msg = failure ?: getString(R.string.failed)
                runOnUiThread {
                    transportStarted.set(false)
                    if (!isDestroyed && stage != Stage.DONE) showDone(msg, false)
                    cancelAll()
                }
            } else {
                launchJob(ready)
            }
        }
    }

    private fun openSocket(owner: Boolean, ownerAddress: InetAddress?): Socket {
        if (owner) {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(TransferProtocol.PORT))
            ss.soTimeout = 5 * 60_000
            serverSocket = ss
            try {
                return ss.accept()
            } finally {
                serverSocket = null
                try {
                    ss.close()
                } catch (e: IOException) {
                    // ignore
                }
            }
        }
        val address = ownerAddress ?: throw IOException("No address")
        var last: IOException? = null
        for (attempt in 0 until 40) {
            if (abort) throw IOException("cancelled")
            val s = Socket()
            try {
                s.connect(InetSocketAddress(address, TransferProtocol.PORT), 3000)
                return s
            } catch (e: IOException) {
                last = e
                try {
                    s.close()
                } catch (ignored: IOException) {
                }
                Thread.sleep(500)
            }
        }
        throw last ?: IOException("Could not connect")
    }

    // ================================================================ the transfer itself

    private fun receiveDir(): File {
        val custom = prefs.p2pFolder
        if (custom.isNotEmpty()) return File(custom)
        return File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Filezy")
    }

    private fun launchJob(socket: Socket) {
        val send = sending
        val peer = if (send) targetName else ""
        val dest = if (send) null else receiveDir()
        val meta = P2pMeta(send, peer, dest)
        val title = if (send) getString(R.string.wd_sending, peer) else getString(R.string.wd_receiving)
        val snapshot = ArrayList(items)
        val prog = TransferProgress()
        progress = prog
        val deviceName = thisDeviceName
        runOnUiThread {
            setStage(Stage.TRANSFERRING)
            status.text = title
        }
        JobQueue.enqueue(this, title, if (send) "p2p_send" else "p2p_receive", meta) { job ->
            val finished = AtomicBoolean(false)
            val watcher = Thread {
                try {
                    while (!finished.get()) {
                        if (job.cancelled) {
                            socket.close()
                            break
                        }
                        Thread.sleep(200)
                    }
                } catch (e: Exception) {
                    // the watcher only exists to unblock the socket
                }
            }
            watcher.isDaemon = true
            watcher.start()
            try {
                socket.tcpNoDelay = true
                if (send) {
                    TransferProtocol.send(
                        socket.getInputStream(), socket.getOutputStream(), deviceName, snapshot, job, prog
                    ) { ms -> socket.soTimeout = ms }
                } else {
                    TransferProtocol.receive(
                        socket.getInputStream(), socket.getOutputStream(), dest ?: receiveDir(), job, prog,
                        { offer -> askOffer(offer, dest ?: receiveDir(), job) }
                    ) { ms -> socket.soTimeout = ms }
                }
            } finally {
                finished.set(true)
                try {
                    socket.close()
                } catch (e: IOException) {
                    // ignore
                }
                p2p.removeGroup()
            }
        }
    }

    /** Called on the job thread: shows the dialog on the main thread and waits for the answer. */
    private fun askOffer(offer: Offer, dest: File, job: Job): Boolean {
        val answer = LinkedBlockingQueue<Boolean>()
        runOnUiThread {
            if (isFinishing || isDestroyed) {
                answer.offer(false)
                return@runOnUiThread
            }
            val names = offer.files.take(5).joinToString("\n") { it.relPath } + (if (offer.files.size > 5) "\n..." else "")
            offerDialog = MaterialAlertDialogBuilder(this)
                .setTitle(R.string.wd_offer_title)
                .setMessage(
                    getString(
                        R.string.wd_offer_msg, offer.senderName, offer.files.size,
                        Formatter.formatShortFileSize(this, offer.totalBytes), dest.absolutePath
                    ) + "\n\n" + names
                )
                .setCancelable(false)
                .setPositiveButton(R.string.wd_accept) { _, _ -> answer.offer(true) }
                .setNegativeButton(R.string.wd_decline) { _, _ -> answer.offer(false) }
                .show()
        }
        val deadline = System.currentTimeMillis() + 110_000
        while (System.currentTimeMillis() < deadline) {
            job.check()
            val a = answer.poll(250, TimeUnit.MILLISECONDS)
            if (a != null) return a
        }
        return false
    }

    private fun fmtSeconds(s: Long): String = when {
        s < 0 -> "?"
        s < 60 -> "$s s"
        s < 3600 -> (s / 60).toString() + " min " + (s % 60) + " s"
        else -> (s / 3600).toString() + " h " + ((s % 3600) / 60) + " min"
    }

    private fun updateProgress() {
        val p = progress
        if (p.count > 0) fileText.text = p.file + "  (" + p.index + "/" + p.count + ")"
        if (p.total > 0) {
            bar.isIndeterminate = false
            bar.progress = ((p.done * 100) / p.total).toInt().coerceIn(0, 100)
            val speed = p.bytesPerSecond()
            val done = Formatter.formatShortFileSize(this, p.done)
            val total = Formatter.formatShortFileSize(this, p.total)
            statsText.text = if (speed > 0) {
                getString(R.string.wd_progress, done, total, Formatter.formatShortFileSize(this, speed), fmtSeconds(p.etaSeconds()))
            } else {
                getString(R.string.wd_progress_plain, done, total)
            }
        }
    }

    private fun handleFinished(task: JobQueue.Task) {
        val meta = task.meta as? P2pMeta ?: return
        offerDialog?.dismiss()
        offerDialog = null
        handler.removeCallbacks(ticker)
        val err = task.error
        val result = task.result
        when {
            err is CancelledException || task.job.cancelled -> showDone(getString(R.string.cancelled), false)
            err is TransferRejected -> showDone(
                getString(if (err.reason == TransferRejected.NO_SPACE) R.string.wd_rejected_space else R.string.wd_rejected),
                false
            )
            err != null -> showDone(err.message ?: getString(R.string.failed), false)
            result is SendResult -> {
                var msg = getString(R.string.wd_done_sent, snapshotCount())
                if (result.failedOnReceiver > 0) msg += "\n" + getString(R.string.wd_failed_some, result.failedOnReceiver)
                showDone(msg, false)
            }
            result is ReceiveResult -> {
                var msg = getString(R.string.wd_done_received, result.saved, Formatter.formatShortFileSize(this, result.bytes))
                if (result.failed > 0) msg += "\n" + getString(R.string.wd_failed_some, result.failed)
                if (result.saved > 0) lastSavedDir = meta.destDir
                showDone(msg, result.saved > 0)
            }
            else -> showDone(getString(R.string.task_done), false)
        }
    }

    private fun snapshotCount(): Int = progress.count

    private fun showDone(message: String, canShowFiles: Boolean) {
        setStage(Stage.DONE)
        status.text = message
        showFilesBtn.visibility = if (canShowFiles) View.VISIBLE else View.GONE
    }

    // ================================================================ files to send

    private fun uniqueName(rel: String): String {
        if (usedNames.add(rel)) return rel
        val dir = rel.substringBeforeLast('/', "")
        val name = rel.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val n = "$base ($i)$ext"
            val candidate = if (dir.isEmpty()) n else "$dir/$n"
            if (usedNames.add(candidate)) return candidate
            i++
        }
    }

    private fun mergeItems(list: List<TransferItem>) {
        for (it in list) items.add(TransferItem(uniqueName(it.relPath), it.size, it.modified, it.open))
        refreshItems()
    }

    /** Shows every file that is going to be sent; unticking a file removes it from the list. */
    private fun showItemList() {
        if (items.isEmpty()) {
            Toast.makeText(this, R.string.wd_list_none, Toast.LENGTH_SHORT).show()
            return
        }
        val snapshot = ArrayList(items)
        val labels = Array(snapshot.size) { i ->
            val it = snapshot[i]
            it.relPath + "\n" + Formatter.formatShortFileSize(this, it.size)
        }
        val keep = BooleanArray(snapshot.size) { true }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.wd_list_title, snapshot.size))
            .setMultiChoiceItems(labels, keep) { _, which, checked -> keep[which] = checked }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (keep.any { !it }) {
                    items.clear()
                    usedNames.clear()
                    for (i in snapshot.indices) {
                        if (keep[i]) {
                            items.add(snapshot[i])
                            usedNames.add(snapshot[i].relPath)
                        }
                    }
                    refreshItems()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun refreshItems() {
        if (items.isEmpty()) {
            itemsText.setText(R.string.wd_no_items)
        } else {
            itemsText.text = getString(R.string.wd_items, items.size, Formatter.formatShortFileSize(this, items.sumOf { it.size })) + "  \u203A"
        }
    }

    private fun fileItem(rel: String, f: File) = TransferItem(rel, f.length(), f.lastModified()) { FileInputStream(f) }

    private fun collectFolder(dir: File, rel: String, out: MutableList<TransferItem>) {
        val kids = dir.listFiles() ?: return
        for (k in kids) {
            if (FileOps.isLink(k)) continue
            val r = rel + "/" + k.name
            if (k.isDirectory) collectFolder(k, r, out) else if (k.canRead()) out.add(fileItem(r, k))
        }
    }

    private fun addPaths(paths: List<String>) {
        thread {
            val list = ArrayList<TransferItem>()
            for (p in paths) {
                val f = File(p)
                if (f.isFile) {
                    if (f.canRead()) list.add(fileItem(f.name, f))
                } else if (f.isDirectory) {
                    collectFolder(f, f.name, list)
                }
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (list.isEmpty()) Toast.makeText(this, R.string.wd_no_readable, Toast.LENGTH_SHORT).show()
                mergeItems(list)
            }
        }
    }

    private fun addUris(uris: List<Uri>) {
        thread {
            val list = ArrayList<TransferItem>()
            for (u in uris) {
                var name: String? = null
                var size = -1L
                try {
                    contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            name = c.getString(0)
                            size = if (c.isNull(1)) -1L else c.getLong(1)
                        }
                    }
                    if (size < 0) {
                        contentResolver.openAssetFileDescriptor(u, "r")?.use { size = it.length }
                    }
                } catch (e: Exception) {
                    size = -1L
                }
                val finalName = (name ?: u.lastPathSegment ?: "file").replace('/', '_')
                if (size < 0) continue
                list.add(
                    TransferItem(finalName, size, 0L) {
                        contentResolver.openInputStream(u) ?: throw IOException("Cannot open $finalName")
                    }
                )
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (list.isEmpty()) Toast.makeText(this, R.string.wd_no_readable, Toast.LENGTH_SHORT).show()
                mergeItems(list)
            }
        }
    }

    // ================================================================ peer list

    private inner class PeerAdapter : BaseAdapter() {
        override fun getCount(): Int = peers.size

        override fun getItem(position: Int): Any = peers[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_peer, parent, false)
            val d = peers[position]
            v.findViewById<TextView>(R.id.peerName).text = d.deviceName.ifEmpty { d.deviceAddress }
            v.findViewById<TextView>(R.id.peerStatus).setText(
                when (d.status) {
                    WifiP2pDevice.AVAILABLE -> R.string.wd_peer_status_available
                    WifiP2pDevice.INVITED -> R.string.wd_peer_status_invited
                    WifiP2pDevice.CONNECTED -> R.string.wd_peer_status_connected
                    else -> R.string.wd_peer_status_other
                }
            )
            return v
        }
    }
}
