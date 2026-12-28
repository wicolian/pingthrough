package io.github.wicolian.pingthrough

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.multi.qrcode.QRCodeMultiReader
import com.google.zxing.qrcode.QRCodeReader
import java.io.IOException

/** Reads QR codes on this phone, with ZXing. No picture and no text of a code is saved or logged. */
object Qr {
    private val hard = mapOf(DecodeHintType.TRY_HARDER to true)

    /** One look through the camera. */
    fun read(source: LuminanceSource): String? = try {
        QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
    } catch (e: ReaderException) {
        null
    }

    /** All codes in a picture. */
    fun read(context: Context, picture: Uri): Set<String> {
        val found = LinkedHashSet<String>()
        // A code in a large photo can be easier to read when it is smaller, and one in a small picture only as it is.
        for (side in listOf(2400, 1200, 700)) {
            val bitmap = open(context, picture, side) ?: return found
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
            bitmap.recycle()
            for (look in listOf(source, source.invert())) try {
                QRCodeMultiReader().decodeMultiple(BinaryBitmap(HybridBinarizer(look)), hard).mapTo(found) { it.text }
            } catch (e: ReaderException) {
                continue
            }
            if (found.isNotEmpty()) return found
        }
        return found
    }

    private fun open(context: Context, picture: Uri, side: Int): Bitmap? = try {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(picture)?.use { BitmapFactory.decodeStream(it, null, size) }
        val options = BitmapFactory.Options()
        options.inSampleSize = 1
        while (maxOf(size.outWidth, size.outHeight) / options.inSampleSize > side * 1.5) options.inSampleSize *= 2
        context.contentResolver.openInputStream(picture)?.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) { // the other app took its permission back
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}
