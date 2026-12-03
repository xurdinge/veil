package app.veil.download

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.*
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.util.Locale
import java.util.UUID

/** Temporary grants for one selected file; random reads decrypt in memory without exporting it. */
class OpenDownloads(private val context: Context,private val store: DownloadStore) {
    private class Ticket(val task: DownloadTask,val expires: Long) {
        val readers = mutableSetOf<DownloadStore.ExtentReader>()
    }
    private val tickets = mutableMapOf<String,Ticket>()
    private val timer = Handler(Looper.getMainLooper())
    private val thread by lazy { HandlerThread("VeilOpenFile").apply { start() } }
    @Synchronized fun grant(task: DownloadTask): Uri {
        require(!task.media && task.authorized && task.state == DownloadState.COMPLETE)
        clear()
        val token = UUID.randomUUID().toString()
        tickets[token] = Ticket(Exporter(context,store).reserve(task),SystemClock.elapsedRealtime()+LIFETIME)
        val uri = Uri.Builder().scheme("content").authority(context.packageName+".downloads").appendPath(token).appendPath(task.name).build()
        timer.postDelayed({ revoke(token) },LIFETIME)
        return uri
    }
    @Synchronized fun task(uri: Uri): DownloadTask {
        val token = uri.pathSegments.firstOrNull() ?: throw FileNotFoundException()
        val ticket = tickets[token] ?: throw FileNotFoundException()
        if (!ticket.task.authorized || SystemClock.elapsedRealtime() >= ticket.expires) {
            revoke(token); throw FileNotFoundException()
        }
        if (uri.authority != context.packageName+".downloads") throw FileNotFoundException()
        return ticket.task
    }
    fun open(uri: Uri): ParcelFileDescriptor {
        val (ticket,reader) = synchronized(this) {
            val selected = task(uri)
            val ticket = tickets.getValue(uri.pathSegments.first())
            val reader = store.reader(selected,selected.parts)
            ticket.readers += reader
            ticket to reader
        }
        val selected = ticket.task
        try {
            return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
                object : ProxyFileDescriptorCallback() {
                    private fun allowed() {
                        if (!selected.authorized || SystemClock.elapsedRealtime() >= ticket.expires) throw ErrnoException("read",OsConstants.EBADF)
                    }
                    override fun onGetSize(): Long = synchronized(this@OpenDownloads) { allowed(); reader.length }
                    override fun onRead(offset: Long,size: Int,data: ByteArray): Int = synchronized(this@OpenDownloads) {
                        allowed(); var used = 0
                        try { while (used < size) {
                            val count = reader.read(offset+used,data,used,size-used)
                            if (count <= 0) break
                            used += count
                        } } catch (_: Exception) { data.fill(0); throw ErrnoException("read",OsConstants.EIO) }
                        used
                    }
                    override fun onRelease() = synchronized(this@OpenDownloads) { reader.close(); ticket.readers.remove(reader); Unit }
                },Handler(thread.looper))
        } catch (e: Exception) { synchronized(this) { reader.close(); ticket.readers.remove(reader) }; throw e }
    }
    @Synchronized private fun revoke(token: String) {
        val ticket = tickets.remove(token) ?: return
        ticket.task.authorized = false; ticket.readers.forEach { it.close() }; ticket.readers.clear(); ticket.task.key.fill(0)
        context.revokeUriPermission(Uri.parse("content://${context.packageName}.downloads/$token"),Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    @Synchronized fun revokeTask(id: String) { tickets.filterValues { it.task.id == id }.keys.toList().forEach(::revoke) }
    @Synchronized fun revokePrivate() { tickets.filterValues { it.task.vault }.keys.toList().forEach(::revoke) }
    @Synchronized fun clear() { timer.removeCallbacksAndMessages(null); tickets.keys.toList().forEach(::revoke) }
    companion object {
        private const val LIFETIME = 15*60*1000L
        fun mime(task: DownloadTask): String {
            val extension = task.name.substringAfterLast('.',"").lowercase(Locale.ROOT)
            if (extension == "apk") return "application/vnd.android.package-archive"
            return task.resource.mime.substringBefore(';').takeUnless { it.isBlank() || it == "application/octet-stream" }
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
        fun intent(uri: Uri,mime: String) = Intent(Intent.ACTION_VIEW).setDataAndType(uri,mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("",uri) }
    }
}
