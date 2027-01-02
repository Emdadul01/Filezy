package com.filezy.app

import android.content.Context
import com.jcraft.jsch.*
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import java.io.InputStream
import java.io.OutputStream

class RemoteItem(val name: String, val isDir: Boolean, val size: Long)

interface Remote {
    fun home(): String
    fun list(dir: String): List<RemoteItem>
    fun get(path: String, to: OutputStream)
    fun put(from: InputStream, path: String)
    fun mkdir(path: String)
    fun delete(path: String, isDir: Boolean)
    fun close()
}

class FtpRemote(host: String, port: Int, user: String, pass: String) : Remote {
    private val c = FTPClient()

    init {
        c.controlEncoding = "UTF-8"
        c.connectTimeout = 15000
        c.defaultTimeout = 30000
        c.connect(host, port)
        check(c.login(user.ifEmpty { "anonymous" }, pass))
        c.enterLocalPassiveMode()
        check(c.setFileType(FTP.BINARY_FILE_TYPE))
    }

    private fun check(ok: Boolean) { if (!ok) throw java.io.IOException(c.replyString?.trim() ?: "FTP failed") }
    override fun home() = c.printWorkingDirectory() ?: "/"
    override fun list(dir: String): List<RemoteItem> {
        check(c.changeWorkingDirectory(dir))
        return c.listFiles().map { RemoteItem(it.name, it.isDirectory, it.size) }
    }
    override fun get(path: String, to: OutputStream) = check(c.retrieveFile(path, to))
    override fun put(from: InputStream, path: String) = check(c.storeFile(path, from))
    override fun mkdir(path: String) = check(c.makeDirectory(path))
    override fun delete(path: String, isDir: Boolean) = check(if (isDir) c.removeDirectory(path) else c.deleteFile(path))
    override fun close() { runCatching { c.disconnect() } }
}

/** Remembers a server key the first time and refuses to connect if it changes. */
private class PinnedKeys(context: Context, val id: String) : HostKeyRepository {
    private val store = context.getSharedPreferences("sftp_keys", Context.MODE_PRIVATE)
    override fun check(host: String, key: ByteArray): Int {
        val now = android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP)
        val old = store.getString(id, null)
        if (old == null) store.edit().putString(id, now).apply()
        return if (old == null || old == now) HostKeyRepository.OK else HostKeyRepository.CHANGED
    }
    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID() = "filezy"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

class SftpRemote(context: Context, host: String, port: Int, user: String, pass: String) : Remote {
    private val session = JSch().getSession(user, host, port)
    private val c: ChannelSftp

    init {
        session.setPassword(pass)
        session.hostKeyRepository = PinnedKeys(context, "$host:$port")
        session.setConfig("StrictHostKeyChecking", "yes")
        session.connect(15000)
        c = session.openChannel("sftp") as ChannelSftp
        c.connect(15000)
    }

    override fun home(): String = c.pwd()
    override fun list(dir: String) = c.ls(dir).map { e ->
        val link = e.attrs.isLink && runCatching { c.stat(dir.trimEnd('/') + "/" + e.filename).isDir }.getOrDefault(false)
        RemoteItem(e.filename, e.attrs.isDir || link, e.attrs.size)
    }
    override fun get(path: String, to: OutputStream) { c.get(path, to) }
    override fun put(from: InputStream, path: String) { c.put(from, path) }
    override fun mkdir(path: String) { c.mkdir(path) }
    override fun delete(path: String, isDir: Boolean) { if (isDir) c.rmdir(path) else c.rm(path) }
    override fun close() { session.disconnect() }
}
