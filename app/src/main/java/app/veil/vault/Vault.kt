package app.veil.vault

import android.content.Context
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

data class VaultItem(val title: String, val url: String, val added: Long)

/** Two equal, authenticated slots. Configuration and slot purpose only exist inside ciphertext. */
class Vault(context: Context) {
    enum class DecoyMode { SPACE, DESTROY }
    private val appContext = context.applicationContext
    private val dir = context.noBackupFilesDir
    private val headFile = File(dir,"gfx_shader.idx")
    private fun dataFile(slot: Int) = File(dir,if (slot == 0) "gfx_shader.bin" else "gfx_shader.aux")
    class Opened(internal var dek: ByteArray,val items: SnapshotStateList<VaultItem>,internal var downloads: String = "[]",
        internal val slot: Int = 0,internal var decoyConfigured: Boolean = false)
    var opened by mutableStateOf<Opened?>(null)
        private set
    val inDecoy get() = opened?.slot == 1
    val decoyConfigured get() = opened?.decoyConfigured == true
    private val revokedDownloads = mutableListOf<String>()
    private data class Legacy(val salt: ByteArray,val tag: ByteArray,val wrapped: ByteArray)
    private data class Data(val items: List<VaultItem>,val downloads: String,val configured: Boolean)
    fun exists() = (headFile.exists() || File(headFile.path+".bak").exists()) && dataFile(0).exists()
    private fun slots(): List<VaultHeader.Slot>? = runCatching { VaultHeader.read(AtomicFile(headFile).readFully()) }.getOrNull()
    private fun legacy(): Legacy? = runCatching {
        DataInputStream(AtomicFile(headFile).openRead()).use {
            require(it.readUnsignedByte() == 1)
            val salt = ByteArray(16).also(it::readFully); val tag = ByteArray(32).also(it::readFully)
            val n = it.readUnsignedShort(); require(n == 88)
            val wrapped = ByteArray(n).also(it::readFully); require(it.read() == -1)
            Legacy(salt,tag,wrapped)
        }
    }.getOrNull()

    /** Fast double HMAC routing avoids running the password KDF for ordinary searches. */
    @Synchronized fun matches(input: String): Boolean {
        val code = input.trim(); if (code.length < MIN_LEN) return false
        return runCatching {
            slots()?.let { return@runCatching VaultHeader.matches(code,it) }
            val old = legacy() ?: return@runCatching false
            val tag = VaultCrypto.tag(code)
            try { MessageDigest.isEqual(tag,old.tag) } finally { tag.fill(0) }
        }.getOrDefault(false)
    }

    @Synchronized fun unlock(input: String,allowed: () -> Boolean = { true }): Boolean = authenticate(input,false,allowed)
    @Synchronized fun unlockPrimary(input: String,allowed: () -> Boolean = { true }): Boolean = authenticate(input,true,allowed)
    @Synchronized fun unlockForRestore(input: String,allowed: () -> Boolean = { true }): Boolean = authenticate(input,false,allowed,allowDestroy = false)
    private fun authenticate(input: String,primaryOnly: Boolean,allowed: () -> Boolean,allowDestroy: Boolean = true): Boolean {
        val code = input.trim()
        val head = slots() ?: return migrate(code,allowed)
        val auth = VaultHeader.authenticate(code,head) ?: return false
        return auth.use {
            if (!allowed() || primaryOnly && auth.slot != 0 || !allowDestroy && auth.mode == VaultHeader.DESTROY) return@use false
            if (auth.mode == VaultHeader.DESTROY) destroyPrimary(code,auth.dek)
            open(auth.dek,auth.slot,allowed)
        }
    }

    /** Biometrics always target the real slot, including during legacy migration. */
    @Synchronized fun unlockWithDek(dek: ByteArray,allowed: () -> Boolean = { true }): Boolean {
        if (dek.size != 32) return false
        return open(dek,0,allowed)
    }

    private fun open(dek: ByteArray,slot: Int,allowed: () -> Boolean): Boolean {
        var decoded: Data? = null
        for (index in 0..1) {
            val plain = runCatching { VaultCrypto.open(dek,AtomicFile(dataFile(index)).readFully()) }.getOrNull()
            try { if (index == slot && plain != null) decoded = decode(plain) } finally { plain?.fill(0) }
        }
        val data = decoded ?: return false
        if (!allowed()) return false
        lock()
        opened = Opened(dek.copyOf(),mutableStateListOf<VaultItem>().apply { addAll(data.items) },data.downloads,slot,data.configured)
        return true
    }

    private fun migrate(code: String,allowed: () -> Boolean): Boolean {
        val old = legacy() ?: return false
        val kek = VaultCrypto.derive(code,old.salt)
        // An old header also consumes two KDF passes before returning a result.
        VaultCrypto.derive(code,old.salt.reversedArray()).fill(0)
        var inner: ByteArray? = null; var dek: ByteArray? = null
        return try {
            inner = VaultCrypto.hwOpen(old.wrapped); dek = VaultCrypto.open(kek,inner)
            if (!allowed() || !open(dek,0,allowed)) return false
            filler(1)
            writeHead(listOf(VaultHeader.seal(code,0,VaultHeader.PRIMARY,dek),VaultHeader.dummy(1)))
            VaultCrypto.retireLegacyWrap()
            true
        } catch (_: Exception) { false } finally { kek.fill(0); inner?.fill(0); dek?.fill(0) }
    }

    @Synchronized fun downloadIndex(): String? = opened?.downloads
    @Synchronized fun saveDownloads(index: String,expected: Opened? = opened): Boolean {
        val o = opened ?: return false; if (o !== expected) return false
        writeData(o.slot,o.dek,o.items,index,o.decoyConfigured); o.downloads = index
        return true
    }
    @Synchronized fun lock() { opened?.dek?.fill(0); opened = null }

    /** A space code can re-key only its own slot; it cannot configure or destroy the real slot. */
    @Synchronized fun setCode(current: String,newCode: String): Boolean {
        val cur = current.trim(); val next = newCode.trim(); if (next.length < MIN_LEN) return false
        if (!exists()) {
            if (cur.isNotEmpty()) return false
            val dek = VaultCrypto.randomBytes(32)
            try {
                writeData(0,dek,emptyList()); filler(1)
                writeHead(listOf(VaultHeader.seal(next,0,VaultHeader.PRIMARY,dek),VaultHeader.dummy(1)))
            } finally { dek.fill(0) }
            VaultBiometric.disable(appContext); return true
        }
        if (slots() == null && !migrate(cur) { true }) return false
        val head = slots() ?: return false
        val auth = VaultHeader.authenticate(cur,head) ?: return false
        return auth.use {
            if (auth.mode == VaultHeader.DESTROY || matchesOther(next,head,auth.slot)) return@use false
            val nextHead = head.toMutableList()
            nextHead[auth.slot] = VaultHeader.seal(next,auth.slot,auth.mode,auth.dek); writeHead(nextHead)
            if (auth.slot == 0) VaultBiometric.disable(appContext)
            true
        }
    }
    private fun matchesOther(code: String,head: List<VaultHeader.Slot>,slot: Int): Boolean {
        val tag = VaultCrypto.slotTag(code,1-slot)
        return try { MessageDigest.isEqual(tag,head[1-slot].tag) } finally { tag.fill(0) }
    }

    /** Caller must first load/migrate real private download keys and close private consumers. */
    @Synchronized fun configureDecoy(current: String,code: String?,mode: DecoyMode,allowed: () -> Boolean = { true }): Boolean {
        val head = slots() ?: return false
        val auth = VaultHeader.authenticate(current.trim(),head) ?: return false
        return auth.use {
            if (auth.slot != 0 || !allowed()) return@use false
            val next = code?.trim()
            if (next != null && (next.length < MIN_LEN || matchesOther(next,head,1))) return@use false
            val plain = VaultCrypto.open(auth.dek,AtomicFile(dataFile(0)).readFully())
            val real = try { decode(plain) } finally { plain.fill(0) }
            val dek = VaultCrypto.randomBytes(32)
            try {
                VaultCrypto.revokeSlot(1); revokedDownloads += VaultCrypto.revokePrivateObjects(1)
                val second = if (next == null) VaultHeader.dummy(1) else VaultHeader.seal(next,1,
                    if (mode == DecoyMode.SPACE) VaultHeader.SPACE else VaultHeader.DESTROY,dek)
                if (next == null) filler(1) else writeData(1,dek,emptyList())
                writeData(0,auth.dek,real.items,real.downloads,next != null)
                writeHead(listOf(head[0],second))
                opened?.takeIf { it.slot == 0 }?.decoyConfigured = next != null
                VaultBiometric.disable(appContext)
                true
            } finally { dek.fill(0) }
        }
    }

    /** Revoke every route to real plaintext BEFORE deleting any encrypted data. */
    private fun destroyPrimary(code: String,decoyDek: ByteArray) {
        VaultCrypto.revokeSlot(0)
        VaultBiometric.disable(appContext)
        VaultCrypto.retireLegacyWrap()
        revokedDownloads += VaultCrypto.revokePrivateObjects(0)
        lock()
        erase(dataFile(0)); filler(0)
        // Repeated entry is an ordinary empty space, including after an interrupted erasure.
        writeData(1,decoyDek,emptyList())
        writeHead(listOf(VaultHeader.dummy(0),VaultHeader.seal(code,1,VaultHeader.SPACE,decoyDek)))
    }
    @Synchronized fun takeRevokedDownloads(): List<String> = revokedDownloads.toList().also { revokedDownloads.clear() }

    @Synchronized fun add(title: String,url: String): Boolean {
        val o = opened ?: return false; if (o.items.any { it.url == url }) return false
        val next = listOf(VaultItem(title.ifBlank { url },url,System.currentTimeMillis()))+o.items
        restoreBookmarks(o,next); return true
    }
    fun contains(url: String) = opened?.items?.any { it.url == url } == true
    @Synchronized fun restoreBookmarks(expected: Opened,list: List<VaultItem>) {
        check(opened === expected); val next = list.distinctBy { it.url }
        writeData(expected.slot,expected.dek,next,expected.downloads,expected.decoyConfigured)
        expected.items.clear(); expected.items.addAll(next)
    }
    @Synchronized fun update(item: VaultItem,title: String,url: String) {
        val o = opened ?: return
        restoreBookmarks(o,o.items.map { if (it == item) it.copy(title = title,url = url) else it })
    }
    @Synchronized fun remove(item: VaultItem) { opened?.let { restoreBookmarks(it,it.items.filter { i -> i != item }) } }

    /** Deleting from the cover space never touches real data. */
    @Synchronized fun destroy(slot: Int = opened?.slot ?: 0) {
        if (slot == 1) {
            val head = slots() ?: return
            VaultCrypto.revokeSlot(1); revokedDownloads += VaultCrypto.revokePrivateObjects(1)
            if (opened?.slot == 1) lock()
            erase(dataFile(1)); filler(1); writeHead(listOf(head[0],VaultHeader.dummy(1)))
        } else {
            VaultCrypto.revokeSlot(0); VaultBiometric.disable(appContext); VaultCrypto.retireLegacyWrap()
            revokedDownloads += VaultCrypto.revokePrivateObjects(0)
            VaultCrypto.revokeSlot(1); revokedDownloads += VaultCrypto.revokePrivateObjects(1)
            lock(); erase(headFile); erase(dataFile(0)); erase(dataFile(1))
        }
    }
    private fun writeHead(head: List<VaultHeader.Slot>) = atomicWrite(headFile,VaultHeader.bytes(head))
    private fun filler(slot: Int) = atomicWrite(dataFile(slot),VaultCrypto.randomBytes(PAD+28))
    private fun writeData(slot: Int,dek: ByteArray,items: List<VaultItem>,downloads: String = "[]",configured: Boolean = false) {
        val arr = JSONArray(); items.forEach { arr.put(JSONObject().put("t",it.title).put("u",it.url).put("a",it.added)) }
        val json = JSONObject().put("b",arr).put("d",JSONArray(downloads)).put("c",configured).toString().toByteArray(Charsets.UTF_8)
        val buf = VaultCrypto.randomBytes(((json.size+4)/PAD+1)*PAD)
        ByteBuffer.wrap(buf).putInt(json.size).put(json)
        try { atomicWrite(dataFile(slot),VaultCrypto.seal(dek,buf)) } finally { json.fill(0); buf.fill(0) }
    }
    private fun decode(padded: ByteArray): Data {
        val len = ByteBuffer.wrap(padded).int; require(len in 0..padded.size-4)
        val text = String(padded,4,len,Charsets.UTF_8)
        val obj = if (text.trimStart().startsWith("{")) JSONObject(text) else null
        val arr = obj?.getJSONArray("b") ?: JSONArray(text)
        return Data((0 until arr.length()).map { arr.getJSONObject(it).let { o -> VaultItem(o.getString("t"),o.getString("u"),o.optLong("a")) } },
            obj?.optJSONArray("d")?.toString() ?: "[]",obj?.optBoolean("c") ?: false)
    }
    private fun erase(file: File) { AtomicFile(file).delete(); File(file.path+".tmp").delete() }
    private fun atomicWrite(file: File,bytes: ByteArray) {
        val atomic = AtomicFile(file); val out = atomic.startWrite()
        try { out.write(bytes); atomic.finishWrite(out) } catch (e: Throwable) { atomic.failWrite(out); throw e }
    }
    companion object { const val MIN_LEN = 6; private const val PAD = 16*1024 }
}
