package app.veil.qr

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.*
import org.junit.Test

class QrCodeTest {
    @Test fun originalUrlsRoundTripIncludingUnicodeAndFragments() {
        for (url in listOf("https://example.com/a?q=one%20two#part","https://例子.测试/页面?q=中文&emoji=🌙",
            "https://example.com/"+"a".repeat(1200))) {
            val code = QrCode.encode(url)
            val size = code.width*4
            val pixels = IntArray(size*size) { i -> if (code[i%size/4,i/size/4]) -0x1000000 else -1 }
            val result = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(size,size,pixels))))
            assertEquals(url,result.text)
            for (edge in 0 until 4) for (i in 0 until code.width) {
                assertFalse(code[edge,i]); assertFalse(code[i,edge])
                assertFalse(code[code.width-1-edge,i]); assertFalse(code[i,code.height-1-edge])
            }
        }
    }
    @Test fun overCapacityIsRejectedInsteadOfTruncatingTheUrl() {
        assertThrows(Exception::class.java) { QrCode.encode("https://example.com/"+"a".repeat(5000)) }
        assertThrows(IllegalArgumentException::class.java) { QrCode.encode(" ") }
    }
}
