package app.veil.vault

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Fixed-size slots: neither configuration nor slot type is stored outside authenticated ciphertext. */
internal object VaultHeader {
    const val SLOT_SIZE = 256
    const val SIZE = 1+2*SLOT_SIZE
    const val PAYLOAD_SIZE = 64
    const val PRIMARY = 0
    const val SPACE = 1
    const val DESTROY = 2
    private const val WRAPPED_SIZE = PAYLOAD_SIZE+56
    data class Slot(val salt: ByteArray,val tag: ByteArray,val wrapped: ByteArray,val padding: ByteArray)
    class Auth(val slot: Int,val mode: Int,val dek: ByteArray) : AutoCloseable { override fun close() { dek.fill(0) } }
    fun read(bytes: ByteArray): List<Slot> {
        require(bytes.size == SIZE && bytes[0] == 2.toByte())
        val buffer = ByteBuffer.wrap(bytes).apply { get() }
        fun take(n: Int) = ByteArray(n).also(buffer::get)
        return List(2) { Slot(take(16),take(32),take(WRAPPED_SIZE),take(SLOT_SIZE-48-WRAPPED_SIZE)) }
    }
    fun bytes(slots: List<Slot>): ByteArray {
        require(slots.size == 2)
        return ByteBuffer.allocate(SIZE).apply { put(2); slots.forEach { put(it.salt); put(it.tag); put(it.wrapped); put(it.padding) } }.array()
    }
    fun dummy(slot: Int): Slot {
        val inner = VaultCrypto.randomBytes(PAYLOAD_SIZE+28)
        return try { Slot(VaultCrypto.randomBytes(16),VaultCrypto.randomBytes(32),VaultCrypto.slotSeal(slot,inner),VaultCrypto.randomBytes(SLOT_SIZE-48-WRAPPED_SIZE)) }
        finally { inner.fill(0) }
    }
    fun seal(code: String,slot: Int,mode: Int,dek: ByteArray): Slot {
        require(dek.size == 32 && (slot == 0 && mode == PRIMARY || slot == 1 && mode in SPACE..DESTROY))
        val salt = VaultCrypto.randomBytes(16)
        val kek = VaultCrypto.derive(code,salt)
        val plain = VaultCrypto.randomBytes(PAYLOAD_SIZE).also { ByteBuffer.wrap(it).putInt(mode).put(dek) }
        var inner: ByteArray? = null
        return try { inner = VaultCrypto.seal(kek,plain)
            Slot(salt,VaultCrypto.slotTag(code,slot),VaultCrypto.slotSeal(slot,inner),VaultCrypto.randomBytes(SLOT_SIZE-48-WRAPPED_SIZE))
        } finally { kek.fill(0); plain.fill(0); inner?.fill(0) }
    }
    fun matches(code: String,slots: List<Slot>): Boolean {
        var found = false
        for (index in 0..1) {
            val tag = VaultCrypto.slotTag(code,index)
            try { found = MessageDigest.isEqual(tag,slots[index].tag) or found } finally { tag.fill(0) }
        }
        return found
    }
    /** Both KDFs and both hardware / password decryptions run, even for a filler or wrong code. */
    fun authenticate(code: String,slots: List<Slot>,derive: (String,ByteArray)->ByteArray = VaultCrypto::derive): Auth? {
        val results = arrayOfNulls<Auth>(2)
        try {
            for (index in 0..1) {
                val slot = slots[index]
                val kek = derive(code,slot.salt)
                var inner: ByteArray? = null; var plain: ByteArray? = null
                val tag = VaultCrypto.slotTag(code,index)
                try {
                    inner = runCatching { VaultCrypto.slotOpen(index,slot.wrapped) }.getOrElse { VaultCrypto.randomBytes(PAYLOAD_SIZE+28) }
                    plain = runCatching { VaultCrypto.open(kek,inner) }.getOrNull()
                    if (plain?.size == PAYLOAD_SIZE && MessageDigest.isEqual(tag,slot.tag)) {
                        val mode = ByteBuffer.wrap(plain).int
                        if (index == 0 && mode == PRIMARY || index == 1 && mode in SPACE..DESTROY)
                            results[index] = Auth(index,mode,plain.copyOfRange(4,36))
                    }
                } finally { kek.fill(0); tag.fill(0); inner?.fill(0); plain?.fill(0) }
            }
            val selected = results.firstOrNull { it != null }
            for (result in results) if (result !== selected) result?.close()
            return selected
        } catch (e: Throwable) { results.forEach { it?.close() }; throw e }
    }
}
