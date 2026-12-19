package com.filezy.app

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * SD cards and USB (OTG) drives. Android mounts them itself (FAT / exFAT, on some phones also NTFS) and they show up as
 * removable storage volumes; with "All files access" Filezy can read and write them like the phone storage.
 */
object Volumes {

    class Vol(
        val label: String,
        val dir: File,
        val usb: Boolean,
        val readOnly: Boolean,
        val uuid: String?
    )

    /** Mounted removable volumes (SD card, USB drive), not the phone storage. */
    fun removable(ctx: Context): List<Vol> {
        val res = ArrayList<Vol>()
        val seen = HashSet<String>()
        try {
            val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
            for (v in sm.storageVolumes) {
                if (v.isPrimary || !v.isRemovable) continue
                val st = v.state
                if (st != Environment.MEDIA_MOUNTED && st != Environment.MEDIA_MOUNTED_READ_ONLY) continue
                val dir = dirOf(v) ?: continue
                if (!seen.add(dir.path)) continue
                val desc = try {
                    v.getDescription(ctx) ?: ""
                } catch (e: Exception) {
                    ""
                }
                val usb = desc.lowercase(Locale.ROOT).contains("usb")
                val label = if (desc.isNotEmpty()) desc else ctx.getString(if (usb) R.string.vol_usb else R.string.sd_card)
                res.add(Vol(label, dir, usb, st == Environment.MEDIA_MOUNTED_READ_ONLY, v.uuid))
            }
        } catch (e: Exception) {
            // fall through to the folder based guess
        }
        // older / unusual phones: the app folders on other volumes show where they are mounted
        try {
            for (d in ctx.getExternalFilesDirs(null).drop(1)) {
                if (d == null) continue
                val p = d.absolutePath.substringBefore("/Android/data")
                if (p == d.absolutePath) continue
                val f = File(p)
                if (seen.add(f.path) && f.isDirectory) {
                    res.add(Vol(ctx.getString(R.string.sd_card), f, false, !f.canWrite(), null))
                }
            }
        } catch (e: Exception) {
            // ignore
        }
        return res
    }

    @Suppress("DiscouragedPrivateApi")
    private fun dirOf(v: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) return v.directory
        return try {
            val m = StorageVolume::class.java.getMethod("getPath")
            File(m.invoke(v) as String)
        } catch (e: Exception) {
            null
        }
    }

    /** The removable volume that holds [f], or null. */
    fun volumeOf(ctx: Context, f: File): Vol? {
        val p = f.absolutePath
        return removable(ctx).firstOrNull { p == it.dir.path || p.startsWith(it.dir.path + "/") }
    }

    /** Writes everything that is still waiting in memory to the drives (the "sync" command). */
    fun flush(): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("sync"))
        val done = p.waitFor(20, TimeUnit.SECONDS)
        if (!done) p.destroy()
        done
    } catch (e: Exception) {
        false
    }

    /**
     * With root: really unmounts the volume ("sm unmount"). Returns true when it worked. Without root Android does not allow an
     * app to unmount; the screen then opens the system storage settings where the eject button is.
     */
    fun rootUnmount(vol: Vol): Boolean {
        val uuid = vol.uuid ?: return false
        val (code, out) = RootShell.run("sm list-volumes public")
        if (code != 0) return false
        val line = out.lines().firstOrNull { it.contains(uuid, true) } ?: return false
        val id = line.trim().split(' ', '\t').firstOrNull { it.startsWith("public:") } ?: return false
        return RootShell.run("sm unmount " + RootShell.q(id)).first == 0
    }
}
