package dev.blakestickeraudio.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.blakestickeraudio.codec.GifDecoder
import dev.blakestickeraudio.model.TimeRange
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Many small images with their timestamps in a single file: the prepared frames of a video or animation, or one mask per
 * frame. It gives immediate access to any instant, which is what makes scrubbing and frame editing fluid.
 */
class FrameStore private constructor(
    private val channel: FileChannel,
    val width: Int,
    val height: Int,
    val endUs: Long,
    val timesUs: LongArray,
    private val offsets: LongArray,
    private val sizes: IntArray,
) : AutoCloseable {

    val count: Int get() = timesUs.size

    /** Index of the frame on screen at [timeUs]. */
    fun indexAt(timeUs: Long): Int {
        val found = timesUs.binarySearch(timeUs)
        return (if (found >= 0) found else -found - 2).coerceIn(0, count - 1)
    }

    /** Time during which a frame is on screen. */
    fun rangeOf(index: Int): TimeRange =
        TimeRange(timesUs[index], if (index + 1 < count) timesUs[index + 1] else endUs)

    fun bytes(index: Int): ByteArray {
        val buffer = ByteBuffer.allocate(sizes[index])
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offsets[index] + buffer.position()) < 0) throw IOException("Archivo de fotogramas incompleto")
        }
        return buffer.array()
    }

    fun bitmap(index: Int, sampleSize: Int = 1): Bitmap? {
        val data = bytes(index)
        return BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sampleSize })
    }

    /** Reads a frame written with [Writer.addMask]: one opacity byte per pixel. */
    fun mask(index: Int): ByteArray {
        val inflater = Inflater()
        val out = ByteArray(width * height)
        try {
            inflater.setInput(bytes(index))
            var filled = 0
            while (filled < out.size) {
                val n = inflater.inflate(out, filled, out.size - filled)
                if (n <= 0) break
                filled += n
            }
        } catch (_: DataFormatException) {
            // Damaged: what could be read stays, and the rest is transparent.
        } finally {
            inflater.end()
        }
        return out
    }

    override fun close() = channel.close()

    /** Writes to a temporary file, renamed when complete, so an interrupted job never leaves a broken store. */
    class Writer(private val file: File, private val width: Int, private val height: Int) : AutoCloseable {
        private val temporary = File(file.parentFile, file.name + ".tmp")
        private val out: DataOutputStream
        private val times = ArrayList<Long>()
        private val offsets = ArrayList<Long>()
        private val sizes = ArrayList<Int>()
        private var position = 0L
        private var finished = false

        init {
            file.parentFile?.mkdirs()
            out = DataOutputStream(BufferedOutputStream(FileOutputStream(temporary), 1 shl 16))
        }

        fun add(timeUs: Long, data: ByteArray) {
            times += timeUs
            offsets += position
            sizes += data.size
            out.write(data)
            position += data.size
        }

        fun addMask(timeUs: Long, mask: ByteArray) {
            val deflater = Deflater(Deflater.BEST_SPEED)
            deflater.setInput(mask)
            deflater.finish()
            val buffer = ByteArray(mask.size + 64)
            var size = 0
            while (!deflater.finished()) size += deflater.deflate(buffer, size, buffer.size - size)
            deflater.end()
            add(timeUs, buffer.copyOf(size))
        }

        fun finish(endUs: Long) {
            if (times.isEmpty()) throw IOException("No se pudo leer ningún fotograma")
            for (i in times.indices) {
                out.writeLong(times[i])
                out.writeLong(offsets[i])
                out.writeInt(sizes[i])
            }
            out.writeLong(position)
            out.writeLong(endUs)
            out.writeInt(times.size)
            out.writeInt(width)
            out.writeInt(height)
            out.writeInt(MAGIC)
            out.close()
            file.delete()
            if (!temporary.renameTo(file)) throw IOException("No se pudo guardar ${file.name}")
            finished = true
        }

        override fun close() {
            if (!finished) {
                runCatching { out.close() }
                temporary.delete()
            }
        }
    }

    companion object {
        private const val MAGIC = 0x42534631 // "BSF1"
        private const val FOOTER = 32
        private const val ENTRY = 20

        /** Larger than any frame the app writes: the largest are those of animations, kept at their size. */
        internal const val MAX_SIDE = 16_384
        private const val MAX_FRAME_BYTES = 64 * 1024 * 1024
        private const val MAX_PIXELS = GifDecoder.MAX_PIXELS

        /**
         * Opens a store, or returns null if it does not exist or is damaged, in which case it must be prepared again. The
         * masks of a project can come from another phone, so nothing the file says about itself is taken for granted.
         */
        fun open(file: File): FrameStore? {
            if (!file.exists() || file.length() < FOOTER) return null
            return runCatching {
                RandomAccessFile(file, "r").use { input ->
                    input.seek(file.length() - FOOTER)
                    val indexAt = input.readLong()
                    val endUs = input.readLong()
                    val count = input.readInt()
                    val width = input.readInt()
                    val height = input.readInt()
                    check(input.readInt() == MAGIC && count > 0 && indexAt >= 0 && indexAt + count.toLong() * ENTRY + FOOTER == file.length())
                    check(width in 1..MAX_SIDE && height in 1..MAX_SIDE && width.toLong() * height <= MAX_PIXELS)
                    val index = ByteArray(count * ENTRY)
                    input.seek(indexAt)
                    input.readFully(index)
                    val buffer = ByteBuffer.wrap(index)
                    val times = LongArray(count)
                    val offsets = LongArray(count)
                    val sizes = IntArray(count)
                    for (i in 0 until count) {
                        times[i] = buffer.long
                        offsets[i] = buffer.long
                        sizes[i] = buffer.int
                        check(sizes[i] in 0..MAX_FRAME_BYTES && offsets[i] in 0..indexAt - sizes[i])
                    }
                    FrameStore(RandomAccessFile(file, "r").channel, width, height, endUs, times, offsets, sizes)
                }
            }.getOrNull()
        }
    }
}
