package app.veil.qr

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

object QrImage {
    fun bitmap(url: String): Bitmap {
        val matrix = QrCode.encode(url)
        val scale = (1024/matrix.width).coerceAtLeast(4)
        val size = matrix.width*scale
        val pixels = IntArray(size*size) { index ->
            if (matrix[index%size/scale,index/size/scale]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        return try { Bitmap.createBitmap(pixels,size,size,Bitmap.Config.ARGB_8888) } finally { pixels.fill(0) }
    }
    fun png(url: String): ByteArray {
        val image = bitmap(url)
        return try { ByteArrayOutputStream().use { output ->
            check(image.compress(Bitmap.CompressFormat.PNG,100,output)); output.toByteArray()
        } } finally { image.recycle() }
    }
}
