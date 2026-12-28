package dev.blakestickeraudio.media

import dev.blakestickeraudio.codec.BoxBlur
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What a model saw in consecutive frames, made to agree. The model looks at each frame on its own and doubts differently
 * each time, so a subject that does not even move gets an outline that trembles.
 *
 * Each answer is mixed with those of the frames around it, following what moves: where a frame shows the same as the one
 * next to it, both must have the same answer; where it does not, or where it cannot be known, each one keeps its own.
 */
internal class SteadyAnswers(private val side: Int) {
    private class Look(val answer: ByteArray, val half: ByteArray, val quarter: ByteArray)

    private val looks = ArrayList<Look>()
    private val halfSide = side / 2
    private val quarterSide = side / 4
    private val blocks = halfSide / BLOCK

    val size: Int get() = looks.size

    /**
     * @param pixels the frame reduced to [side] x [side]
     * @param answer from 0 to 1 for each pixel, or null if nothing was seen in this frame
     */
    fun add(pixels: IntArray, answer: FloatArray?) {
        val half = ByteArray(halfSide * halfSide) { i ->
            val at = (i / halfSide * side + i % halfSide) * 2
            ((gray(pixels[at]) + gray(pixels[at + 1]) + gray(pixels[at + side]) + gray(pixels[at + side + 1])) / 4).toByte()
        }
        val quarter = ByteArray(quarterSide * quarterSide) { i ->
            val at = (i / quarterSide * halfSide + i % quarterSide) * 2
            ((half.at(at) + half.at(at + 1) + half.at(at + halfSide) + half.at(at + halfSide + 1)) / 4).toByte()
        }
        looks += Look(ByteArray(side * side) { ((answer?.get(it) ?: 0f) * 255).roundToInt().toByte() }, half, quarter)
    }

    /** The answer of a frame, from 0 to 1. */
    fun answer(index: Int): FloatArray = looks[index].answer.let { a -> FloatArray(a.size) { a.at(it) / 255f } }

    /**
     * Goes through the frames in both directions, so that nothing arrives late.
     *
     * @param loops the last frame is followed by the first one, as in a sticker
     */
    fun settle(loops: Boolean, onStep: () -> Unit = {}) {
        if (looks.size < 2) return
        for (order in listOf(looks.indices.toList(), looks.indices.reversed().toList())) {
            // In a loop, the first frame has to know already what the last ones say.
            val before = if (loops) order.takeLast(WARM_UP) else emptyList()
            var known: FloatArray? = null
            var previous = -1
            for ((step, index) in (before + order).withIndex()) {
                onStep()
                val own = looks[index].answer
                val mixed = known?.let { mix(it, previous, index) } ?: FloatArray(own.size) { own.at(it).toFloat() }
                if (step >= before.size) for (i in own.indices) own[i] = mixed[i].roundToInt().toByte()
                known = mixed
                previous = index
            }
        }
    }

    /** The answer of the frame [to], supported by what was [known] in the frame [from]. */
    private fun mix(known: FloatArray, from: Int, to: Int): FloatArray {
        val own = looks[to].answer
        val before = looks[from].half
        val now = looks[to].half
        val (movedX, movedY) = motion(from, to)
        val shiftX = spread(movedX)
        val shiftY = spread(movedY)
        val clear = spread(clarity(known, from, to, movedX, movedY))

        // How different each point is from the one it comes from. Averaged, because the grain of a GIF changes all the time.
        val difference = FloatArray(now.size) { i ->
            abs(now.at(i) - sample(before, halfSide, i % halfSide + shiftX[i], i / halfSide + shiftY[i]))
        }
        val unlike = BoxBlur.apply(difference, halfSide, halfSide, 2)

        return FloatArray(own.size) { i ->
            val x = i % side
            val y = i / side
            val h = min(y / 2, halfSide - 1) * halfSide + min(x / 2, halfSide - 1)
            val trust = MEMORY * (2 * clear[h] - 1).coerceAtLeast(0f) * ((DIFFERENT - unlike[h]) / (DIFFERENT - ALIKE)).coerceIn(0f, 1f)
            val mine = own.at(i).toFloat()
            if (trust == 0f) mine else mine + trust * (sample(known, side, x + shiftX[h] * 2, y + shiftY[h] * 2) - mine)
        }
    }

    /** Where each block of the frame [to] was in the frame [from]: first roughly in a smaller picture, and then exactly. */
    private fun motion(from: Int, to: Int): Pair<FloatArray, FloatArray> {
        val a = looks[from]
        val b = looks[to]
        val dx = FloatArray(blocks * blocks)
        val dy = FloatArray(blocks * blocks)
        for (by in 0 until blocks) for (bx in 0 until blocks) {
            var bestX = 0
            var bestY = 0
            // Staying still is preferred: in a flat area every movement fits as well, and the grain chooses any of them.
            val still = cost(a.half, b.half, halfSide, bx * BLOCK, by * BLOCK, BLOCK, 0, 0, Int.MAX_VALUE)
            var best = cost(a.quarter, b.quarter, quarterSide, bx * BLOCK / 2, by * BLOCK / 2, BLOCK / 2, 0, 0, Int.MAX_VALUE)
            for (y in -REACH..REACH) for (x in -REACH..REACH) {
                val price = STILL * (abs(x) + abs(y))
                val cost = cost(a.quarter, b.quarter, quarterSide, bx * BLOCK / 2, by * BLOCK / 2, BLOCK / 2, x, y, best - price) + price
                if (cost < best) {
                    best = cost
                    bestX = x
                    bestY = y
                }
            }
            val roughX = bestX * 2
            val roughY = bestY * 2
            best = Int.MAX_VALUE
            for (y in roughY - 1..roughY + 1) for (x in roughX - 1..roughX + 1) {
                val price = STILL * (abs(x) + abs(y))
                val cost = cost(a.half, b.half, halfSide, bx * BLOCK, by * BLOCK, BLOCK, x, y, best - price) + price
                if (cost < best) {
                    best = cost
                    bestX = x
                    bestY = y
                }
            }
            if (best > still - MOVED * (2 * BLOCK) * (2 * BLOCK)) continue
            dx[by * blocks + bx] = bestX.toFloat()
            dy[by * blocks + bx] = bestY.toFloat()
        }
        return dx to dy
    }

    /**
     * 1 for the blocks whose answer in the other frame is certain, and 0 for those that could have another one, because
     * something moved or changed near them and they could have done the same. A white sweater that moves over the snow
     * leaves behind an area that looks the same, but is not the sweater any more.
     */
    private fun clarity(known: FloatArray, from: Int, to: Int, dx: FloatArray, dy: FloatArray): FloatArray {
        val a = looks[from].half
        val b = looks[to].half
        val answer = looks[to].answer
        val pixels = (2 * BLOCK) * (2 * BLOCK)
        fun moved(block: Int, x: Int, y: Int) = cost(a, b, halfSide, block % blocks * BLOCK, block / blocks * BLOCK, BLOCK, x, y, Int.MAX_VALUE)
        val fits = IntArray(blocks * blocks) { moved(it, dx[it].toInt(), dy[it].toInt()) }
        val changes = BooleanArray(blocks * blocks) { moved(it, 0, 0) > CHANGED * pixels }

        /** Average difference between the known answer of a block and another one, in some of its points. */
        fun disagreement(block: Int, other: (x: Float, y: Float) -> Float): Float {
            var difference = 0f
            for (i in 0 until POINTS * POINTS) {
                val x = (block % blocks * BLOCK + (i % POINTS + 0.5f) * BLOCK / POINTS) * 2
                val y = (block / blocks * BLOCK + (i / POINTS + 0.5f) * BLOCK / POINTS) * 2
                difference += abs(sample(known, side, x + dx[block] * 2, y + dy[block] * 2) - other(x, y))
            }
            return difference / (POINTS * POINTS)
        }

        return FloatArray(blocks * blocks) { block ->
            val bx = block % blocks
            val by = block / blocks
            val tried = HashSet<Int>()
            var changed = false
            for (y in max(0, by - NEAR)..min(blocks - 1, by + NEAR)) for (x in max(0, bx - NEAR)..min(blocks - 1, bx + NEAR)) {
                val other = y * blocks + x
                if (changes[other]) changed = true
                val ox = dx[other].toInt()
                val oy = dy[other].toInt()
                if (abs(ox - dx[block]) + abs(oy - dy[block]) < 2 || !tried.add(ox * 1000 + oy)) continue
                if (disagreement(block) { px, py -> sample(known, side, px + ox * 2, py + oy * 2) } > ANOTHER && moved(block, ox, oy) < fits[block] + DOUBT * pixels) return@FloatArray 0f
            }
            // Something near it is new, and this block is so plain that it would look the same being new too.
            if (changed && disagreement(block) { px, py -> sample(answer, side, px, py) } > ANOTHER) {
                // In one direction it may already meet the edge of what is next to it.
                val same = SHIFTS.count { (x, y) -> moved(block, dx[block].toInt() + x, dy[block].toInt() + y) < fits[block] + PLAIN * pixels }
                if (same >= SHIFTS.size - 1) return@FloatArray 0f
            }
            1f
        }
    }

    /** Difference between a block, with a margin around it, and the same one moved. Stops as soon as it reaches [limit]. */
    private fun cost(a: ByteArray, b: ByteArray, width: Int, left: Int, top: Int, block: Int, x: Int, y: Int, limit: Int): Int {
        val margin = block / 2
        var sum = 0
        for (row in top - margin until top + block + margin) {
            val inB = row.coerceIn(0, width - 1) * width
            val inA = (row + y).coerceIn(0, width - 1) * width
            for (column in left - margin until left + block + margin) {
                sum += abs(b.at(inB + column.coerceIn(0, width - 1)) - a.at(inA + (column + x).coerceIn(0, width - 1)))
            }
            if (sum >= limit) return sum
        }
        return sum
    }

    /** From one value per block to one per pixel of the half-size picture, without steps. */
    private fun spread(values: FloatArray): FloatArray = PixelMath.enlarge(values, blocks, halfSide, halfSide)

    private fun sample(source: ByteArray, width: Int, x: Float, y: Float): Float = sampled(width, x, y) { source.at(it).toFloat() }
    private fun sample(source: FloatArray, width: Int, x: Float, y: Float): Float = sampled(width, x, y) { source[it] }

    private inline fun sampled(width: Int, x: Float, y: Float, value: (Int) -> Float): Float {
        val cx = x.coerceIn(0f, width - 1f)
        val cy = y.coerceIn(0f, width - 1f)
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val tx = cx - x0
        val ty = cy - y0
        val right = if (x0 < width - 1) 1 else 0
        val down = if (y0 < width - 1) width else 0
        val at = y0 * width + x0
        val top = value(at) * (1 - tx) + value(at + right) * tx
        val bottom = value(at + down) * (1 - tx) + value(at + down + right) * tx
        return top * (1 - ty) + bottom * ty
    }

    private companion object {
        /** Side of a block in the half-size picture. */
        const val BLOCK = 8

        /** Largest movement between two frames, in pixels of the quarter-size picture: a tenth of the width. */
        const val REACH = 8
        const val STILL = 6

        /** How much better a movement must fit, per pixel, to believe that a block is not still. */
        const val MOVED = 2

        /** How far a movement can reach, in blocks, and how much worse it must fit, per pixel, to be ruled out. */
        const val NEAR = 4
        const val DOUBT = 4

        /** Difference per pixel from which a block shows something else, and up to which it has no detail to recognize it by. */
        const val CHANGED = 8
        const val PLAIN = 3
        val SHIFTS = listOf(-4 to 0, 4 to 0, 0 to -4, 0 to 4)

        /** Points of a block where the answers are compared, by rows and by columns, and difference that counts, out of 255. */
        const val POINTS = 3
        const val ANOTHER = 12f

        /** How much of the answer comes from the other frames where nothing changes. */
        const val MEMORY = 0.88f

        /** Differences, out of 255, up to which two points are the same and from which they are not. */
        const val ALIKE = 5f
        const val DIFFERENT = 14f
        const val WARM_UP = 16

        fun ByteArray.at(index: Int): Int = this[index].toInt() and 0xFF
        fun gray(pixel: Int): Int = ((pixel shr 16 and 0xFF) * 77 + (pixel shr 8 and 0xFF) * 150 + (pixel and 0xFF) * 29) shr 8
    }
}
