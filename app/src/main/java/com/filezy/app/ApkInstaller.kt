package com.filezy.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import java.io.File
import java.util.zip.ZipFile

object ApkInstaller {
    const val ACTION = "com.filezy.app.INSTALL_RESULT"

    fun isBundle(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".xapk") || n.endsWith(".apks") || n.endsWith(".apkm")
    }

    /** Installs a bundle (XAPK / APKS / APKM) with a package installer session. Returns an error text or null. */
    fun installBundle(ctx: Context, bundle: File): String? {
        if (!ctx.packageManager.canRequestPackageInstalls()) return ctx.getString(R.string.install_allow)
        val zf = try {
            ZipFile(bundle)
        } catch (e: Exception) {
            return e.message ?: ctx.getString(R.string.apk_err_read)
        }
        try {
            val entries = zf.entries().toList().filter { !it.isDirectory && it.name.lowercase().endsWith(".apk") }
            if (entries.isEmpty()) return ctx.getString(R.string.apk_err_none)
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val id = installer.createSession(params)
            val session = installer.openSession(id)
            try {
                for ((i, e) in entries.withIndex()) {
                    // two folders may hold an APK with the same name
                    val name = "${i}_" + e.name.substringAfterLast('/')
                    zf.getInputStream(e).use { ins ->
                        session.openWrite(name, 0, e.size).use { out ->
                            ins.copyTo(out)
                            session.fsync(out)
                        }
                    }
                }
                val intent = Intent(ctx, InstallResultReceiver::class.java).setAction(ACTION)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(ctx, id, intent, flags)
                session.commit(pi.intentSender)
            } catch (e: Exception) {
                session.abandon()
                return e.message ?: ctx.getString(R.string.apk_err_install)
            } finally {
                session.close()
            }
        } finally {
            zf.close()
        }
        return null
    }
}

class InstallResultReceiver : BroadcastReceiver() {

    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(confirm)
                }
            }
            PackageInstaller.STATUS_SUCCESS ->
                Toast.makeText(context, R.string.install_ok, Toast.LENGTH_LONG).show()
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                Toast.makeText(context, context.getString(R.string.install_failed, msg), Toast.LENGTH_LONG).show()
            }
        }
    }
}
