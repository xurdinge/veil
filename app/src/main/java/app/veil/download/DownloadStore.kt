package app.veil.download

import app.veil.R
import app.veil.core.tr
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import app.veil.vault.Vault
import app.veil.vault.VaultCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted catalogues; private records are only stored inside the existing private-space payload. */
class DownloadStore(context: Context, private val vault: Vault) {
    val directory = File(context.noBackupFilesDir, "dl").apply { mkdirs() }
    private val index = File(directory, ".index")
    private val rootFile = File(directory, ".key")
    private val objectsFile = File(directory, ".objects")
    private val deletionFile = File(directory, ".delete")
    private var root: ByteArray? = null
    private var epoch = 0
    private var privateEpoch = 0
    private var initialized = false
    private val retained = mutableSetOf<String>()
    private val owners = mutableMapOf<String, String>()
    private val legacyPrivateKeys = mutableSetOf<String>()

    @Synchronized
    fun initialize(create: Boolean = false): List<DownloadTask> {
        if (initialized) return readNormal()
        root?.fill(0); root = null; retained.clear(); owners.clear()
        directory.mkdirs()
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!atomicExists(rootFile) && !create) {
            directory.listFiles()?.forEach { it.delete() }
            return emptyList()
        }
        if (!ks.containsAlias(ALIAS)) {
            // An old wrapped master cannot be recovered after a panic wipe.
            directory.listFiles()?.forEach { it.delete() }
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
        val hardware = (ks.getEntry(ALIAS, null) as KeyStore.SecretKeyEntry).secretKey
        root = readAtomic(rootFile)?.let { hardwareOpen(hardware, it) } ?: CryptoFile.key().also { atomic(rootFile, hardwareSeal(hardware, it)) }
        readAtomic(objectsFile)?.let { bytes ->
            val text = String(VaultCrypto.open(root!!, bytes))
            if (text.startsWith("[")) { val a = JSONArray(text); (0 until a.length()).forEach { retained += a.getString(it) } }
            else { val o = JSONObject(text); o.keys().forEach { id -> retained += id; owners[id] = o.getString(id) } }
        }
        val liveIds = ks.aliases().toList().mapNotNull { alias ->
            when { alias.startsWith(OBJECT_ALIAS) -> alias.removePrefix(OBJECT_ALIAS)
                alias.startsWith(PRIVATE_ALIAS) -> alias.removePrefix(PRIVATE_ALIAS).substringAfter('.')
                else -> null }
        }.toSet()
        val liveOwners = liveIds.map(::owner).toSet()
        owners.filterValues { it !in liveOwners }.keys.toList().forEach { id -> blob(id).delete(); retained -= id; owners.remove(id) }
        saveObjects()
        readAtomic(deletionFile)?.let { bytes ->
            val a = JSONArray(String(VaultCrypto.open(root!!, bytes)))
            (0 until a.length()).forEach { val id = a.getString(it); blob(id).delete(); retained -= id; owners.remove(id) }
            AtomicFile(deletionFile).delete(); saveObjects()
        }
        // Owner tokens reveal no private names, URLs or file keys.
        directory.listFiles()?.filter { it.name.endsWith(".scratch") || (it.name.endsWith(".bin") && it.name.removeSuffix(".bin") !in retained) }?.forEach { it.delete() }
        directory.listFiles()?.filter { it.name.endsWith(".btpart") && it.name.substringBeforeLast('-') !in liveIds }?.forEach { it.delete() }
        val tasks = readNormal()
        initialized = true
        return tasks
    }

    @Synchronized fun currentEpoch() = epoch
    @Synchronized fun nextPrivateSession() = ++privateEpoch
    @Synchronized fun ensureMaster(expectedEpoch: Int = epoch) {
        if (expectedEpoch != epoch) throw kotlinx.coroutines.CancellationException(tr(R.string.ui_cleared))
        if (root == null) initialize(create = true)
    }
    @Synchronized fun hasMaster() = root != null

    @Synchronized
    fun privateTasks(): List<DownloadTask> {
        val handle = vault.opened ?: return emptyList()
        val data = vault.downloadIndex() ?: return emptyList()
        if (vault.opened !== handle) return emptyList()
        if (root == null && !atomicExists(rootFile)) return emptyList()
        if (root == null) initialize()
        val tasks = validTasks(decode(JSONArray(data), true,handle.slot))
        if (vault.opened !== handle) { tasks.forEach { it.key.fill(0) }; return emptyList() }
        return tasks
    }

    private fun validTasks(tasks: List<DownloadTask>) = tasks.filter { t ->
            val valid = t.allParts.all { blob(it.id).exists() }
            if (!valid) { destroyKey(t); removeForTask(t) }
            valid
    }

    @Synchronized
    fun save(tasks: List<DownloadTask>, expectedEpoch: Int = epoch, privateVersion: Int? = null, opened: Vault.Opened? = null) {
        if (expectedEpoch != epoch) return
        check(root != null)
        val normal = JSONArray()
        val private = JSONArray()
        tasks.forEach { t ->
            if (t.authorized && (!t.vault || privateVersion == privateEpoch && opened != null && t.privateSlot == opened.slot && vault.opened === opened)) {
                val hardware = t.wrappedKey ?: hardwareSeal(objectKey(t.id, create = true,slot = t.privateSlot)!!, t.key).also { t.wrappedKey = it }
                val wrapped = fingerprint() + "." + Base64.encodeToString(VaultCrypto.seal(root!!, hardware), Base64.NO_WRAP)
                (if (t.vault) private else normal).put(t.toJson(wrapped))
            }
        }
        atomic(index, VaultCrypto.seal(root!!, normal.toString().toByteArray()))
        if (privateVersion == privateEpoch && opened != null && vault.saveDownloads(private.toString(), opened)) {
            // Commit the new wrappers inside the encrypted space before retiring legacy keys.
            val migrated = tasks.filter { it.vault && it.privateSlot == opened.slot }.map { it.id }.toSet()
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            legacyPrivateKeys.filter { it in migrated }.forEach { store.deleteEntry(OBJECT_ALIAS+it); legacyPrivateKeys.remove(it) }
        }
    }

    private fun readNormal(): List<DownloadTask> {
        val bytes = readAtomic(index) ?: return emptyList()
        val records = JSONArray(String(VaultCrypto.open(root!!, bytes)))
        val tasks = validTasks(decode(records, false))
        if (tasks.size != records.length()) {
            val ids = tasks.map { it.id }.toSet()
            val kept = JSONArray()
            (0 until records.length()).map(records::getJSONObject).filter { it.getString("id") in ids }.forEach(kept::put)
            atomic(index, VaultCrypto.seal(root!!, kept.toString().toByteArray()))
        }
        return tasks
    }

    private fun decode(a: JSONArray, private: Boolean,slot: Int = -1): List<DownloadTask> {
        val tasks = mutableListOf<DownloadTask>()
        try {
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val encoded = o.getString("k")
                if (encoded.substringBefore('.') != fingerprint()) continue
                val id = o.getString("id")
                if (private && o.has("ps") && o.getInt("ps") != slot) continue
                val legacy = private && !o.has("ps")
                val hardwareKey = objectKey(id, create = false,slot = if (legacy) -1 else slot) ?: continue
                val wrapped = VaultCrypto.open(root!!, Base64.decode(encoded.substringAfter('.'), Base64.NO_WRAP))
                val key = hardwareOpen(hardwareKey, wrapped)
                try {
                    tasks += DownloadTask.fromJson(o, key, private).apply {
                        privateSlot = slot
                        if (private && objectKey(id,create = false) != null) legacyPrivateKeys += id
                        wrappedKey = if (legacy) null else wrapped
                    }
                } catch (e: Throwable) { key.fill(0); throw e }
                finally { if (legacy) wrapped.fill(0) }
            }
            return tasks
        } catch (e: Throwable) { tasks.forEach { it.key.fill(0) }; throw e }
    }

    fun blob(id: String): File {
        require(Regex("[a-f0-9-]{36}").matches(id))
        return File(directory, "$id.bin")
    }

    class Pending(val id: String, val writer: CryptoFile.Writer, val epoch: Int, val owner: String)
    @Synchronized
    fun begin(task: DownloadTask): Pending {
        check(task.authorized)
        val id = UUID.randomUUID().toString()
        val derived = CryptoFile.extentKey(task.key, id)
        return try { Pending(id, CryptoFile.Writer(blob(id), derived), epoch, owner(task.id)) } finally { derived.fill(0) }
    }

    @Synchronized
    fun commit(pending: Pending, offset: Long): Extent {
        if (pending.epoch != epoch) {
            runCatching { pending.writer.close() }; blob(pending.id).delete()
            throw kotlinx.coroutines.CancellationException(tr(R.string.ui_cleared))
        }
        val length = pending.writer.finish()
        pending.writer.close()
        retained += pending.id
        owners[pending.id] = pending.owner
        saveObjects()
        return Extent(pending.id, offset, length)
    }

    @Synchronized
    fun removeBlobs(parts: List<Extent>) {
        val ids = parts.map { it.id }.distinct()
        if (ids.isEmpty() || root == null) return
        // Persist a deletion intention before erasing keys from either catalogue.
        atomic(deletionFile, VaultCrypto.seal(root!!, JSONArray(ids).toString().toByteArray()))
        ids.forEach { blob(it).delete(); retained -= it; owners.remove(it) }
        saveObjects(); AtomicFile(deletionFile).delete()
    }

    @Synchronized
    fun eraseAll() {
        epoch++
        privateEpoch++
        root?.fill(0); root = null; initialized = false; retained.clear(); owners.clear()
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            if (containsAlias(ALIAS)) deleteEntry(ALIAS)
            aliases().toList().filter { it.startsWith(OBJECT_ALIAS) || it.startsWith(PRIVATE_ALIAS) }.forEach { deleteEntry(it) }
        }
        directory.listFiles()?.forEach { it.delete() }
    }

    @Synchronized
    fun destroyKey(task: DownloadTask) {
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null); deleteEntry(objectAlias(task.id,task.privateSlot))
            if (task.vault && task.id in legacyPrivateKeys) { deleteEntry(OBJECT_ALIAS+task.id); legacyPrivateKeys.remove(task.id) }
        }
        task.key.fill(0)
    }

    @Synchronized
    fun removeForTask(task: DownloadTask) {
        app.veil.download.bt.TorrentEngine.removeParts(this,task.id)
        if (root == null) return
        val token = owner(task.id)
        val extra = owners.filterValues { it == token }.keys.map { Extent(it, 0, 0) }
        removeBlobs(task.allParts + extra)
    }

    @Synchronized fun reapRevoked(ids: List<String>) {
        ids.forEach { app.veil.download.bt.TorrentEngine.removeParts(this,it) }
        if (root == null || ids.isEmpty()) return
        val tokens = ids.map(::owner).toSet()
        removeBlobs(owners.filterValues { it in tokens }.keys.map { Extent(it,0,0) })
    }

    private fun owner(id: String) = Base64.encodeToString(javax.crypto.Mac.getInstance("HmacSHA256").run {
        init(javax.crypto.spec.SecretKeySpec(root!!, "HmacSHA256")); doFinal(("veil/object-owner/" + id).toByteArray())
    }, Base64.NO_WRAP)

    private fun fingerprint() = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(root!!).copyOf(12), Base64.NO_WRAP)
    private fun objectAlias(id: String,slot: Int) = if (slot < 0) OBJECT_ALIAS+id else VaultCrypto.privateObjectAlias(slot,id)
    private fun objectKey(id: String, create: Boolean,slot: Int = -1): SecretKey? {
        val alias = objectAlias(id,slot)
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(alias)) {
            if (!create) return null
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            }.generateKey()
        }
        return (ks.getEntry(alias, null) as KeyStore.SecretKeyEntry).secretKey
    }

    fun reader(task: DownloadTask, parts: List<Extent>): ExtentReader = ExtentReader(this, task, parts)

    class ExtentReader(private val store: DownloadStore, private val task: DownloadTask, parts: List<Extent>) : Closeable {
        private val extents = parts.sortedBy { it.offset }
        private val starts = LongArray(extents.size + 1).apply { extents.forEachIndexed { i, extent -> this[i + 1] = this[i] + extent.length } }
        val length = starts.last()
        private var current: CryptoFile.Reader? = null
        private var currentId = ""
        private var currentIndex = -1
        @Synchronized
        fun read(position: Long, buffer: ByteArray, offset: Int, count: Int): Int {
            check(task.authorized) { tr(R.string.ui_locked) }
            require(position >= 0 && offset >= 0 && count >= 0 && offset <= buffer.size - count)
            if (count == 0) return 0
            if (position >= length) return -1
            var index = currentIndex
            if (index < 0 || position < starts[index] || position >= starts[index + 1]) {
                var low = 0; var high = extents.lastIndex
                while (low < high) {
                    val mid = (low + high + 1) ushr 1
                    if (starts[mid] <= position) low = mid else high = mid - 1
                }
                index = low
            }
            val extent = extents[index]
            if (currentId != extent.id) {
                current?.close()
                val key = CryptoFile.extentKey(task.key, extent.id)
                current = try { CryptoFile.Reader(store.blob(extent.id), key, extent.length) } finally { key.fill(0) }
                currentId = extent.id; currentIndex = index
            }
            return current!!.read(position - starts[index], buffer, offset, minOf(count.toLong(), starts[index + 1] - position).toInt())
        }
        @Synchronized override fun close() { current?.close(); current = null; currentId = ""; currentIndex = -1 }
    }

    private fun saveObjects() = atomic(objectsFile, VaultCrypto.seal(root!!, JSONObject(retained.associateWith { owners[it].orEmpty() }).toString().toByteArray()))
    private fun atomicExists(file: File) = file.exists() || File(file.path + ".bak").exists()
    private fun readAtomic(file: File): ByteArray? = if (atomicExists(file)) AtomicFile(file).readFully() else null
    private fun atomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) } catch (e: Throwable) { atomic.failWrite(stream); throw e }
    }
    private fun hardwareSeal(key: SecretKey, data: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key); iv + doFinal(data)
    }
    private fun hardwareOpen(key: SecretKey, data: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12)); doFinal(data, 12, data.size - 12)
    }
    companion object {
        private const val ALIAS = "veil.download.master"
        private const val OBJECT_ALIAS = "veil.download.object."
        private const val PRIVATE_ALIAS = "veil.download.private."
    }
}
