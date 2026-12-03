package app.veil.vault

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

data class VaultItem(val title: String, val url: String, val added: Long)

/**
 * The private space. Nothing in the UI points here; it opens only when the address bar
 * receives the exact code. Wrong input is treated as an ordinary search/URL.
 *
 * Files live in noBackupFilesDir under names that say nothing about their purpose.
 * The data file is padded to 16 KiB steps so its size does not reveal how many items it holds.
 */
class Vault(context: Context) {
    private val appContext = context.applicationContext
    private val dir = context.noBackupFilesDir
    private val headFile = File(dir, "gfx_shader.idx")
    private val dataFile = File(dir, "gfx_shader.bin")

    class Opened(internal var dek: ByteArray, val items: SnapshotStateList<VaultItem>, internal var downloads: String = "[]")

    var opened by mutableStateOf<Opened?>(null)
        private set

    private class Head(val salt: ByteArray, val tag: ByteArray, val wrapped: ByteArray)

    fun exists() = headFile.exists() && dataFile.exists()

    /** Fast check (HMAC in the Keystore). Runs for every address-bar submit; call off the main thread. */
    fun matches(input: String): Boolean {
        val code = input.trim()
        if (code.length < MIN_LEN) return false
        // No private space yet: skip the Keystore round trip entirely.
        val head = readHead() ?: return false
        val candidate = runCatching { VaultCrypto.tag(code) }.getOrNull() ?: return false
        return MessageDigest.isEqual(candidate, head.tag)
    }

    /** Slow (Argon2id). Call off the main thread. */
    @Synchronized
    fun unlock(input: String,allowed: () -> Boolean = { true }): Boolean {
        val code = input.trim()
        val head = readHead() ?: return false
        val dek = unwrap(code, head) ?: return false
        return try { unlockWithDek(dek,allowed) } finally { dek.fill(0) }
    }

    @Synchronized
    fun unlockWithDek(dek: ByteArray,allowed: () -> Boolean = { true }): Boolean {
        if (dek.size != 32) return false
        val copy = dek.copyOf()
        val decoded = runCatching { decode(VaultCrypto.open(copy, dataFile.readBytes())) }.getOrNull()
        if (decoded == null || !allowed()) { copy.fill(0); return false }
        opened?.dek?.fill(0)
        opened = Opened(copy, mutableStateListOf<VaultItem>().apply { addAll(decoded.first) }, decoded.second)
        return true
    }

    @Synchronized
    fun downloadIndex(): String? = opened?.downloads

    @Synchronized
    fun saveDownloads(index: String, expected: Opened? = opened): Boolean {
        val o = opened ?: return false
        if (o !== expected) return false
        o.downloads = index
        writeData(o.dek, o.items)
        return true
    }

    @Synchronized
    fun lock() {
        opened?.dek?.fill(0)
        opened = null
    }

    /**
     * Single entry point for the hidden setup sheet. The sheet looks identical whether or not a
     * space exists; the outcome is a plain true/false.
     *  - No space yet: current must be empty -> creates one.
     *  - Space exists: current must be the code -> re-keys to the new code.
     */
    @Synchronized
    fun setCode(current: String, newCode: String): Boolean {
        val cur = current.trim()
        val next = newCode.trim()
        if (next.length < MIN_LEN) return false
        if (!exists()) {
            if (cur.isNotEmpty()) return false
            val dek = VaultCrypto.randomBytes(32)
            try { writeHead(next, dek); writeData(dek, emptyList()) }
            finally { dek.fill(0) }
            VaultBiometric.disable(appContext)
            return true
        }
        val head = readHead() ?: return false
        val dek = unwrap(cur, head) ?: return false
        try {
            writeHead(next, dek)
            opened?.let { if (!it.dek.contentEquals(dek)) { it.dek.fill(0); it.dek = dek.copyOf() } }
        } finally { dek.fill(0) }
        VaultBiometric.disable(appContext)
        return true
    }

    @Synchronized
    fun add(title: String, url: String): Boolean {
        val o = opened ?: return false
        if (o.items.any { it.url == url }) return false
        o.items.add(0, VaultItem(title.ifBlank { url }, url, System.currentTimeMillis()))
        writeData(o.dek, o.items)
        return true
    }

    fun contains(url: String) = opened?.items?.any { it.url == url } == true

    /** The expected handle prevents importing into a space locked or replaced during the operation. */
    @Synchronized
    fun restoreBookmarks(expected: Opened, list: List<VaultItem>) {
        check(opened === expected)
        val next = list.distinctBy { it.url }
        writeData(expected.dek,next,expected.downloads)
        expected.items.clear(); expected.items.addAll(next)
    }

    @Synchronized
    fun update(item: VaultItem, title: String, url: String) {
        val o = opened ?: return
        val i = o.items.indexOf(item)
        if (i < 0) return
        o.items[i] = item.copy(title = title, url = url)
        writeData(o.dek, o.items)
    }

    @Synchronized
    fun remove(item: VaultItem) {
        val o = opened ?: return
        o.items.remove(item)
        writeData(o.dek, o.items)
    }

    /** Erases the space completely. */
    @Synchronized
    fun destroy() {
        VaultBiometric.disable(appContext)
        lock()
        listOf(headFile, dataFile).forEach { f ->
            if (f.exists()) {
                runCatching { f.writeBytes(ByteArray(f.length().toInt())) }
                f.delete()
            }
        }
    }

    private fun unwrap(code: String, head: Head): ByteArray? = runCatching {
        val inner = VaultCrypto.hwOpen(head.wrapped)
        val kek = VaultCrypto.derive(code, head.salt)
        try {
            VaultCrypto.open(kek, inner)
        } finally {
            kek.fill(0)
        }
    }.getOrNull()

    private fun writeHead(code: String, dek: ByteArray) {
        val salt = VaultCrypto.randomBytes(16)
        val kek = VaultCrypto.derive(code, salt)
        val wrapped = try {
            VaultCrypto.hwSeal(VaultCrypto.seal(kek, dek))
        } finally {
            kek.fill(0)
        }
        val tag = VaultCrypto.tag(code)
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use {
            it.writeByte(1)
            it.write(salt)
            it.write(tag)
            it.writeShort(wrapped.size)
            it.write(wrapped)
        }
        atomicWrite(headFile, out.toByteArray())
    }

    private fun readHead(): Head? = runCatching {
        if (!exists()) return null
        DataInputStream(headFile.inputStream()).use {
            require(it.readByte().toInt() == 1)
            val salt = ByteArray(16).also { b -> it.readFully(b) }
            val tag = ByteArray(32).also { b -> it.readFully(b) }
            val wrapped = ByteArray(it.readUnsignedShort()).also { b -> it.readFully(b) }
            Head(salt, tag, wrapped)
        }
    }.getOrNull()

    private fun writeData(dek: ByteArray, items: List<VaultItem>, downloads: String = opened?.downloads ?: "[]") {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("t", it.title).put("u", it.url).put("a", it.added)) }
        val json = JSONObject().put("b", arr).put("d", JSONArray(downloads)).toString().toByteArray(Charsets.UTF_8)
        val size = ((json.size + 4) / PAD + 1) * PAD
        val buf = ByteBuffer.allocate(size).putInt(json.size).put(json)
        try { atomicWrite(dataFile, VaultCrypto.seal(dek, buf.array())) }
        finally { json.fill(0); buf.array().fill(0) }
    }

    private fun decode(padded: ByteArray): Pair<List<VaultItem>, String> {
        val bb = ByteBuffer.wrap(padded)
        val len = bb.int
        val text = String(padded, 4, len, Charsets.UTF_8)
        val obj = if (text.trimStart().startsWith("{")) JSONObject(text) else null
        val arr = obj?.getJSONArray("b") ?: JSONArray(text)
        val items = (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            VaultItem(o.getString("t"), o.getString("u"), o.optLong("a"))
        }
        return items to (obj?.optJSONArray("d")?.toString() ?: "[]")
    }

    private fun atomicWrite(f: File, bytes: ByteArray) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    companion object {
        const val MIN_LEN = 6
        private const val PAD = 16 * 1024
    }
}
