package dev.blakestickeraudio.codec

import dev.blakestickeraudio.model.AudioClip
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Audio arithmetic on 16-bit interleaved stereo at [SAMPLE_RATE], the only format used inside the editor. */
object Pcm {
    const val SAMPLE_RATE = 48_000
    const val CHANNELS = 2

    fun framesFor(us: Long): Int = (us * SAMPLE_RATE / 1_000_000L).toInt()
    fun usFor(frames: Long): Long = frames * 1_000_000L / SAMPLE_RATE

    /** Mixes every audible clip into one stereo track of [durationUs]. */
    fun mix(clips: List<AudioClip>, durationUs: Long, pcmOf: (sourceId: String) -> ShortBuffer?): ShortArray {
        val total = framesFor(durationUs)
        val sum = FloatArray(total * CHANNELS)
        for (clip in clips) {
            if (clip.muted || clip.volume <= 0f) continue
            val pcm = pcmOf(clip.sourceId) ?: continue
            add(sum, total, clip, pcm)
        }
        return ShortArray(sum.size) { (soften(sum[it]) * Short.MAX_VALUE).toInt().toShort() }
    }

    private fun add(sum: FloatArray, total: Int, clip: AudioClip, pcm: ShortBuffer) {
        val available = pcm.limit() / CHANNELS
        val start = framesFor(clip.startUs)
        val length = framesFor(clip.lengthUs)
        val first = framesFor(clip.inUs).toDouble()
        val fadeIn = framesFor(clip.fadeInUs)
        val fadeOut = framesFor(clip.fadeOutUs)
        val speed = clip.speed.toDouble()
        for (i in max(0, -start) until min(length, total - start)) {
            val at = first + i * speed
            val a = at.toInt()
            if (a >= available) break
            val b = min(a + 1, available - 1)
            val t = (at - a).toFloat()
            // Very short ramps at both ends avoid clicks where a clip is cut.
            var gain = clip.volume * min(1f, min((i + 1f) / DECLICK, (length - i).toFloat() / DECLICK))
            if (fadeIn > 0 && i < fadeIn) gain *= i.toFloat() / fadeIn
            if (fadeOut > 0 && length - i < fadeOut) gain *= (length - i).toFloat() / fadeOut
            for (c in 0 until CHANNELS) {
                val s0 = pcm.get(a * CHANNELS + c)
                val s1 = pcm.get(b * CHANNELS + c)
                sum[(start + i) * CHANNELS + c] += (s0 + (s1 - s0) * t) / 32768f * gain
            }
        }
    }

    /** Leaves normal levels alone and bends peaks smoothly instead of clipping them. */
    private fun soften(x: Float): Float {
        val level = abs(x)
        if (level <= KNEE) return x
        val over = (level - KNEE) / (1f - KNEE)
        val bent = KNEE + (1f - KNEE) * (over / (1f + over))
        return if (x < 0) -bent else bent
    }

    fun toMono(stereo: ShortArray): ShortArray =
        ShortArray(stereo.size / 2) { ((stereo[it * 2] + stereo[it * 2 + 1]) / 2).toShort() }

    /**
     * Brings a sound to a comfortable, even loudness, as WhatsApp recommends for stickers. Silent stretches are ignored
     * when measuring, and very quiet recordings are not amplified without limit.
     */
    fun normalize(samples: ShortArray, targetDb: Float = -17f, maxGainDb: Float = 15f): ShortArray {
        val block = SAMPLE_RATE / 10
        val loud = ArrayList<Double>()
        var i = 0
        while (i < samples.size) {
            val end = min(i + block, samples.size)
            var energy = 0.0
            for (j in i until end) energy += samples[j].toDouble() * samples[j]
            val rms = sqrt(energy / (end - i)) / 32768
            if (rms > 0.003) loud += rms * rms
            i = end
        }
        if (loud.isEmpty()) return samples
        val db = 20 * log10(sqrt(loud.average()))
        val gain = 10.0.pow((targetDb - db).coerceIn(-24.0, maxGainDb.toDouble()) / 20).toFloat()
        return ShortArray(samples.size) { (soften(samples[it] / 32768f * gain) * Short.MAX_VALUE).toInt().toShort() }
    }

    fun isSilent(samples: ShortArray): Boolean = samples.none { abs(it.toInt()) > 40 }

    /** Peak level (0-1) of each of [buckets] equal parts of the range, for drawing a waveform. */
    fun peaks(pcm: ShortBuffer, fromFrame: Int, toFrame: Int, buckets: Int): FloatArray {
        val last = min(toFrame, pcm.limit() / CHANNELS)
        val span = (toFrame - fromFrame).toDouble() / buckets
        return FloatArray(buckets) { bucket ->
            val start = fromFrame + (bucket * span).toInt()
            val end = min(last, max(start + 1, fromFrame + ((bucket + 1) * span).toInt()))
            // Looking at up to 400 frames per bar is enough to draw it.
            val step = max(1, (end - start) / 400)
            var peak = 0
            var frame = start
            while (frame < end) {
                peak = max(peak, abs(pcm.get(frame * CHANNELS).toInt()))
                peak = max(peak, abs(pcm.get(frame * CHANNELS + 1).toInt()))
                frame += step
            }
            min(1f, peak / 32768f)
        }
    }

    private const val KNEE = 0.85f
    private const val DECLICK = 96f
}
