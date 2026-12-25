package dev.blakestickeraudio.media

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.blakestickeraudio.codec.Webp
import dev.blakestickeraudio.model.SourceKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a picture could do to the process that opens it, if it managed to control it. */
abstract class HostileReader : Service() {
    abstract fun answer(output: ParcelFileDescriptor)

    override fun onBind(intent: Intent): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            SharedMemory.CREATOR.createFromParcel(data).close()
            val output = ParcelFileDescriptor.CREATOR.createFromParcel(data)
            thread { answer(output) }
            return true
        }
    }

    protected fun write(output: ParcelFileDescriptor, status: Int, width: Int, height: Int) =
        ParcelFileDescriptor.AutoCloseOutputStream(output).use { it.write(ByteBuffer.allocate(12).putInt(status).putInt(width).putInt(height).array()) }

    class Crashes : HostileReader() {
        override fun answer(output: ParcelFileDescriptor) = Process.killProcess(Process.myPid())
    }

    class Hangs : HostileReader() {
        override fun answer(output: ParcelFileDescriptor) = Thread.sleep(600_000)
    }

    class Lies : HostileReader() {
        override fun answer(output: ParcelFileDescriptor) = write(output, 1, 60_000, 60_000)
    }

    /** Tries to read the app's files and to go out to the Internet, and answers how many of those things it could do. */
    class Peeks : HostileReader() {
        override fun answer(output: ParcelFileDescriptor) {
            val files = File("/data/data/$packageName")
            val done = listOf(
                { check(File(files, "cache/reader-test/secret.txt").readText().isNotEmpty()) },
                { check(files.list()!!.isNotEmpty()) },
                { File(files, "cache/reader-test/planted.txt").writeText("x") },
                { Socket("127.0.0.1", 5555).close() },
                { contentResolver.query(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, null, null, null, null)!!.close() },
            ).count { runCatching(it).isSuccess }
            write(output, 1, 100 + done, Process.myUid() % 100_000 / 10_000)
        }
    }
}

/** Not declared in the manifest. */
class Missing : Service() {
    override fun onBind(intent: Intent): IBinder? = null
}

@RunWith(AndroidJUnit4::class)
class SafeReaderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "reader-test")
    private val reader = SafeReader(context)
    private val intake = MediaIntake(reader)

    @Before fun setUp() { folder.deleteRecursively(); folder.mkdirs() }
    @After fun tearDown() { folder.deleteRecursively() }

    private fun file(name: String, data: ByteArray) = File(folder, name).apply { writeBytes(data) }

    /** Red on the left, blue on the right and a transparent band at the bottom, if the format allows it. */
    private fun picture(width: Int = 400, height: Int = 300, opaque: Boolean = false): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        val canvas = Canvas(this)
        val bottom = if (opaque) height.toFloat() else height * 0.8f
        canvas.drawRect(0f, 0f, width / 2f, bottom, Paint().apply { color = Color.RED })
        canvas.drawRect(width / 2f, 0f, width.toFloat(), bottom, Paint().apply { color = Color.BLUE })
    }

    private fun Bitmap.bytes(format: Bitmap.CompressFormat, quality: Int = 90) = ByteArrayOutputStream().also { compress(format, quality, it) }.toByteArray()

    private fun assertColor(expected: Int, actual: Int, what: String) = assertTrue(
        listOf(Color.alpha(expected) - Color.alpha(actual), Color.red(expected) - Color.red(actual), Color.green(expected) - Color.green(actual), Color.blue(expected) - Color.blue(actual)).all { abs(it) < 12 },
        "$what: expected ${Integer.toHexString(expected)} but was ${Integer.toHexString(actual)}",
    )

    private fun processes() = Runtime.getRuntime().exec(arrayOf("sh", "-c", "ls /proc | grep -c '^[0-9]'")).inputStream.bufferedReader().readText().trim()

    @Test fun picturesArriveAsTheyWere() = runBlocking<Unit> {
        val original = picture()
        for ((name, format) in listOf("a.png" to Bitmap.CompressFormat.PNG, "b.webp" to Bitmap.CompressFormat.WEBP_LOSSLESS)) {
            val file = file(name, original.bytes(format, 100))
            val info = intake.accept(file)
            assertEquals(SourceKind.IMAGE to (400 to 300), info.kind to (info.width to info.height))
            assertTrue(original.sameAs(StillImages.load(file, 4_000)), "$name changed")
        }
    }

    @Test fun photosAreTurnedReducedAndCleaned() = runBlocking<Unit> {
        val file = file("foto.jpg", picture(4_000, 3_000, opaque = true).bytes(Bitmap.CompressFormat.JPEG))
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setLatLong(-12.05, -77.04)
            setAttribute(ExifInterface.TAG_USER_COMMENT, "secret")
            saveAttributes()
        }
        assertNotNull(ExifInterface(file).latLong)
        val started = SystemClock.elapsedRealtime()
        val info = intake.accept(file)
        Log.i("SafeReaderTest", "12 megapixel photo: ${SystemClock.elapsedRealtime() - started} ms, ${file.length() / 1024} KB")
        assertEquals(1_920 to 2_560, info.width to info.height)
        assertNull(ExifInterface(file).latLong, "the place is still in the photo")
        assertTrue("secret" !in String(file.readBytes(), Charsets.ISO_8859_1))
        val copy = StillImages.load(file, 4_000)
        assertEquals(1_920 to 2_560, copy.width to copy.height)
        // Turned 90 degrees: what was on the left is now at the top.
        assertColor(Color.RED, copy.getPixel(960, 300), "top")
        assertColor(Color.BLUE, copy.getPixel(960, 2_300), "bottom")
        assertEquals(1, folder.list()!!.size, "temporary files were left behind")
    }

    /** Android opens these formats in a service that an isolated process cannot reach: asking there would wait forever. */
    @Test fun photosOfModernPhonesOpenToo() = runBlocking<Unit> {
        if (Build.VERSION.SDK_INT < 31) return@runBlocking
        val avif = Base64.decode(
            "AAAAIGZ0eXBhdmlmAAAAAGF2aWZtaWYxbWlhZk1BMUIAAADrbWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAcGljdAAAAAAAAAAAAAAAAAAAAAAOcGl0bQAAAAAAAQAAAB5pbG9jAAAAAEQAAAEAAQAAAA" +
            "EAAAETAAAAOgAAAChpaW5mAAAAAAABAAAAGmluZmUCAAAAAAEAAGF2MDFDb2xvcgAAAABqaXBycAAAAEtpcGNvAAAAFGlzcGUAAAAAAAAAQAAAADAAAAAQcGl4aQAAAAADCAgIAAAADGF2MUOBAAwA" +
            "AAAAE2NvbHJuY2x4AAEADQAGgAAAABdpcG1hAAAAAAAAAAEAAQQBAoMEAAAAQm1kYXQSAAoJGBV/vaICGg0IMisVx4eGZUKKKL5QAAAAwhC+kJUsXsUPggB3Ek0ndSIR1ID0TGHyXSXwgeQa",
            Base64.DEFAULT,
        )
        val file = file("a.avif", avif)
        val started = SystemClock.elapsedRealtime()
        val info = intake.accept(file)
        assertTrue(SystemClock.elapsedRealtime() - started < 5_000, "it took too long")
        assertEquals("image/jpeg" to (64 to 48), info.mimeType to (info.width to info.height))
        val copy = StillImages.load(file, 100)
        assertColor(Color.RED, copy.getPixel(10, 24), "left")
        assertColor(Color.BLUE, copy.getPixel(54, 24), "right")
        assertFailsWith<UnsupportedMediaException> { intake.accept(file("b.avif", avif.copyOf(avif.size / 2))) }
    }

    @Test fun whatIsNotAPictureIsRefusedAndNothingIsLeft() = runBlocking<Unit> {
        val names = mapOf("foto.jpg" to "PK\u0003\u0004 an app with another name", "video.mp4" to "\u007fELF a program of Linux..", "doc.png" to "%PDF-1.7 a document...", "web.gif" to "<html><script>alert(1)</script>")
        for ((name, start) in names) {
            val error = assertFailsWith<UnsupportedMediaException>(name) { intake.accept(file(name, start.toByteArray(Charsets.ISO_8859_1))) }
            assertTrue("no es una foto" in error.message!!, error.message)
        }
        assertFailsWith<UnsupportedMediaException> { intake.accept(file("noise.mp4", Random(1).nextBytes(50_000))) }
        assertFailsWith<UnsupportedMediaException> { intake.accept(file("empty.jpg", ByteArray(0))) }
    }

    /** Thousands of broken pictures are what someone looking for a flaw would try. None may bring down the app. */
    @Test fun damagedPicturesNeverReachTheApp() = runBlocking<Unit> {
        val random = Random(20_261_224)
        val good = listOf(
            picture().bytes(Bitmap.CompressFormat.PNG), picture(opaque = true).bytes(Bitmap.CompressFormat.JPEG),
            picture().bytes(Bitmap.CompressFormat.WEBP_LOSSY), picture().bytes(Bitmap.CompressFormat.WEBP_LOSSLESS),
        )
        val started = SystemClock.elapsedRealtime()
        var opened = 0
        reader.open { session ->
            repeat(400) { n ->
                val data = good[n % good.size].copyOf()
                repeat(1 + n % 8) { data[random.nextInt(20, data.size)] = random.nextInt().toByte() }
                val cut = if (n % 5 == 0) data.copyOf(random.nextInt(20, data.size)) else data
                if (session.picture(ByteBuffer.wrap(cut), 2_560) != null) opened++
            }
            assertNotNull(session.picture(ByteBuffer.wrap(good[0]), 2_560), "the reader stopped working")
        }
        Log.i("SafeReaderTest", "400 damaged pictures: $opened opened, ${SystemClock.elapsedRealtime() - started} ms")
        assertTrue(opened < 400)
    }

    @Test fun aPictureThatBringsDownItsReaderIsDiscarded() = runBlocking<Unit> {
        val file = file("a.png", picture().bytes(Bitmap.CompressFormat.PNG))
        assertFailsWith<UnsafeMediaException> { MediaIntake(SafeReader(context, HostileReader.Crashes::class.java)).accept(file) }
        assertFailsWith<UnsafeMediaException> { MediaIntake(SafeReader(context, HostileReader.Lies::class.java)).accept(file) }
        val started = SystemClock.elapsedRealtime()
        assertFailsWith<UnsafeMediaException> { MediaIntake(SafeReader(context, HostileReader.Hangs::class.java, limitMs = 1_500)).accept(file) }
        assertTrue(SystemClock.elapsedRealtime() - started < 6_000, "it waited too long")
        // Not being able to start it is not the fault of the picture.
        val missing = assertFailsWith<IOException> { MediaIntake(SafeReader(context, Missing::class.java)).accept(file) }
        assertTrue(missing !is UnsafeMediaException)
        // The real one goes on as if nothing had happened.
        assertEquals(400, intake.accept(file).width)
    }

    @Test fun theReaderCannotSeeTheAppNorGoOut() = runBlocking<Unit> {
        file("secret.txt", "secret".toByteArray())
        val report = SafeReader(context, HostileReader.Peeks::class.java).open { session ->
            // The answer is a picture whose width says how many things it could do. Its pixels never arrive.
            runCatching { session.picture(ByteBuffer.wrap(ByteArray(100)), 2_560) }
        }
        assertTrue(report.exceptionOrNull() is UnsafeMediaException)
        assertTrue(!File(folder, "planted.txt").exists())
        assertEquals("100", peek(), "the isolated process could do something")
    }

    /** Asks the hostile reader directly, to read its report. */
    private suspend fun peek(): String {
        val answer = kotlinx.coroutines.CompletableDeferred<String>()
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName, service: IBinder) {
                val (from, to) = ParcelFileDescriptor.createPipe()
                val data = Parcel.obtain()
                SharedMemory.create(null, 1).writeToParcel(data, 0)
                to.writeToParcel(data, 0)
                service.transact(IBinder.FIRST_CALL_TRANSACTION, data, null, IBinder.FLAG_ONEWAY)
                data.recycle()
                to.close()
                val bytes = ParcelFileDescriptor.AutoCloseInputStream(from).use { it.readBytes() }
                answer.complete(ByteBuffer.wrap(bytes, 4, 4).int.toString())
            }
            override fun onServiceDisconnected(name: android.content.ComponentName) {}
        }
        context.bindIsolatedService(Intent(context, HostileReader.Peeks::class.java), android.content.Context.BIND_AUTO_CREATE, "peek", { thread { it.run() } }, connection)
        return answer.await().also { context.unbindService(connection) }
    }

    @Test fun onlyTheStickersThatOpenAreAccepted() = runBlocking<Unit> {
        val still = picture(512, 512).bytes(Bitmap.CompressFormat.WEBP_LOSSY)
        fun animation(frames: List<ByteArray>) = Webp.writeAnimation(512, 512, frames.map { Webp.Frame(0, 0, 512, 512, 100, blend = false, disposeToBackground = false, data = it) })
        val frame = Webp.frameData(still)
        val broken = frame.copyOf().also { it.fill(0x55, 12, it.size) }
        val stickers = listOf(still, animation(List(30) { frame }), animation(listOf(frame, frame, broken)), still.copyOf(still.size / 3), still)
        assertEquals(listOf(true, true, false, false, true), intake.usable(stickers))
        assertEquals(listOf(false, false), MediaIntake(SafeReader(context, HostileReader.Crashes::class.java)).usable(listOf(still, still)))
    }

    @Test fun nothingKeepsRunningAfterwards() = runBlocking<Unit> {
        val file = picture().bytes(Bitmap.CompressFormat.PNG)
        repeat(12) { n -> intake.accept(file("$n.png", file)) }
        Log.i("SafeReaderTest", "processes: ${processes()}")
        val open = File("/proc/self/fd").list()!!.size
        repeat(12) { n -> intake.accept(file("$n.png", file)) }
        assertTrue(File("/proc/self/fd").list()!!.size <= open + 8, "files stay open: $open, then ${File("/proc/self/fd").list()!!.size}")
    }
}
