package dev.blakestickeraudio.media

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.graphics.Bitmap
import android.os.Process
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.max

class NoSubjectException : IOException("No se distingue ningún elemento principal en la imagen")

/**
 * Separates the main subject from the background, on the phone and without any connection.
 *
 * Pictures use BiRefNet (lite), which understands complex backgrounds, hair and thin parts but takes some seconds and
 * about 1 GB of memory. U²-Net (small) is much lighter: it does the frames of the videos, the phones without enough
 * memory and the pictures where the other one finds nothing, such as large groups of people.
 */
class BackgroundRemover(private val context: Context) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment().apply { setTelemetry(false) }
    private val lightSession = lazy { open("u2netp.onnx") }

    /** @throws NoSubjectException when nothing stands out from the background */
    fun cutout(picture: Bitmap, maxSide: Int): Cutout {
        val (w, h) = Masks.sizeFor(picture.width, picture.height, maxSide)
        val pixels = pixels(picture, w, h)
        val limited = try {
            preciseAnswer(picture)?.let {
                return Cutout.from(it, PRECISE_SIDE, pixels, w, h, max(2, max(w, h) / 128), epsilon = 2e-4, widest = 0.9f)
            }
            false
        } catch (_: TooHeavyException) {
            true
        }
        return lightCutout(lightAnswer(reduced(picture)) ?: throw NoSubjectException(), pixels, w, h, limited)
    }

    /** What is seen in a single frame of a video, or null if nothing stands out. To cut many, see [FrameMasker]. */
    fun frameCutout(picture: Bitmap, maxSide: Int): Cutout? = lightAnswer(reduced(picture))?.let { lightCutout(it, picture, maxSide) }

    /** Fits an answer of the light model to the edges of its picture. */
    internal fun lightCutout(answer: FloatArray, picture: Bitmap, maxSide: Int): Cutout {
        val (w, h) = Masks.sizeFor(picture.width, picture.height, maxSide)
        return lightCutout(answer, pixels(picture, w, h), w, h)
    }

    /** What the light model looks at: the whole picture in a small square. */
    internal fun reduced(picture: Bitmap): IntArray = pixels(picture, LIGHT_SIDE, LIGHT_SIDE)

    override fun close() {
        if (lightSession.isInitialized()) lightSession.value.close()
    }

    private fun lightCutout(answer: FloatArray, pixels: IntArray, w: Int, h: Int, limited: Boolean = false) =
        Cutout.from(answer, LIGHT_SIDE, pixels, w, h, max(2, max(w, h) / 90), epsilon = 1e-3, widest = 0.7f, limited)

    private fun pixels(picture: Bitmap, w: Int, h: Int): IntArray {
        val scaled = if (picture.width == w && picture.height == h) picture else Bitmap.createScaledBitmap(picture, w, h, true)
        return IntArray(w * h).also { scaled.getPixels(it, 0, w, 0, 0, w, h) }
    }

    /** Answer of the light model (0 to 1) for a picture already [reduced], or null if it found nothing. */
    internal fun lightAnswer(pixels: IntArray): FloatArray? {
        val brightest = pixels.maxOf { max(it shr 16 and 0xFF, max(it shr 8 and 0xFF, it and 0xFF)) }.coerceAtLeast(1)
        val output = run(lightSession.value, pixels, LIGHT_SIDE, brightest.toFloat())
        val highest = output.max()
        val lowest = output.min()
        if (highest < 0.35f || highest - lowest < 0.1f) return null
        for (i in output.indices) output[i] = (output[i] - lowest) / (highest - lowest)
        return output
    }

    private class TooHeavyException(cause: Throwable? = null) : Exception(cause)

    /**
     * Answer of the precise model (0 to 1), or null if it found nothing.
     *
     * @throws TooHeavyException when this phone cannot run it now
     */
    private fun preciseAnswer(picture: Bitmap): FloatArray? = synchronized(preciseLock) {
        if (!canRunPrecise()) throw TooHeavyException()
        started.writeText(System.currentTimeMillis().toString())
        val output = try {
            open("birefnet_lite.onnx").use { run(it, pixels(picture, PRECISE_SIDE, PRECISE_SIDE), PRECISE_SIDE, 255f) }
        } catch (e: OrtException) {
            // For example, there was not enough memory after all.
            throw TooHeavyException(e)
        } finally {
            started.delete()
        }
        // Positive numbers mean subject and negative ones background; beyond 10 there is no doubt.
        if (output.count { it > 0 } < output.size / 500) return null
        for (i in output.indices) output[i] = (output[i] / 20 + 0.5f).coerceIn(0f, 1f)
        return output
    }

    /** Exists while the precise model works. If Android closes the app meanwhile, it is still there the next time. */
    private val started = File(context.noBackupFilesDir, "precise-model-started")

    private fun canRunPrecise(): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java)
        val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
        if (!Process.is64Bit() || manager.isLowRamDevice || memory.availMem < PRECISE_MEMORY) return false
        val since = started.takeIf { it.exists() }?.let { it.readText().toLongOrNull() ?: 0 } ?: return true
        // It was interrupted: if the phone could not bear it, trying again so soon would close the app again.
        if (System.currentTimeMillis() - since > DAY_MS) return true
        return manager.getHistoricalProcessExitReasons(null, 0, 0).none {
            it.timestamp >= since && it.reason in listOf(
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_SIGNALED,
                ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            )
        }
    }

    private fun open(asset: String): OrtSession {
        // Read straight from the installed app, where it is stored uncompressed, without copying it to memory first.
        val model: ByteBuffer = context.assets.openFd(asset).use { file ->
            FileInputStream(file.fileDescriptor).use { it.channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength) }
        }
        return OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            // Without the reserve of memory it needs less at the same time, and returns it when it finishes.
            options.setCPUArenaAllocator(false)
            environment.createSession(model, options)
        }
    }

    private fun run(session: OrtSession, pixels: IntArray, side: Int, white: Float): FloatArray {
        val input = FloatBuffer.allocate(3 * side * side)
        for (channel in 0..2) {
            val shift = 16 - channel * 8
            for (pixel in pixels) input.put(((pixel shr shift and 0xFF) / white - MEAN[channel]) / DEVIATION[channel])
        }
        input.rewind()
        return OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, side.toLong(), side.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                FloatArray(side * side).also { (result.get(0) as OnnxTensor).floatBuffer.get(it) }
            }
        }
    }

    companion object {
        internal const val LIGHT_SIDE = 320
        private const val PRECISE_SIDE = 512
        private const val PRECISE_MEMORY = 1_150L * 1024 * 1024
        private const val DAY_MS = 24 * 3600_000L
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DEVIATION = floatArrayOf(0.229f, 0.224f, 0.225f)

        /** Two at the same time would need twice the memory. */
        private val preciseLock = Any()
    }
}
