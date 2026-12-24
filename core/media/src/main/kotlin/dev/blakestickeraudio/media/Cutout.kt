package dev.blakestickeraudio.media

import dev.blakestickeraudio.codec.BoxBlur
import dev.blakestickeraudio.model.CutoutOptions
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What a model saw in a picture, already fitted to its real edges. Getting it takes seconds, but making a mask from it
 * is fast enough to follow a slider.
 *
 * @param certainty how sure the model is that each pixel belongs to the subject, from 0 to 1
 * @param opacity transparency the picture already had, or null if it was opaque
 * @param widest certainty required with the maximum strength
 * @param limited the phone could not run the precise model, so the result is not the best possible
 */
class Cutout internal constructor(
    val width: Int, val height: Int, private val certainty: FloatArray, private val opacity: ByteArray?, private val widest: Float = 0.9f,
    val limited: Boolean = false,
) {
    fun mask(options: CutoutOptions = CutoutOptions()): Mask {
        val center = (0.1f + (widest - 0.1f) * options.strength.coerceIn(0f, 1f)).coerceIn(0.16f, 0.86f)
        val half = min(0.2f, min(center, 1 - center) - 0.04f)
        var alpha = FloatArray(certainty.size) {
            val t = ((certainty[it] - center + half) / (2 * half)).coerceIn(0f, 1f)
            t * t * (3 - 2 * t)
        }
        removeLoosePieces(alpha, options.onlyMain)
        val scale = max(width, height) / Masks.EDIT_SIDE.toFloat()
        val move = (abs(options.edge) * scale).roundToInt()
        if (move > 0) alpha = spread(alpha, move, grow = options.edge > 0)
        val fade = (options.softness * scale / 2).roundToInt()
        if (fade > 0) {
            // On the outline the blur is worth a half, and there the subject must already be gone.
            val blurred = BoxBlur.apply(BoxBlur.apply(alpha, width, height, fade), width, height, fade)
            for (i in alpha.indices) alpha[i] = min(alpha[i], (2 * blurred[i] - 1).coerceAtLeast(0f))
        }
        return Mask(width, height, ByteArray(alpha.size) {
            (alpha[it] * (opacity?.get(it)?.toInt()?.and(0xFF) ?: 255)).roundToInt().toByte()
        })
    }

    /** Erases specks and haze that belong to no subject, and with [onlyMain] also every subject except the main one. */
    private fun removeLoosePieces(alpha: FloatArray, onlyMain: Boolean) {
        val piece = IntArray(alpha.size)
        val queue = IntArray(alpha.size)
        val areas = ArrayList<Int>().apply { add(0) }
        val scores = ArrayList<Double>().apply { add(0.0) }
        var head = 0
        var tail = 0

        /** Extends the piece of the next pixel in the queue to the neighbors with more opacity than [above]. */
        fun advance(above: Float) {
            val i = queue[head++]
            val x = i % width
            fun visit(next: Int) {
                if (piece[next] == 0 && alpha[next] > above) {
                    piece[next] = piece[i]
                    queue[tail++] = next
                }
            }
            if (x > 0) visit(i - 1)
            if (x < width - 1) visit(i + 1)
            if (i >= width) visit(i - width)
            if (i < alpha.size - width) visit(i + width)
        }

        for (start in alpha.indices) {
            if (piece[start] != 0 || alpha[start] <= SOLID) continue
            piece[start] = areas.size
            val first = tail
            queue[tail++] = start
            var score = 0.0
            while (head < tail) {
                val x = (queue[head] % width + 0.5) / width - 0.5
                val y = (queue[head] / width + 0.5) / height - 0.5
                score += 1 - 1.2 * sqrt(x * x + y * y)
                advance(SOLID)
            }
            areas += tail - first
            scores += score
        }
        // The soft pixels of an outline belong to the piece they touch.
        head = 0
        while (head < tail) advance(0f)

        val main = scores.indices.drop(1).maxByOrNull { scores[it] } ?: 0
        val smallest = areas[main] * 0.004
        for (i in alpha.indices) {
            val p = piece[i]
            if (p == 0 || (p != main && (onlyMain || areas[p] < smallest))) alpha[i] = 0f
        }
    }

    /** Moves the outline [radius] pixels outwards or inwards. */
    private fun spread(source: FloatArray, radius: Int, grow: Boolean): FloatArray {
        val rows = FloatArray(source.size)
        for (y in 0 until height) for (x in 0 until width) {
            var value = source[y * width + x]
            for (k in max(0, x - radius)..min(width - 1, x + radius)) {
                val other = source[y * width + k]
                if ((other > value) == grow) value = other
            }
            rows[y * width + x] = value
        }
        val out = rows.copyOf()
        for (y in 0 until height) for (k in max(0, y - radius)..min(height - 1, y + radius)) {
            val from = k * width
            val to = y * width
            for (x in 0 until width) {
                val other = rows[from + x]
                if ((other > out[to + x]) == grow) out[to + x] = other
            }
        }
        return out
    }

    companion object {
        private const val SOLID = 0.5f

        /**
         * Fits the square answer of a model to the edges of the picture it was made from.
         *
         * @param answer [side] x [side] values from 0 to 1
         * @param pixels ARGB colors of the picture, [width] x [height]
         */
        internal fun from(answer: FloatArray, side: Int, pixels: IntArray, width: Int, height: Int, radius: Int, epsilon: Double, widest: Float, limited: Boolean = false): Cutout {
            val soft = PixelMath.enlarge(answer, side, width, height)
            val opaque = pixels.all { it ushr 24 == 255 }
            return Cutout(
                width, height, PixelMath.followEdges(pixels, soft, width, height, radius, epsilon),
                if (opaque) null else ByteArray(pixels.size) { (pixels[it] ushr 24).toByte() }, widest, limited,
            )
        }
    }
}

/** Operations on whole pictures stored as one number per pixel. */
internal object PixelMath {
    /** Enlarges a square picture to [width] x [height] without steps. */
    fun enlarge(source: FloatArray, side: Int, width: Int, height: Int): FloatArray {
        val out = FloatArray(width * height)
        for (y in 0 until height) {
            val sy = ((y + 0.5f) * side / height - 0.5f).coerceIn(0f, side - 1f)
            val y0 = sy.toInt()
            val y1 = min(y0 + 1, side - 1)
            val ty = sy - y0
            for (x in 0 until width) {
                val sx = ((x + 0.5f) * side / width - 0.5f).coerceIn(0f, side - 1f)
                val x0 = sx.toInt()
                val x1 = min(x0 + 1, side - 1)
                val tx = sx - x0
                val top = source[y0 * side + x0] * (1 - tx) + source[y0 * side + x1] * tx
                val bottom = source[y1 * side + x0] * (1 - tx) + source[y1 * side + x1] * tx
                out[y * width + x] = top * (1 - ty) + bottom * ty
            }
        }
        return out
    }

    /**
     * Guided filter (He, Sun and Tang) with a color guide: smooths [input] while following the edges of the picture,
     * also where the subject and the background are equally bright but have different colors.
     */
    fun followEdges(pixels: IntArray, input: FloatArray, w: Int, h: Int, radius: Int, epsilon: Double): FloatArray {
        val n = input.size
        val red = FloatArray(n) { (pixels[it] shr 16 and 0xFF) / 255f }
        val green = FloatArray(n) { (pixels[it] shr 8 and 0xFF) / 255f }
        val blue = FloatArray(n) { (pixels[it] and 0xFF) / 255f }
        fun mean(values: FloatArray) = BoxBlur.apply(values, w, h, radius)
        fun mean(a: FloatArray, b: FloatArray) = BoxBlur.apply(FloatArray(n) { a[it] * b[it] }, w, h, radius)

        val meanRed = mean(red)
        val meanGreen = mean(green)
        val meanBlue = mean(blue)
        val meanInput = mean(input)
        // For each area, the combination of red, green and blue that best explains the input. These arrays hold first
        // the averages of the products and then the result, to need less memory.
        val byRed = mean(red, input)
        val byGreen = mean(green, input)
        val byBlue = mean(blue, input)
        val rr = mean(red, red)
        val rg = mean(red, green)
        val rb = mean(red, blue)
        val gg = mean(green, green)
        val gb = mean(green, blue)
        val bb = mean(blue, blue)
        for (i in 0 until n) {
            val r = meanRed[i].toDouble()
            val g = meanGreen[i].toDouble()
            val b = meanBlue[i].toDouble()
            val m = meanInput[i].toDouble()
            // Covariance of the colors, a symmetric 3 x 3 matrix, and its inverse.
            val c00 = rr[i] - r * r + epsilon
            val c01 = rg[i] - r * g
            val c02 = rb[i] - r * b
            val c11 = gg[i] - g * g + epsilon
            val c12 = gb[i] - g * b
            val c22 = bb[i] - b * b + epsilon
            val i00 = c11 * c22 - c12 * c12
            val i01 = c02 * c12 - c01 * c22
            val i02 = c01 * c12 - c02 * c11
            val i11 = c00 * c22 - c02 * c02
            val i12 = c01 * c02 - c00 * c12
            val i22 = c00 * c11 - c01 * c01
            val determinant = c00 * i00 + c01 * i01 + c02 * i02
            val x = byRed[i] - r * m
            val y = byGreen[i] - g * m
            val z = byBlue[i] - b * m
            val a0 = (i00 * x + i01 * y + i02 * z) / determinant
            val a1 = (i01 * x + i11 * y + i12 * z) / determinant
            val a2 = (i02 * x + i12 * y + i22 * z) / determinant
            byRed[i] = a0.toFloat()
            byGreen[i] = a1.toFloat()
            byBlue[i] = a2.toFloat()
            meanInput[i] = (m - a0 * r - a1 * g - a2 * b).toFloat()
        }
        val smoothRed = mean(byRed)
        val smoothGreen = mean(byGreen)
        val smoothBlue = mean(byBlue)
        val rest = mean(meanInput)
        return FloatArray(n) { smoothRed[it] * red[it] + smoothGreen[it] * green[it] + smoothBlue[it] * blue[it] + rest[it] }
    }
}
