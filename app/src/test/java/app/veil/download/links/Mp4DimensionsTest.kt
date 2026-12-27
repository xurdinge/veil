package app.veil.download.links

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class Mp4DimensionsTest {
    private fun box(type:String,body:ByteArray)=ByteBuffer.allocate(body.size+8)
        .putInt(body.size+8).put(type.toByteArray()).put(body).array()
    private val ftyp=box("ftyp","isom0000".toByteArray())
    private val video=box("trak",box("tkhd",ByteBuffer.allocate(96).put(0,1.toByte())
        .putInt(88,1080 shl 16).putInt(92,1920 shl 16).array()))
    private fun inspect(data:ByteArray,cursor:Mp4Dimensions.Cursor=Mp4Dimensions.Cursor()):Mp4Dimensions.Header {
        val start=cursor.offset.toInt()
        return checkNotNull(Mp4Dimensions.inspect(data.copyOfRange(start,minOf(data.size,start+65536)),
            data.size.toLong(),cursor))
    }

    @Test fun skipsLargeMediaAndAudioTablesWithoutReadingSamples() {
        val mdat=box("mdat",ByteArray(72000))
        val audio=box("trak",box("tkhd",ByteArray(84))+box("mdia",ByteArray(133912)))
        val file=ftyp+mdat+box("moov",audio+video)
        val movie=checkNotNull(inspect(file).next)
        assertEquals((ftyp.size+mdat.size).toLong(),movie.offset)
        val next=checkNotNull(inspect(file,movie).next)
        assertEquals(movie.offset+8+audio.size,next.offset)
        assertEquals(file.size.toLong(),next.movieEnd)
        assertEquals(Mp4Dimensions.Size(1080,1920),inspect(file,next).size)
    }

    @Test fun resumesAtAHeaderThatStraddlesTheBoundary() {
        for(bytesInFirstRead in listOf(2,8,32,105)){
            val padding=box("free",ByteArray(65536-ftyp.size-8-8-bytesInFirstRead))
            val file=ftyp+box("moov",padding+video)
            val next=checkNotNull(inspect(file).next)
            assertEquals(65536L-bytesInFirstRead,next.offset)
            assertEquals(Mp4Dimensions.Size(1080,1920),inspect(file,next).size)
        }
    }

    @Test fun corruptLengthsCannotSendTheNextReadOutsideTheMovie() {
        val track=ByteBuffer.allocate(16).putInt(1).put("trak".toByteArray()).putLong(Long.MAX_VALUE).array()
        val header=inspect(ftyp+box("moov",track)+box("mdat",video))
        assertNull(header.size)
        assertNull(header.next)
        assertNull(Mp4Dimensions.inspect(ByteArray(7),7))
    }
}
