package app.veil.download.bt

import app.veil.download.CryptoFile
import bt.data.StorageUnit
import bt.net.buffer.ByteBufferView
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Fixed-size authenticated random-access blocks. Every rewrite uses a fresh nonce. */
internal class EncryptedTorrentUnit(file:File,fileKey:ByteArray,private val unit:Int,private val limit:Long,
    private val beforeWrite:(Int)->Unit={}):StorageUnit {
    private val disk=RandomAccessFile(file,"rw")
    private val key=Mac.getInstance("HmacSHA256").run{init(SecretKeySpec(fileKey,"HmacSHA256"));doFinal("veil/torrent/v1/$unit".toByteArray())}
    private val random=SecureRandom()
    private var closed=false
    companion object {private const val BLOCK=CryptoFile.BLOCK;private const val SLOT=12+BLOCK+16}
    private fun associated(index:Long)=ByteBuffer.allocate(20).putInt(unit).putLong(limit).putLong(index).array()
    private fun load(index:Long):ByteArray {
        check(!closed)
        val offset=Math.multiplyExact(index,SLOT.toLong())
        if(offset>=disk.length())return ByteArray(BLOCK)
        require(disk.length()-offset>=SLOT){"Truncated encrypted block"}
        disk.seek(offset)
        val nonce=ByteArray(12).also(disk::readFully)
        val encrypted=ByteArray(BLOCK+16).also(disk::readFully)
        if(nonce.all{it==0.toByte()}&&encrypted.all{it==0.toByte()})return ByteArray(BLOCK)
        return Cipher.getInstance("AES/GCM/NoPadding").run{
            init(Cipher.DECRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));updateAAD(associated(index));doFinal(encrypted)
        }
    }
    private fun save(index:Long,plain:ByteArray){
        val nonce=ByteArray(12).also(random::nextBytes)
        val encrypted=Cipher.getInstance("AES/GCM/NoPadding").run{
            init(Cipher.ENCRYPT_MODE,SecretKeySpec(key,"AES"),GCMParameterSpec(128,nonce));updateAAD(associated(index));doFinal(plain)
        }
        disk.seek(Math.multiplyExact(index,SLOT.toLong()));disk.write(nonce);disk.write(encrypted)
    }
    @Synchronized override fun readBlock(buffer:ByteBuffer,offset:Long):Int {
        val total=buffer.remaining();require(offset>=0&&offset<=limit-total)
        var at=offset
        while(buffer.hasRemaining()){
            val data=load(at/BLOCK)
            try{val inside=(at%BLOCK).toInt();val n=minOf(buffer.remaining(),BLOCK-inside);buffer.put(data,inside,n);at+=n}
            finally{data.fill(0)}
        }
        return total
    }
    @Synchronized override fun writeBlock(buffer:ByteBuffer,offset:Long):Int {
        val total=buffer.remaining();require(offset>=0&&offset<=limit-total)
        beforeWrite(total)
        var at=offset
        while(buffer.hasRemaining()){
            val data=load(at/BLOCK)
            try{val inside=(at%BLOCK).toInt();val n=minOf(buffer.remaining(),BLOCK-inside);buffer.get(data,inside,n);save(at/BLOCK,data);at+=n}
            finally{data.fill(0)}
        }
        return total
    }
    override fun writeBlock(buffer:ByteBufferView,offset:Long):Int {
        val bytes=ByteArray(buffer.remaining())
        return try{buffer.get(bytes);writeBlock(ByteBuffer.wrap(bytes),offset)}finally{bytes.fill(0)}
    }
    override fun capacity()=limit
    override fun size()=limit
    @Synchronized fun flush(){if(!closed)disk.fd.sync()}
    fun input():InputStream=object:InputStream(){
        private var at=0L
        override fun read():Int{val one=ByteArray(1);return if(read(one)<0)-1 else one[0].toInt()and 255}
        override fun read(bytes:ByteArray,offset:Int,count:Int):Int{
            if(count==0)return 0
            if(at>=limit)return -1
            val n=minOf(count.toLong(),limit-at).toInt();readBlock(ByteBuffer.wrap(bytes,offset,n),at);at+=n;return n
        }
    }
    @Synchronized override fun close(){if(!closed){closed=true;key.fill(0);disk.close()}}
}
