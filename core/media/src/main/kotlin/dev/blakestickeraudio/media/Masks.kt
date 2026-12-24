package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Opacity of each pixel of a picture, from 0 (transparent) to 255. */
class Mask(val width: Int, val height: Int, val alpha: ByteArray) {
    fun copy() = Mask(width, height, alpha.copyOf())
}

object Masks {
    /** Largest side of the masks edited by hand: more than any sticker needs. */
    const val EDIT_SIDE = 1024

    fun load(file: File): Mask = (FrameStore.open(file) ?: throw IOException("Falta la máscara ${file.name}")).use {
        Mask(it.width, it.height, it.mask(0))
    }

    fun save(mask: Mask, file: File) {
        FrameStore.Writer(file, mask.width, mask.height).use {
            it.addMask(0, mask.alpha)
            it.finish(1)
        }
    }

    fun toBitmap(mask: Mask): Bitmap = Bitmap.createBitmap(mask.width, mask.height, Bitmap.Config.ALPHA_8).apply { write(this, mask.alpha) }

    fun fromBitmap(bitmap: Bitmap): Mask {
        val stride = bitmap.rowBytes
        val rows = ByteArray(stride * bitmap.height)
        bitmap.copyPixelsToBuffer(ByteBuffer.wrap(rows))
        if (stride == bitmap.width) return Mask(bitmap.width, bitmap.height, rows)
        val alpha = ByteArray(bitmap.width * bitmap.height)
        for (y in 0 until bitmap.height) rows.copyInto(alpha, y * bitmap.width, y * stride, y * stride + bitmap.width)
        return Mask(bitmap.width, bitmap.height, alpha)
    }

    /** Copies one byte per pixel into an ALPHA_8 bitmap, whose rows may have padding. */
    internal fun write(bitmap: Bitmap, alpha: ByteArray) {
        val stride = bitmap.rowBytes
        if (stride == bitmap.width) {
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(alpha))
            return
        }
        val rows = ByteArray(stride * bitmap.height)
        for (y in 0 until bitmap.height) alpha.copyInto(rows, y * stride, y * bitmap.width, (y + 1) * bitmap.width)
        bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rows))
    }

    private val onlyInside = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) }

    fun apply(picture: Bitmap, mask: Mask): Bitmap =
        Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888).also { compose(it, picture, toBitmap(mask)) }

    /**
     * Leaves in [target] the part of [picture] allowed by [alpha]. The mask goes first and the picture is drawn inside it:
     * the opposite order does nothing, because Android takes an ALPHA_8 bitmap as the area to paint, not as transparency.
     */
    fun compose(target: Bitmap, picture: Bitmap, alpha: Bitmap) {
        target.eraseColor(0)
        val canvas = Canvas(target)
        canvas.drawBitmap(alpha, null, Rect(0, 0, target.width, target.height), Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.drawBitmap(picture, 0f, 0f, onlyInside)
    }

    /** Size of the mask for a picture: same proportions, no larger than [maxSide]. */
    fun sizeFor(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
        val scale = min(1f, maxSide.toFloat() / max(width, height))
        return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
    }

    /**
     * Makes transparent the area of similar color around a point, like a magic wand.
     *
     * @param tolerance 0 to 1
     * @param everywhere also removes that color where it is not connected to the point
     */
    fun removeColor(picture: Bitmap, mask: Mask, x: Int, y: Int, tolerance: Float, everywhere: Boolean): Mask {
        val w = mask.width
        val h = mask.height
        require(picture.width == w && picture.height == h) { "Mask and picture must have the same size" }
        if (x !in 0 until w || y !in 0 until h) return mask
        val pixels = IntArray(w * h)
        picture.getPixels(pixels, 0, w, 0, 0, w, h)
        val target = pixels[y * w + x]
        val limit = 12f + tolerance.coerceIn(0f, 1f) * 200f
        val out = mask.alpha.copyOf()

        fun matches(i: Int) = distance(pixels[i], target) <= limit
        val removed = BooleanArray(w * h)
        if (everywhere) {
            for (i in pixels.indices) removed[i] = matches(i)
        } else {
            val stack = IntArray(w * h)
            var size = 0
            stack[size++] = y * w + x
            removed[y * w + x] = true
            while (size > 0) {
                val i = stack[--size]
                val px = i % w
                if (px > 0 && !removed[i - 1] && matches(i - 1)) { removed[i - 1] = true; stack[size++] = i - 1 }
                if (px < w - 1 && !removed[i + 1] && matches(i + 1)) { removed[i + 1] = true; stack[size++] = i + 1 }
                if (i >= w && !removed[i - w] && matches(i - w)) { removed[i - w] = true; stack[size++] = i - w }
                if (i < w * (h - 1) && !removed[i + w] && matches(i + w)) { removed[i + w] = true; stack[size++] = i + w }
            }
        }
        for (i in out.indices) {
            if (removed[i]) {
                out[i] = 0
            } else {
                // Softens the edge: a pixel loses opacity for each neighbor that disappeared.
                val px = i % w
                var gone = 0
                if (px > 0 && removed[i - 1]) gone++
                if (px < w - 1 && removed[i + 1]) gone++
                if (i >= w && removed[i - w]) gone++
                if (i < w * (h - 1) && removed[i + w]) gone++
                if (gone > 0) out[i] = ((out[i].toInt() and 0xFF) * (5 - gone) / 6).toByte()
            }
        }
        return Mask(w, h, out)
    }

    private fun distance(a: Int, b: Int): Float {
        val dr = abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF))
        val dg = abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF))
        val db = abs((a and 0xFF) - (b and 0xFF))
        // Weights close to how the eye perceives differences.
        return dr * 0.8f + dg * 1.2f + db * 0.6f
    }
}
