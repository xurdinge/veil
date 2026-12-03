package app.veil.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Portable, authenticated format. No device key, plaintext file or password String is used. */
object BackupCodec {
    const val BLOCK = 64 * 1024
    const val PRIVATE_SIZE = 2 * 1024 * 1024
    const val MAX_JSON = 8 * 1024 * 1024
    const val MAX_FILE = 12 * 1024 * 1024
    const val HEADER_SIZE = 52
    private val magic = byteArrayOf(86,69,73,76,66,65,75,0)
    private val random = SecureRandom()

    class Decoded(val publicJson: ByteArray, val privateJson: ByteArray?) : AutoCloseable {
        override fun close() { publicJson.fill(0); privateJson?.fill(0) }
    }

    fun encode(publicJson: ByteArray, privateJson: ByteArray?, password: CharArray): ByteArray {
        var pub: ByteArray? = null; var priv: ByteArray? = null; var plain: ByteArray? = null; var key: ByteArray? = null
        try {
            require(password.size in 8..1024)
            pub = compress(publicJson)
            priv = privateJson?.let(::compress)
            require((priv?.size ?: 0) <= PRIVATE_SIZE - 4)
            val needed = 4 + pub.size + PRIVATE_SIZE
            plain = ByteArray(((needed + BLOCK - 1) / BLOCK) * BLOCK).also(random::nextBytes)
            ByteBuffer.wrap(plain).apply {
                putInt(pub.size); put(pub)
                putInt(priv?.size ?: 0); priv?.let { put(it) }
            }
            val salt = ByteArray(16).also(random::nextBytes)
            val nonce = ByteArray(12).also(random::nextBytes)
            val header = ByteBuffer.allocate(HEADER_SIZE).put(magic).putInt(1)
                .putInt(65536).putInt(3).putInt(1).put(salt).put(nonce).array()
            key = derive(password,salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce))
            cipher.updateAAD(header)
            return header + cipher.doFinal(plain)
        } finally {
            pub?.fill(0); priv?.fill(0); plain?.fill(0); key?.fill(0); password.fill('\u0000')
        }
    }

    fun decode(file: ByteArray, password: CharArray): Decoded {
        var key: ByteArray? = null; var plain: ByteArray? = null
        var pub: ByteArray? = null; var priv: ByteArray? = null
        try {
            require(password.size in 8..1024)
            require(file.size in (HEADER_SIZE + PRIVATE_SIZE + 16)..MAX_FILE)
            require((file.size - HEADER_SIZE - 16) % BLOCK == 0)
            val header = ByteBuffer.wrap(file,0,HEADER_SIZE)
            require(ByteArray(8).also(header::get).contentEquals(magic))
            // Never accept attacker-chosen KDF costs before authentication.
            require(header.int == 1 && header.int == 65536 && header.int == 3 && header.int == 1)
            val salt = ByteArray(16).also(header::get); val nonce = ByteArray(12).also(header::get)
            key = derive(password,salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce))
            cipher.updateAAD(file,0,HEADER_SIZE)
            plain = cipher.doFinal(file,HEADER_SIZE,file.size-HEADER_SIZE)
            val body = ByteBuffer.wrap(plain)
            val size = body.int
            require(size in 1..MAX_JSON && size <= body.remaining()-PRIVATE_SIZE)
            pub = inflate(plain,body.position(),size); body.position(body.position()+size)
            val privateSize = body.int
            require(privateSize in 0..(PRIVATE_SIZE-4))
            if (privateSize > 0) priv = inflate(plain,body.position(),privateSize)
            return Decoded(pub,priv).also { pub = null; priv = null }
        } finally {
            key?.fill(0); plain?.fill(0); password.fill('\u0000'); pub?.fill(0); priv?.fill(0)
        }
    }

    private fun derive(password: CharArray,salt: ByteArray): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(65536)
            .withIterations(3).withParallelism(1).withSalt(salt).build()
        try {
            return ByteArray(32).also { key -> Argon2BytesGenerator().apply { init(parameters) }.generateBytes(password,key) }
        } finally { parameters.clear() }
    }

    private class WipingOutput : ByteArrayOutputStream() {
        override fun close() { buf.fill(0); reset() }
    }
    private fun compress(input: ByteArray): ByteArray {
        require(input.size <= MAX_JSON)
        val output = WipingOutput()
        try {
            // finish(), rather than close(), keeps the owned buffer available for copying.
            GZIPOutputStream(output).use { gzip ->
                gzip.write(input); gzip.finish()
                return output.toByteArray()
            }
        } finally { output.close() }
    }
    private fun inflate(input: ByteArray,offset: Int,size: Int): ByteArray {
        val output = WipingOutput(); val chunk = ByteArray(8192)
        try {
            GZIPInputStream(input.inputStream(offset,size)).use { gzip ->
                while (true) {
                    val n = gzip.read(chunk); if (n < 0) break
                    require(output.size()+n <= MAX_JSON)
                    output.write(chunk,0,n)
                }
            }
            return output.toByteArray()
        } finally { output.close(); chunk.fill(0) }
    }
}
