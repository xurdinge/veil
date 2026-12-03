package app.veil.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Key hierarchy for the private space:
 *
 *   data  --AES-256-GCM-->  DEK (random)
 *   DEK   --AES-256-GCM-->  KEK = Argon2id(code, salt)
 *   that  --AES-256-GCM-->  hardware key in Android Keystore (never leaves the TEE)
 *
 * Both layers are needed to recover the DEK, so a copied file cannot be brute-forced
 * off the device. A second Keystore key (HMAC) lets the address bar check a code in
 * a few milliseconds without running Argon2 on every search.
 */
internal object VaultCrypto {
    private const val KS = "AndroidKeyStore"
    private const val WRAP_ALIAS = "veil.k1"
    private const val MAC_ALIAS = "veil.k2"
    private const val GCM_TAG_BITS = 128
    private const val IV_LEN = 12

    private val random = SecureRandom()

    /** Created at every first launch, whether or not a private space is ever set up. */
    fun ensureKeys() {
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        if (!ks.containsAlias(WRAP_ALIAS)) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS).apply {
                init(
                    KeyGenParameterSpec.Builder(
                        WRAP_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()
        }
        if (!ks.containsAlias(MAC_ALIAS)) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KS).apply {
                init(KeyGenParameterSpec.Builder(MAC_ALIAS, KeyProperties.PURPOSE_SIGN).build())
            }.generateKey()
        }
        for (slot in 0..1) ensureSlotKey(slot)
    }

    private fun key(alias: String): SecretKey {
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        return (ks.getEntry(alias, null) as KeyStore.SecretKeyEntry).secretKey
    }

    /** Initialising a Keystore MAC is the slow part, so keep one around (doFinal resets it). */
    private var mac: Mac? = null

    @Synchronized
    fun tag(code: String): ByteArray {
        val m = mac ?: Mac.getInstance("HmacSHA256").also {
            it.init(key(MAC_ALIAS))
            mac = it
        }
        return try {
            m.doFinal(("veil/tag/v1/" + code).toByteArray(Charsets.UTF_8))
        } catch (e: Exception) {
            mac = null
            throw e
        }
    }

    fun derive(code: String, salt: ByteArray): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(64 * 1024)
            .withIterations(2)
            .withParallelism(1)
            .build()
        val out = ByteArray(32)
        val bytes = code.toByteArray(Charsets.UTF_8)
        try { Argon2BytesGenerator().apply { init(params) }.generateBytes(bytes, out) }
        finally { bytes.fill(0); params.clear() }
        return out
    }

    fun slotTag(code: String,slot: Int): ByteArray = tag("slot/$slot/$code")
    private fun slotAlias(slot: Int): String { require(slot in 0..1); return "veil.slot.$slot" }
    @Synchronized private fun ensureSlotKey(slot: Int) {
        val alias = slotAlias(slot)
        val ks = KeyStore.getInstance(KS).apply { load(null) }
        if (!ks.containsAlias(alias)) KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,KS).apply {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    fun slotSeal(slot: Int,plain: ByteArray): ByteArray {
        ensureSlotKey(slot)
        return Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE,key(slotAlias(slot))); iv+doFinal(plain) }
    }
    fun slotOpen(slot: Int,blob: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE,key(slotAlias(slot)),GCMParameterSpec(128,blob,0,IV_LEN)); doFinal(blob,IV_LEN,blob.size-IV_LEN)
    }
    fun revokeSlot(slot: Int) { KeyStore.getInstance(KS).apply { load(null); deleteEntry(slotAlias(slot)) } }
    fun retireLegacyWrap() { KeyStore.getInstance(KS).apply { load(null); deleteEntry(WRAP_ALIAS) } }
    /** Namespace is created for every private task; no browsing names occur in aliases. */
    fun privateObjectAlias(slot: Int,id: String): String { require(slot in 0..1); return "veil.download.private.$slot.$id" }
    fun revokePrivateObjects(slot: Int): List<String> {
        val prefix = "veil.download.private.$slot."
        val store = KeyStore.getInstance(KS).apply { load(null) }
        val aliases = store.aliases().toList().filter { it.startsWith(prefix) }
        aliases.forEach(store::deleteEntry)
        return aliases.map { it.removePrefix(prefix) }
    }

    fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }

    /** Returns iv || ciphertext. */
    fun seal(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = randomBytes(IV_LEN)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
        return iv + c.doFinal(plain)
    }

    fun open(key: ByteArray, blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(GCM_TAG_BITS, blob, 0, IV_LEN))
        return c.doFinal(blob, IV_LEN, blob.size - IV_LEN)
    }

    /** Hardware layer. The Keystore picks the IV. */
    fun hwSeal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(WRAP_ALIAS))
        return c.iv + c.doFinal(plain)
    }

    fun hwOpen(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(WRAP_ALIAS), GCMParameterSpec(GCM_TAG_BITS, blob, 0, IV_LEN))
        return c.doFinal(blob, IV_LEN, blob.size - IV_LEN)
    }
}
