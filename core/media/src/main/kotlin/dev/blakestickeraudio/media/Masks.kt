package dev.blakestickeraudio.media

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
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

class NoSubjectException : IOException("No se distingue ningún elemento principal en la imagen")

/**
 * Separates the main subject from the background, on the phone and without any connection, with the U²-Net (small)
 * model. The model sees a 320 x 320 picture, so its result is then fitted to the real edges.
 */
class BackgroundRemover(private val context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession by lazy {
        val model = context.assets.open("u2netp.onnx").use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        }
        environment.createSession(model, options)
    }

    /** @throws NoSubjectException when nothing stands out from the background */
    fun mask(picture: Bitmap, maxSide: Int): Mask {
        val (w, h) = Masks.sizeFor(picture.width, picture.height, maxSide)
        val coarse = run(picture) ?: throw NoSubjectException()
        val guide = if (picture.width == w && picture.height == h) picture else Bitmap.createScaledBitmap(picture, w, h, true)
        return refine(coarse, guide)
    }

    /** Same as [mask], but an empty frame of a video gives an empty mask instead of an error. */
    fun frameMask(picture: Bitmap, maxSide: Int): Mask {
        val (w, h) = Masks.sizeFor(picture.width, picture.height, maxSide)
        val coarse = run(picture) ?: return Mask(w, h, ByteArray(w * h))
        return refine(coarse, if (picture.width == w && picture.height == h) picture else Bitmap.createScaledBitmap(picture, w, h, true))
    }

    override fun close() = session.close()

    /** Returns the model's 320 x 320 answer (0 to 1), or null if it found nothing. */
    private fun run(picture: Bitmap): FloatArray? {
        val small = Bitmap.createScaledBitmap(picture, SIDE, SIDE, true)
        val pixels = IntArray(SIDE * SIDE)
        small.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
        val brightest = pixels.maxOf { max(it shr 16 and 0xFF, max(it shr 8 and 0xFF, it and 0xFF)) }.coerceAtLeast(1).toFloat()
        val input = FloatBuffer.allocate(3 * SIDE * SIDE)
        for (channel in 0..2) {
            val shift = 16 - channel * 8
            for (pixel in pixels) input.put(((pixel shr shift and 0xFF) / brightest - MEAN[channel]) / DEVIATION[channel])
        }
        input.rewind()
        val output = OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, SIDE.toLong(), SIDE.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val buffer = (result.get(0) as OnnxTensor).floatBuffer
                FloatArray(SIDE * SIDE).also { buffer.get(it) }
            }
        }
        val highest = output.max()
        val lowest = output.min()
        if (highest < 0.35f || highest - lowest < 0.1f) return null
        for (i in output.indices) output[i] = (output[i] - lowest) / (highest - lowest)
        return output
    }

    private fun refine(coarse: FloatArray, guide: Bitmap): Mask {
        val w = guide.width
        val h = guide.height
        val pixels = IntArray(w * h)
        guide.getPixels(pixels, 0, w, 0, 0, w, h)
        val luma = FloatArray(w * h) {
            val p = pixels[it]
            ((p shr 16 and 0xFF) * 0.299f + (p shr 8 and 0xFF) * 0.587f + (p and 0xFF) * 0.114f) / 255f
        }
        val soft = FloatArray(w * h)
        for (y in 0 until h) {
            val sy = ((y + 0.5f) * SIDE / h - 0.5f).coerceIn(0f, SIDE - 1f)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, SIDE - 1)
            val ty = sy - y0
            for (x in 0 until w) {
                val sx = ((x + 0.5f) * SIDE / w - 0.5f).coerceIn(0f, SIDE - 1f)
                val x0 = sx.toInt()
                val x1 = min(x0 + 1, SIDE - 1)
                val tx = sx - x0
                val top = coarse[y0 * SIDE + x0] * (1 - tx) + coarse[y0 * SIDE + x1] * tx
                val bottom = coarse[y1 * SIDE + x0] * (1 - tx) + coarse[y1 * SIDE + x1] * tx
                soft[y * w + x] = top * (1 - ty) + bottom * ty
            }
        }
        val fitted = guidedFilter(luma, soft, w, h, radius = max(2, max(w, h) / 90), epsilon = 1e-3f)
        val alpha = ByteArray(w * h) {
            // Discards the haze the model leaves around the subject and keeps a soft edge.
            val t = ((fitted[it] - 0.3f) / 0.45f).coerceIn(0f, 1f)
            // Areas that were already transparent stay so.
            (t * t * (3 - 2 * t) * (pixels[it] ushr 24)).roundToInt().toByte()
        }
        return Mask(w, h, alpha)
    }

    /** Guided filter (He, Sun and Tang): smooths [input] while following the edges of [guide]. */
    private fun guidedFilter(guide: FloatArray, input: FloatArray, w: Int, h: Int, radius: Int, epsilon: Float): FloatArray {
        val meanGuide = blur(guide, w, h, radius)
        val meanInput = blur(input, w, h, radius)
        val squares = blur(FloatArray(guide.size) { guide[it] * guide[it] }, w, h, radius)
        val products = blur(FloatArray(guide.size) { guide[it] * input[it] }, w, h, radius)
        val a = FloatArray(guide.size)
        val b = FloatArray(guide.size)
        for (i in a.indices) {
            a[i] = (products[i] - meanGuide[i] * meanInput[i]) / (squares[i] - meanGuide[i] * meanGuide[i] + epsilon)
            b[i] = meanInput[i] - a[i] * meanGuide[i]
        }
        val meanA = blur(a, w, h, radius)
        val meanB = blur(b, w, h, radius)
        return FloatArray(guide.size) { meanA[it] * guide[it] + meanB[it] }
    }

    /** Box blur in constant time per pixel. */
    private fun blur(source: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val horizontal = FloatArray(source.size)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            var count = 0
            for (x in 0 until min(r, w)) { sum += source[row + x]; count++ }
            for (x in 0 until w) {
                if (x + r < w) { sum += source[row + x + r]; count++ }
                if (x - r - 1 >= 0) { sum -= source[row + x - r - 1]; count-- }
                horizontal[row + x] = sum / count
            }
        }
        val out = FloatArray(source.size)
        val sums = FloatArray(w)
        var count = 0
        for (y in 0 until min(r, h)) { for (x in 0 until w) sums[x] += horizontal[y * w + x]; count++ }
        for (y in 0 until h) {
            if (y + r < h) { for (x in 0 until w) sums[x] += horizontal[(y + r) * w + x]; count++ }
            if (y - r - 1 >= 0) { for (x in 0 until w) sums[x] -= horizontal[(y - r - 1) * w + x]; count-- }
            for (x in 0 until w) out[y * w + x] = sums[x] / count
        }
        return out
    }

    private companion object {
        const val SIDE = 320
        val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        val DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)
    }
}
