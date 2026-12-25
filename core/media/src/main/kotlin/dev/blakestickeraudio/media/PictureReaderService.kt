package dev.blakestickeraudio.media

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import dev.blakestickeraudio.codec.GifDecoder
import dev.blakestickeraudio.codec.Webp
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max

/**
 * Turns the bytes of a picture into pixels, in an isolated process.
 *
 * Android's picture decoders are fast because they are not written in a memory-safe language, and every few years someone
 * finds a picture that takes control of whoever opens it. Here that would achieve nothing: Android gives this process
 * no permission, no files and no network, and all that leaves it are pixels that [SafeReader] does not trust either.
 */
internal class PictureReaderService : Service() {
    private val workers = Executors.newFixedThreadPool(PARALLEL)
    private val watchdog = Executors.newSingleThreadScheduledExecutor()

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != READ && code != CHECK) return super.onTransact(code, data, reply, flags)
            val input = SharedMemory.CREATOR.createFromParcel(data)
            val output = ParcelFileDescriptor.CREATOR.createFromParcel(data)
            val maxSide = data.readInt()
            workers.execute { answer(code, input, output, maxSide) }
            return true
        }
    }

    private fun answer(code: Int, input: SharedMemory, output: ParcelFileDescriptor, maxSide: Int) {
        // A picture can also be made to keep the decoder busy forever, and nothing else can interrupt it.
        val limit = watchdog.schedule({ Process.killProcess(Process.myPid()) }, LIMIT_MS, TimeUnit.MILLISECONDS)
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(output).use { out ->
                val picture = try {
                    val data = input.mapReadOnly()
                    try {
                        if (code == READ) decode(data, maxSide) else null.also { check(data) }
                    } finally {
                        SharedMemory.unmap(data)
                    }
                } catch (_: Exception) {
                    return out.header(DAMAGED)
                } catch (_: OutOfMemoryError) {
                    return out.header(DAMAGED)
                }
                if (picture == null) return out.header(GOOD)
                out.header(GOOD, picture.width, picture.height)
                val pixels = ByteBuffer.allocateDirect(picture.width * picture.height * 4)
                picture.copyPixelsToBuffer(pixels)
                pixels.flip()
                while (pixels.hasRemaining()) out.channel.write(pixels)
            }
        } catch (_: IOException) {
            // The app has stopped waiting.
        } finally {
            limit.cancel(false)
            input.close()
        }
    }

    private fun FileOutputStream.header(status: Int, width: Int = 0, height: Int = 0) {
        write(ByteBuffer.allocate(HEADER).putInt(status).putInt(width).putInt(height).array())
    }

    /** With the photo's rotation applied and normal colors, never larger than [maxSide]. */
    private fun decode(data: ByteBuffer, maxSide: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(data)) { decoder, info, _ ->
            val (width, height) = StillImages.within(info.size.width, info.size.height, maxSide)
            require(width.toLong() * height <= GifDecoder.MAX_PIXELS)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            if (width != info.size.width) decoder.setTargetSize(width, height)
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }

    /** Opens a whole WebP sticker, frame by frame, which is what whoever shows it will do. */
    private fun check(data: ByteBuffer) {
        val bytes = ByteArray(data.remaining()).also { data.get(it) }
        val info = requireNotNull(Webp.parse(bytes))
        val pictures = if (info.isAnimated) info.frames.asSequence().map { Webp.toStillImage(it) } else sequenceOf(bytes)
        var reused: Bitmap? = null
        for (picture in pictures) {
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(picture, 0, picture.size, size)
            require(size.outWidth > 0 && max(size.outWidth, size.outHeight) <= max(info.width, info.height))
            val options = BitmapFactory.Options().apply {
                inMutable = true
                inBitmap = reused?.takeIf { it.allocationByteCount >= size.outWidth * size.outHeight * 4 }
            }
            reused = requireNotNull(BitmapFactory.decodeByteArray(picture, 0, picture.size, options))
        }
    }

    companion object {
        /** Requests: the picture's pixels, or only whether a sticker opens. */
        const val READ = IBinder.FIRST_CALL_TRANSACTION
        const val CHECK = READ + 1

        /** Start of the answer: status, width and height. */
        const val HEADER = 12
        const val GOOD = 1
        const val DAMAGED = 2

        const val PARALLEL = 4
        const val LIMIT_MS = 20_000L
    }
}
