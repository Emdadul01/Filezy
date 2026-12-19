package com.filezy.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * Thin wrapper around [WifiP2pManager] (Wi-Fi Direct). Every call reports back on the main thread with
 * (success, reasonCode); the reason is one of the WifiP2pManager error constants, or -1 when the permission is missing.
 */
class WifiDirectManager(context: Context, private val listener: Listener) {

    interface Listener {
        fun onP2pState(enabled: Boolean)
        fun onPeers(peers: List<WifiP2pDevice>)
        fun onThisDevice(device: WifiP2pDevice)

        /** Something about the connection changed; call [requestInfo] to find out what. */
        fun onConnectionChanged()
    }

    private val appContext: Context = context.applicationContext
    private val manager: WifiP2pManager? = appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? = manager?.initialize(appContext, Looper.getMainLooper(), null)
    private var registered = false

    val supported: Boolean
        get() = manager != null && channel != null &&
            appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    listener.onP2pState(state == WifiP2pManager.WIFI_P2P_STATE_ENABLED)
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> requestPeers()
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> listener.onConnectionChanged()
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    val d = IntentCompat.getParcelableExtra(intent, WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                    if (d != null) listener.onThisDevice(d)
                }
            }
        }
    }

    fun register() {
        if (registered || !supported) return
        val filter = IntentFilter()
        filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        filter.addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        registered = false
        try {
            appContext.unregisterReceiver(receiver)
        } catch (e: IllegalArgumentException) {
            // already gone
        }
    }

    private fun action(cb: (Boolean, Int) -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = cb(true, 0)
        override fun onFailure(reason: Int) = cb(false, reason)
    }

    @SuppressLint("MissingPermission")
    fun requestPeers() {
        val m = manager ?: return
        val ch = channel ?: return
        try {
            m.requestPeers(ch) { list -> listener.onPeers(list.deviceList.toList()) }
        } catch (e: SecurityException) {
            // permission not granted (yet)
        }
    }

    @SuppressLint("MissingPermission")
    fun discover(cb: (Boolean, Int) -> Unit) {
        val m = manager
        val ch = channel
        if (m == null || ch == null) {
            cb(false, WifiP2pManager.P2P_UNSUPPORTED)
            return
        }
        try {
            m.discoverPeers(ch, action(cb))
        } catch (e: SecurityException) {
            cb(false, -1)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopDiscovery() {
        val m = manager ?: return
        val ch = channel ?: return
        try {
            m.stopPeerDiscovery(ch, null)
        } catch (e: SecurityException) {
            // ignore
        }
    }

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun connect(device: WifiP2pDevice, groupOwnerIntent: Int, cb: (Boolean, Int) -> Unit) {
        val m = manager
        val ch = channel
        if (m == null || ch == null) {
            cb(false, WifiP2pManager.P2P_UNSUPPORTED)
            return
        }
        val config = WifiP2pConfig()
        config.deviceAddress = device.deviceAddress
        config.wps.setup = WpsInfo.PBC
        config.groupOwnerIntent = groupOwnerIntent
        try {
            m.connect(ch, config, action(cb))
        } catch (e: SecurityException) {
            cb(false, -1)
        }
    }

    @SuppressLint("MissingPermission")
    fun cancelConnect() {
        val m = manager ?: return
        val ch = channel ?: return
        try {
            m.cancelConnect(ch, null)
        } catch (e: SecurityException) {
            // ignore
        }
    }

    /** Makes this phone the owner of a new Wi-Fi Direct group (the "receive" side waits in it). */
    @SuppressLint("MissingPermission")
    fun createGroup(cb: (Boolean, Int) -> Unit) {
        val m = manager
        val ch = channel
        if (m == null || ch == null) {
            cb(false, WifiP2pManager.P2P_UNSUPPORTED)
            return
        }
        try {
            m.createGroup(ch, action(cb))
        } catch (e: SecurityException) {
            cb(false, -1)
        }
    }

    @SuppressLint("MissingPermission")
    fun removeGroup(cb: ((Boolean, Int) -> Unit)? = null) {
        val m = manager
        val ch = channel
        if (m == null || ch == null) {
            cb?.invoke(false, WifiP2pManager.P2P_UNSUPPORTED)
            return
        }
        try {
            m.removeGroup(ch, if (cb == null) null else action(cb))
        } catch (e: SecurityException) {
            cb?.invoke(false, -1)
        }
    }

    fun requestInfo(cb: (WifiP2pInfo) -> Unit) {
        val m = manager ?: return
        val ch = channel ?: return
        try {
            m.requestConnectionInfo(ch) { info -> if (info != null) cb(info) }
        } catch (e: SecurityException) {
            // ignore
        }
    }

    companion object {
        /** NEARBY_WIFI_DEVICES on Android 13+, location on older versions. */
        fun requiredPermission(): String =
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION

        fun hasPermission(ctx: Context): Boolean =
            ContextCompat.checkSelfPermission(ctx, requiredPermission()) == PackageManager.PERMISSION_GRANTED
    }
}
