package io.simplytv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import com.caverock.androidsvg.SVG

/** Decodes a channel logo (PNG, JPEG, WebP, GIF or SVG) into a bitmap of at most [max] px. */
object LogoBitmap {
    fun isSvg(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.UTF_8)
        return head.contains("<svg") || (head.trimStart().startsWith("<?xml") && String(bytes, Charsets.UTF_8).contains("<svg"))
    }

    fun decode(bytes: ByteArray, max: Int = 512): Bitmap? {
        if (isSvg(bytes)) return svg(bytes, max)
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (bmp.width > max || bmp.height > max) {
            val k = max.toFloat() / maxOf(bmp.width, bmp.height)
            bmp = Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true)
        }
        return bmp
    }

    private fun svg(bytes: ByteArray, max: Int): Bitmap? = try {
        val doc = SVG.getFromString(String(bytes, Charsets.UTF_8))
        val box = doc.documentViewBox
        var w = box?.width() ?: doc.documentWidth
        var h = box?.height() ?: doc.documentHeight
        if (w <= 0f || h <= 0f) { w = max.toFloat(); h = max.toFloat() }
        val k = max / maxOf(w, h)
        val bw = (w * k).toInt().coerceAtLeast(1)
        val bh = (h * k).toInt().coerceAtLeast(1)
        if (box == null) doc.setDocumentViewBox(0f, 0f, w, h)
        doc.setDocumentWidth(bw.toFloat())
        doc.setDocumentHeight(bh.toFloat())
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        doc.renderToCanvas(Canvas(bmp))
        bmp
    } catch (_: Exception) {
        null
    }
}
