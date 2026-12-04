package app.veil.vault

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import app.veil.browser.Resource
import app.veil.browser.ResourceKind
import app.veil.download.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.util.UUID

/** Uses only emulator test data; copied ciphertext is kept to verify key revocation. */
class DecoyVaultTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var root: File
    private lateinit var vault: Vault
    private val real = "real fixture code 123"
    private val cover = "cover fixture code 456"
    @Before fun setup() {
        check(android.os.Build.MODEL.contains("sdk",true))
        root = File(base.noBackupFilesDir,"decoy-fixture").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getNoBackupFilesDir() = root }
        vault = Vault(context); vault.destroy(); VaultCrypto.ensureKeys()
    }
    @After fun cleanup() { vault.destroy(0); root.deleteRecursively() }
    private fun head() = File(root,"gfx_shader.idx").readBytes()
    private fun ks() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun create() { assertTrue(vault.setCode("",real)); assertTrue(vault.unlock(real)) }
    private fun configure(mode: Vault.DecoyMode = Vault.DecoyMode.SPACE) = assertTrue(vault.configureDecoy(real,cover,mode))

    @Test fun fixedSlotsAndBothPasswordChecksForEveryOutcome() {
        create()
        val before = head(); assertEquals(VaultHeader.SIZE,before.size)
        assertEquals(256,VaultHeader.SLOT_SIZE)
        configure()
        assertEquals(before.size,head().size)
        val slots = VaultHeader.read(head())
        for ((code,slot) in listOf(real to 0,cover to 1,"incorrect code" to null)) {
            var passes = 0
            val result = VaultHeader.authenticate(code,slots) { text,salt -> passes++; VaultCrypto.derive(text,salt) }
            assertEquals(2,passes); assertEquals(slot,result?.slot); result?.close()
        }
        assertTrue(vault.configureDecoy(real,null,Vault.DecoyMode.SPACE))
        assertEquals(before.size,head().size); assertFalse(vault.matches(cover))
        assertTrue(ks().containsAlias("veil.slot.0")); assertTrue(ks().containsAlias("veil.slot.1"))
    }

    @Test fun spacesAndBiometricKeysAreIndependent() {
        create(); vault.add("Real secret","https://real.example/secret")
        val realKey = vault.opened!!.dek.copyOf()
        configure(); assertTrue(vault.unlock(cover)); assertTrue(vault.inDecoy); assertTrue(vault.opened!!.items.isEmpty())
        vault.add("Ordinary cover","https://cover.example/")
        val coverKey = vault.opened!!.dek.copyOf()
        var enrolled: Boolean? = null
        VaultBiometric.enable(base,vault.opened!!,"Fixture","Cancel") { enrolled = it }
        assertEquals(false,enrolled)
        assertFalse(vault.unlockWithDek(coverKey)); assertTrue(vault.inDecoy)
        assertTrue(vault.unlockWithDek(realKey)); assertFalse(vault.inDecoy)
        assertEquals("Real secret",vault.opened!!.items.single().title)
        assertTrue(vault.unlock(cover)); assertEquals("Ordinary cover",vault.opened!!.items.single().title)
        assertFalse(vault.configureDecoy(cover,"replacement fixture",Vault.DecoyMode.DESTROY))
        assertTrue(vault.setCode(cover,"new cover code")); assertFalse(vault.matches(cover)); assertTrue(vault.unlock("new cover code"))
        assertEquals("Ordinary cover",vault.opened!!.items.single().title)
        vault.destroy(1); assertTrue(vault.unlock(real)); assertEquals("Real secret",vault.opened!!.items.single().title)
        realKey.fill(0); coverKey.fill(0)
    }

    @Test fun duplicateWrongAndCancelledCodesCannotDestroyAnything() {
        create(); vault.add("Keep","https://keep.example/")
        assertFalse(vault.configureDecoy(real,real,Vault.DecoyMode.DESTROY))
        configure(Vault.DecoyMode.DESTROY)
        assertFalse(vault.setCode(real,cover))
        assertFalse(vault.unlock("wrong code 123"))
        assertFalse(vault.unlock(cover) { false })
        assertFalse(vault.unlockPrimary(cover))
        assertFalse(vault.unlockForRestore(cover))
        assertTrue(vault.unlock(real)); assertEquals("Keep",vault.opened!!.items.single().title)
        assertTrue(vault.matches(cover))
    }

    private fun task(private: Boolean,slot: Int,store: DownloadStore): DownloadTask {
        val id = UUID.randomUUID().toString()
        val task = DownloadTask(id,private,CryptoFile.key(),1,Resource("https://fixture.example/$id","video/mp4",4,
            ResourceKind.VIDEO,emptyMap(),"","fixture",private)).apply { privateSlot = slot }
        val pending = store.begin(task); pending.writer.write(byteArrayOf(1,2,3,4)); task.parts = listOf(store.commit(pending,0))
        pending.writer.close(); task.state = DownloadState.COMPLETE; return task
    }

    @Test fun destructionRevokesCopiedHeaderAndPrivateDownloadsButKeepsOrdinaryFiles() {
        create()
        val context = object : ContextWrapper(base) { override fun getNoBackupFilesDir() = root }
        val store = DownloadStore(context,vault); store.initialize(true)
        val normal = task(false,-1,store); val secret = task(true,0,store)
        store.save(listOf(normal,secret),privateVersion = store.nextPrivateSession(),opened = vault.opened)
        val oldBlob = store.blob(secret.parts.single().id); val normalBlob = store.blob(normal.parts.single().id)
        configure(Vault.DecoyMode.DESTROY); val oldHead = VaultHeader.read(head())
        assertTrue(vault.unlock(cover)); assertTrue(vault.inDecoy); assertTrue(vault.opened!!.items.isEmpty())
        assertNull(VaultHeader.authenticate(real,oldHead))
        assertFalse(ks().containsAlias(VaultCrypto.privateObjectAlias(0,secret.id)))
        assertFalse(ks().containsAlias("veil.k1")); assertFalse(vault.matches(real)); assertFalse(vault.unlock(real))
        val revoked = vault.takeRevokedDownloads(); assertTrue(secret.id in revoked)
        store.reapRevoked(revoked); assertFalse(oldBlob.exists()); assertTrue(normalBlob.exists())
        // Startup also recognizes the independent private namespace and retains cover files.
        val decoyTask = task(true,1,store)
        store.save(listOf(normal,decoyTask),privateVersion = store.nextPrivateSession(),opened = vault.opened)
        val coverBlob = store.blob(decoyTask.parts.single().id)
        val reopened = DownloadStore(context,vault); assertEquals(1,reopened.initialize().size)
        assertTrue(coverBlob.exists()); assertEquals(decoyTask.id,reopened.privateTasks().single().id)
        vault.lock(); assertTrue(vault.unlock(cover)); assertTrue(vault.inDecoy)
        normal.key.fill(0); secret.key.fill(0); decoyTask.key.fill(0); store.eraseAll()
    }

    @Test fun legacyHeaderAndDownloadWrappersMigrateWithoutLosingData() {
        create(); vault.add("Legacy bookmark","https://legacy.example/")
        val context = object : ContextWrapper(base) { override fun getNoBackupFilesDir() = root }
        val store = DownloadStore(context,vault); store.initialize(true)
        // Reproduce the old shared download namespace and its JSON without a slot field.
        val download = task(false,-1,store)
        store.save(listOf(download))
        val masterBlob = File(store.directory,".key").readBytes()
        val master = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").run {
            init(javax.crypto.Cipher.DECRYPT_MODE,ks().getKey("veil.download.master",null),javax.crypto.spec.GCMParameterSpec(128,masterBlob,0,12))
            doFinal(masterBlob,12,masterBlob.size-12)
        }
        val records = try { JSONArray(String(VaultCrypto.open(master,File(store.directory,".index").readBytes()))) } finally { master.fill(0) }
        records.getJSONObject(0).remove("ps")
        val dek = vault.opened!!.dek.copyOf(); val salt = VaultCrypto.randomBytes(16)
        val kek = VaultCrypto.derive(real,salt)
        val wrapped = VaultCrypto.hwSeal(VaultCrypto.seal(kek,dek)); kek.fill(0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeByte(1); it.write(salt); it.write(VaultCrypto.tag(real)); it.writeShort(wrapped.size); it.write(wrapped) }
        val json = JSONObject().put("b",JSONArray().put(JSONObject().put("t","Legacy bookmark").put("u","https://legacy.example/").put("a",1)))
            .put("d",records).toString().toByteArray()
        val padded = ByteBuffer.allocate(16*1024).putInt(json.size).put(json).array()
        File(root,"gfx_shader.idx").writeBytes(bytes.toByteArray()); File(root,"gfx_shader.bin").writeBytes(VaultCrypto.seal(dek,padded))
        vault.lock(); assertTrue(vault.matches(real)); assertTrue(vault.unlock(real))
        assertEquals(VaultHeader.SIZE,head().size); assertFalse(ks().containsAlias("veil.k1"))
        assertEquals("Legacy bookmark",vault.opened!!.items.single().title)
        val loaded = store.privateTasks(); assertEquals(download.id,loaded.single().id)
        store.save(loaded,privateVersion = store.nextPrivateSession(),opened = vault.opened)
        assertFalse(ks().containsAlias("veil.download.object."+download.id))
        assertTrue(ks().containsAlias(VaultCrypto.privateObjectAlias(0,download.id)))
        val read = store.privateTasks().single()
        store.reader(read,read.parts).use { reader -> val data = ByteArray(4); assertEquals(4,reader.read(0,data,0,4)); assertArrayEquals(byteArrayOf(1,2,3,4),data) }
        dek.fill(0); padded.fill(0); json.fill(0); download.key.fill(0); loaded.forEach { it.key.fill(0) }; read.key.fill(0); store.eraseAll()
    }
}
