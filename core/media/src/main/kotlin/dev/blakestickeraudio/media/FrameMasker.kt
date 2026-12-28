package dev.blakestickeraudio.media

import dev.blakestickeraudio.model.CutoutOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

/**
 * Removes the background of the frames of a video or animation. They are studied all together, and only then is each one
 * cut, so that the outline of what does not move stays still.
 */
class FrameMasker(private val remover: BackgroundRemover, private val maxSide: Int) {
    /**
     * @param indices frames that need a mask, in order (see [framesToMask])
     * @param known masks already made with the same [options], which are kept
     * @param target where the masks end up, valid until [endUs]
     */
    suspend fun write(
        frames: FrameStore, indices: List<Int>, options: CutoutOptions, known: FrameStore?, target: File, endUs: Long, onProgress: (Float) -> Unit = {},
    ) {
        val (width, height) = Masks.sizeFor(frames.width, frames.height, maxSide)
        val old = known?.takeIf { it.width == width && it.height == height }
        val covered = old?.let { it.timesUs.first() until it.endUs } ?: LongRange.EMPTY
        val inside = indices.filter { frames.timesUs[it] in covered }
        val earlier = indices.filter { old != null && frames.timesUs[it] < covered.first }
        val later = indices.filter { it !in inside && it !in earlier }
        val runs = Runs(frames, options, total = indices.size - inside.size, onProgress)

        target.parentFile?.mkdirs()
        FrameStore.Writer(target, width, height).use { writer ->
            // What is added at each end has to agree with the masks that are already next to it.
            runs.write(writer, earlier, after = inside.take(NEIGHBORS))
            if (old != null) for (i in 0 until old.count) if (old.timesUs[i] in frames.timesUs[indices.first()]..frames.timesUs[indices.last()]) writer.addMask(old.timesUs[i], old.mask(i))
            runs.write(writer, later, before = inside.takeLast(NEIGHBORS), loops = old == null)
            writer.finish(endUs)
        }
    }

    private inner class Runs(private val frames: FrameStore, private val options: CutoutOptions, private val total: Int, private val onProgress: (Float) -> Unit) {
        private var done = 0

        suspend fun write(writer: FrameStore.Writer, own: List<Int>, before: List<Int> = emptyList(), after: List<Int> = emptyList(), loops: Boolean = false) {
            if (own.isEmpty()) return
            val context = currentCoroutineContext()
            val all = before + own + after
            val answers = SteadyAnswers(BackgroundRemover.LIGHT_SIDE)
            var pixels: IntArray? = null
            var answer: FloatArray? = null
            for ((step, index) in all.withIndex()) {
                context.ensureActive()
                val reduced = remover.reduced(picture(index))
                // GIFs repeat frames to stay still for longer.
                if (pixels == null || !reduced.contentEquals(pixels)) answer = remover.lightAnswer(reduced)
                pixels = reduced
                answers.add(reduced, answer)
                onProgress((done + (step + 1f) / all.size * own.size * SEEING) / total)
            }
            answers.settle(loops) { context.ensureActive() }
            var last: Mask? = null
            for ((step, index) in own.withIndex()) {
                context.ensureActive()
                val mask = remover.lightCutout(answers.answer(before.size + step), picture(index), maxSide).mask(options)
                last?.let { Grain.settle(it, mask) }
                last = mask
                writer.addMask(frames.timesUs[index], mask.alpha)
                onProgress((done + own.size * SEEING + (step + 1f) * (1 - SEEING)) / total)
            }
            done += own.size
        }

        private fun picture(index: Int) = frames.bitmap(index) ?: throw IOException("Falta un fotograma")
    }

    companion object {
        /** Frames that are studied again, without changing them, next to those that are added. */
        private const val NEIGHBORS = 8

        /** Part of the work that goes into running the model. */
        private const val SEEING = 0.75f

        /** Animations this quick lose some frames when they become a sticker. */
        private const val ANIMATION_STEP_US = 28_000L

        /**
         * Every frame of an animation; of a video, those that the sticker shows: one every [stepUs] from [startUs], and
         * the same before it. A mask made for another frame would lag behind what moves.
         */
        fun framesToMask(frames: FrameStore, animation: Boolean, range: LongRange, startUs: Long, stepUs: Long): List<Int> {
            val all = frames.indexAt(range.first)..frames.indexAt(range.last)
            if (!animation) {
                val first = Math.floorDiv(range.first - startUs, stepUs)
                val last = Math.floorDiv(range.last - startUs, stepUs)
                return (first..last).map { frames.indexAt((startUs + it * stepUs).coerceIn(range)) }.distinct()
            }
            var previous = Long.MIN_VALUE / 2
            return all.filter { index -> (frames.timesUs[index] - previous >= ANIMATION_STEP_US).also { if (it) previous = frames.timesUs[index] } }
        }
    }
}
