package app.veil.backup

import org.junit.Assert.*
import org.junit.Test

class BackupCodecTest {
    private fun password() = "口令 test 1234".toCharArray()
    @Test fun portableRoundTripAndWiping() {
        val pass = password()
        val pub = "{\"v\":1,\"title\":\"收藏\"}".toByteArray()
        val private = "{\"bookmarks\":[]}".toByteArray()
        val file = BackupCodec.encode(pub,private,pass)
        assertTrue(pass.all { it == '\u0000' })
        val decoded = BackupCodec.decode(file,password())
        assertArrayEquals(pub,decoded.publicJson); assertArrayEquals(private,decoded.privateJson)
        decoded.close()
        assertTrue(decoded.publicJson.all { it == 0.toByte() }); assertTrue(decoded.privateJson!!.all { it == 0.toByte() })
    }
    @Test fun fixedPrivateSlotDoesNotRevealPresenceOrCount() {
        val public = "{}".toByteArray()
        val absent = BackupCodec.encode(public,null,password())
        val empty = BackupCodec.encode(public,"{\"bookmarks\":[]}".toByteArray(),password())
        val many = BackupCodec.encode(public,ByteArray(500000) { 'x'.code.toByte() },password())
        assertEquals(absent.size,empty.size); assertEquals(absent.size,many.size)
        assertEquals(0,(absent.size-BackupCodec.HEADER_SIZE-16)%BackupCodec.BLOCK)
        assertFalse(absent.contentEquals(BackupCodec.encode(public,null,password())))
        BackupCodec.decode(absent,password()).use { assertNull(it.privateJson) }
    }
    @Test fun rejectsWrongPasswordTamperingAndHostileCosts() {
        val file = BackupCodec.encode("{}".toByteArray(),null,password())
        val wrong = "wrong password".toCharArray()
        assertThrows(Exception::class.java) { BackupCodec.decode(file,wrong) }
        assertTrue(wrong.all { it == '\u0000' })
        for (index in listOf(0,12,28,44,BackupCodec.HEADER_SIZE+10,file.lastIndex)) {
            val changed = file.copyOf(); changed[index] = (changed[index].toInt() xor 64).toByte()
            assertThrows(Exception::class.java) { BackupCodec.decode(changed,password()) }
        }
        assertThrows(Exception::class.java) { BackupCodec.decode(file.copyOf(file.size-1),password()) }
    }
    @Test fun refusesOversizeAndShortSecretsWithoutKeepingPasswords() {
        val short = charArrayOf('a')
        assertThrows(Exception::class.java) { BackupCodec.decode(byteArrayOf(),short) }
        assertTrue(short.all { it == '\u0000' })
        val pass = password()
        assertThrows(Exception::class.java) { BackupCodec.encode(ByteArray(BackupCodec.MAX_JSON+1),null,pass) }
        assertTrue(pass.all { it == '\u0000' })
    }
}
