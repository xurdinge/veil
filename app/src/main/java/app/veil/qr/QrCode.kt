package app.veil.qr

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

data class UrlPanel(val url: String,val vault: Boolean)

/** Local UTF-8 encoding with a four-module quiet zone; the original URL is never shortened. */
object QrCode {
    fun encode(url: String): BitMatrix {
        require(url.isNotBlank() && url.length <= 8192)
        return QRCodeWriter().encode(url,BarcodeFormat.QR_CODE,0,0,mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to 4,
        ))
    }
}
