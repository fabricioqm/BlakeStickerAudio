package dev.blakestickeraudio.media

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import dev.blakestickeraudio.codec.GifDecoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger

/** A file that brought down, or never let go of, the process that was reading it. No normal file does that. */
class UnsafeMediaException : IOException("El archivo hizo fallar al lector de imágenes y se ha descartado por seguridad")

/**
 * Opens pictures made by anyone without the app ever decoding them itself: see [PictureReaderService]. The answer is
 * treated as something that a hostile picture could have written.
 *
 * @param service only other than the real one to test what happens when it fails
 */
class SafeReader(
    context: Context, private val service: Class<out Service> = PictureReaderService::class.java, private val limitMs: Long = PictureReaderService.LIMIT_MS + 2_000,
) {
    private val context = context.applicationContext ?: context

    /** Starts a new process that lasts as long as [block], so nothing remains of what one import opened in the next one. */
    suspend fun <T> open(block: suspend (Session) -> T): T = withContext(Dispatchers.IO) {
        val session = Session()
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    inner class Session internal constructor() {
        private var process: ReaderProcess? = null

        /** The pixels of a picture, or null if it is damaged. */
        suspend fun picture(data: ByteBuffer, maxSide: Int): Bitmap? = picture(data.remaining(), maxSide) { it.put(data.duplicate()) }

        suspend fun picture(file: File, maxSide: Int): Bitmap? {
            val size = file.length()
            if (size !in 1..MAX_BYTES) return null
            // A copy: the decoder never gets hold of a file of the app.
            return picture(size.toInt(), maxSide) { memory ->
                FileInputStream(file).channel.use { while (memory.hasRemaining()) if (it.read(memory) < 0) throw IOException("El archivo ha cambiado") }
            }
        }

        private suspend fun picture(size: Int, maxSide: Int, fill: (ByteBuffer) -> Unit): Bitmap? = ask(PictureReaderService.READ, size, maxSide, fill) { answer ->
            val (width, height) = answer.header() ?: return@ask null
            if (width !in 1..maxSide || height !in 1..maxSide || width.toLong() * height > GifDecoder.MAX_PIXELS) throw UnsafeMediaException()
            val pixels = answer.read(width * height * 4)
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
        }

        /** Whether all the frames of a WebP sticker open without trouble. */
        suspend fun opens(webp: ByteArray): Boolean = ask(PictureReaderService.CHECK, webp.size, 0, { it.put(webp) }) { it.header() != null }

        private suspend fun <T> ask(code: Int, size: Int, maxSide: Int, fill: (ByteBuffer) -> Unit, read: suspend (Answer) -> T): T {
            repeat(2) { attempt ->
                val current = synchronized(this) { process ?: ReaderProcess().also { process = it } }
                try {
                    return current.ask(code, size, maxSide, fill, read)
                } catch (e: ReaderDied) {
                    synchronized(this) { if (process === current) process = null }
                    current.stop()
                    // Android can also close a process because it needs the memory. Twice in a row is not a coincidence.
                    if (e.tooSlow || attempt == 1 && e.started) throw UnsafeMediaException()
                }
            }
            throw IOException("No se pudo comprobar el archivo. Inténtalo otra vez.")
        }

        internal fun close() = synchronized(this) {
            process?.stop()
            process = null
        }
    }

    /** @param started false if it never got to have the picture, which is then not to blame */
    private class ReaderDied(val started: Boolean = true, val tooSlow: Boolean = false) : Exception()

    private inner class ReaderProcess : ServiceConnection {
        private val binder = CompletableDeferred<IBinder?>()

        init {
            val name = "r${instances.incrementAndGet()}"
            if (!context.bindIsolatedService(Intent(context, service), Context.BIND_AUTO_CREATE, name, { it.run() }, this)) binder.complete(null)
        }

        override fun onServiceConnected(name: ComponentName, service: IBinder) { binder.complete(service) }
        override fun onServiceDisconnected(name: ComponentName) { binder.complete(null) }
        override fun onBindingDied(name: ComponentName) { binder.complete(null) }

        fun stop() { runCatching { context.unbindService(this) } }

        suspend fun <T> ask(code: Int, size: Int, maxSide: Int, fill: (ByteBuffer) -> Unit, read: suspend (Answer) -> T): T {
            val target = withTimeoutOrNull(START_MS) { binder.await() } ?: throw ReaderDied(started = false)
            val (from, to) = ParcelFileDescriptor.createPipe()
            from.use {
                // Once sent, this end only stays open in the other process: if it dies, the answer ends.
                to.use { send(target, code, size, maxSide, fill, it) }
                return read(Answer(from.fileDescriptor, limitMs))
            }
        }

        private fun send(target: IBinder, code: Int, size: Int, maxSide: Int, fill: (ByteBuffer) -> Unit, output: ParcelFileDescriptor) {
            val memory = SharedMemory.create(null, size)
            val parcel = Parcel.obtain()
            try {
                val map = memory.mapReadWrite()
                try { fill(map) } finally { SharedMemory.unmap(map) }
                memory.setProtect(OsConstants.PROT_READ)
                memory.writeToParcel(parcel, 0)
                output.writeToParcel(parcel, 0)
                parcel.writeInt(maxSide)
                // One way: this process does not wait for the other to accept it.
                target.transact(code, parcel, null, IBinder.FLAG_ONEWAY)
            } catch (_: RemoteException) {
                throw ReaderDied(started = false)
            } finally {
                parcel.recycle()
                memory.close()
            }
        }
    }

    private class Answer(private val from: FileDescriptor, private val limitMs: Long) {
        private val deadline = SystemClock.elapsedRealtime() + limitMs

        /** Width and height, or null if the picture is damaged. */
        suspend fun header(): Pair<Int, Int>? {
            val header = read(PictureReaderService.HEADER)
            return when (header.int) {
                PictureReaderService.GOOD -> header.int to header.int
                PictureReaderService.DAMAGED -> null
                else -> throw UnsafeMediaException()
            }
        }

        suspend fun read(size: Int): ByteBuffer {
            val buffer = ByteBuffer.allocateDirect(size)
            while (buffer.hasRemaining()) {
                currentCoroutineContext().ensureActive()
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) throw ReaderDied(tooSlow = true)
                val poll = StructPollfd().apply { fd = from; events = OsConstants.POLLIN.toShort() }
                try {
                    if (Os.poll(arrayOf(poll), minOf(left, 250L).toInt()) == 0) continue
                    // At its own limit the reader closes itself, a little before this one.
                    if (Os.read(from, buffer) <= 0) throw ReaderDied(tooSlow = left < limitMs / 5)
                } catch (e: ErrnoException) {
                    if (e.errno != OsConstants.EINTR) throw IOException(e)
                }
            }
            buffer.flip()
            return buffer
        }
    }

    private companion object {
        const val START_MS = 15_000L

        /** More than any photo of a phone, also without developing. */
        const val MAX_BYTES = 150L * 1024 * 1024
        val instances = AtomicInteger()
    }
}
