package app.veil.vault

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A separately wrapped DEK requires a fresh strong-biometric operation on every use. */
object VaultBiometric {
    private const val ALIAS = "veil_vault_bio"
    private var pending: Pair<CancellationSignal,(Cipher?) -> Unit>? = null
    private fun file(context: Context) = File(context.noBackupFilesDir,"gfx_shader.bio")
    fun isSupported(context: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
        Build.VERSION.SDK_INT >= 29 -> context.getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        Build.VERSION.SDK_INT >= 28 -> context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)
        else -> false
    }
    fun isEnrolled(context: Context) = file(context).isFile && isSupported(context)
    @Synchronized fun cancel() {
        val old = pending; pending = null
        old?.first?.cancel()
        if (Looper.myLooper() == Looper.getMainLooper()) old?.second?.invoke(null)
        else Handler(Looper.getMainLooper()).post { old?.second?.invoke(null) }
    }
    fun disable(context: Context) {
        cancel()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        file(context).delete()
        File(file(context).path+".tmp").delete()
    }
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) spec.setUserAuthenticationParameters(0,KeyProperties.AUTH_BIOMETRIC_STRONG)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply { init(spec.build()) }.generateKey()
    }
    private fun authenticate(context: Context,cipher: Cipher,title: String,cancel: String,done: (Cipher?) -> Unit) {
        if (Build.VERSION.SDK_INT < 28) { done(null); return }
        VaultBiometric.cancel()
        val signal = CancellationSignal(); val finished = AtomicBoolean()
        val finish: (Cipher?) -> Unit = { result ->
            if (finished.compareAndSet(false,true)) { if (pending?.first === signal) pending = null; done(result) }
        }
        pending = signal to finish
        try {
            val builder = BiometricPrompt.Builder(context).setTitle(title).setNegativeButton(cancel,context.mainExecutor) { _,_ -> finish(null) }
            if (Build.VERSION.SDK_INT >= 30) builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            builder.build().authenticate(BiometricPrompt.CryptoObject(cipher),signal,context.mainExecutor,object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { finish(result.cryptoObject?.cipher) }
                override fun onAuthenticationError(code: Int,message: CharSequence?) { finish(null) }
            })
        } catch (_: Exception) { finish(null) }
    }
    fun enable(context: Context,opened: Vault.Opened,title: String,cancel: String,onResult: (Boolean) -> Unit) {
        val dek = opened.dek
        if (opened.slot != 0 || !isSupported(context) || dek.size != 32) { onResult(false); return }
        val copy = dek.copyOf()
        val cipher = runCatching { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key()) } }.getOrNull()
        if (cipher == null) { copy.fill(0); disable(context); onResult(false); return }
        authenticate(context,cipher,title,cancel) { authenticated ->
            val ok = try {
                if (authenticated == null) false else {
                    val wrapped = authenticated.doFinal(copy); val iv = authenticated.iv
                    val target = file(context); val temp = File(target.parentFile,target.name+".tmp")
                    try { temp.writeBytes(byteArrayOf(iv.size.toByte())+iv+wrapped); check(temp.renameTo(target)); true }
                    finally { temp.delete(); wrapped.fill(0) }
                }
            } catch (_: Exception) { false } finally { copy.fill(0) }
            onResult(ok)
        }
    }
    fun unlock(context: Context,title: String,cancel: String,onDek: (ByteArray?) -> Unit) {
        if (!isEnrolled(context)) { onDek(null); return }
        val blob = runCatching { file(context).readBytes() }.getOrNull()
        if (blob == null || blob.size !in 30..256) { disable(context); onDek(null); return }
        val length = blob[0].toInt() and 255
        if (length !in 12..16 || blob.size <= length+17) { disable(context); onDek(null); return }
        val cipher = runCatching { Cipher.getInstance("AES/GCM/NoPadding").apply {
            val stored = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS,null) as SecretKey
            init(Cipher.DECRYPT_MODE,stored,GCMParameterSpec(128,blob.copyOfRange(1,length+1)))
        } }.getOrNull()
        if (cipher == null) { blob.fill(0); disable(context); onDek(null); return }
        authenticate(context,cipher,title,cancel) { authenticated ->
            val dek = try { authenticated?.doFinal(blob.copyOfRange(length+1,blob.size))?.takeIf { it.size == 32 } } catch (_: Exception) { null }
            finally { blob.fill(0) }
            onDek(dek)
        }
    }
}
